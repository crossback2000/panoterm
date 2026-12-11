package dev.panoterm.data

import dev.panoterm.R
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Password-encrypted backup of hosts (with saved login passwords), software SSH keys,
 * known_hosts and snippets.
 * File layout: magic(8) | salt(16) | iv(12) | AES-256-GCM(JSON), the magic as AAD.
 *  - "PANOBAK3" (written): key = Argon2id(password as UTF-8, salt), 3 passes, 256 MiB, 4 lanes
 *    (RFC 9106; four times its 64 MiB memory-constrained recommendation). Memory-hard, so GPU
 *    and ASIC guessing of a stolen file costs far more than with PBKDF2.
 *  - "PANOBAK2" / "PANOBAK1" (read only): key = PBKDF2-HMAC-SHA256, 600000 / 310000 iterations.
 * Hardware (StrongBox) keys cannot leave the chip and are not included.
 */
object Backup {
    private sealed interface Kdf {
        fun derive(password: CharArray, salt: ByteArray): ByteArray
    }

    private class Pbkdf2(val iterations: Int) : Kdf {
        override fun derive(password: CharArray, salt: ByteArray): ByteArray {
            val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            val spec = PBEKeySpec(password, salt, iterations, 256)
            return try { f.generateSecret(spec).encoded } finally { spec.clearPassword() }
        }
    }

    private class Argon2id(val time: Int, val memoryKiB: Int, val threads: Int) : Kdf {
        override fun derive(password: CharArray, salt: ByteArray): ByteArray {
            val pw = utf8(password)
            return try { argon2id(pw, salt, time, memoryKiB, threads) } finally { pw.fill(0) }
        }
    }

    /** Argon2id(password, salt, time, memoryKiB, threads) → 32 bytes. The Go core in the app; tests swap in another implementation. */
    internal var argon2id: (ByteArray, ByteArray, Int, Int, Int) -> ByteArray = { pw, salt, t, m, p ->
        core.Core.argon2idKey(pw, salt, t.toLong(), m.toLong(), p.toLong())
    }

    /** Format magic → key derivation. The first entry is what new backups are written with. */
    private val FORMATS = listOf(
        "PANOBAK3".toByteArray() to Argon2id(time = 3, memoryKiB = 256 * 1024, threads = 4),
        "PANOBAK2".toByteArray() to Pbkdf2(600_000),
        "PANOBAK1".toByteArray() to Pbkdf2(310_000),
    )
    private const val MAGIC_LEN = 8

    data class Summary(val hosts: Int, val keys: Int, val skippedHardwareKeys: Int)

    /** UTF-8 bytes of [chars] without an intermediate String (which could not be wiped). */
    internal fun utf8(chars: CharArray): ByteArray {
        val buf = Charsets.UTF_8.newEncoder().encode(java.nio.CharBuffer.wrap(chars))
        val out = ByteArray(buf.remaining()).also { buf.get(it) }
        if (buf.hasArray()) buf.array().fill(0)
        return out
    }

    private fun key(kdf: Kdf, password: CharArray, salt: ByteArray): SecretKeySpec {
        val raw = kdf.derive(password, salt)
        return try { SecretKeySpec(raw, "AES") } finally { raw.fill(0) }
    }

    fun encrypt(plain: ByteArray, password: CharArray): ByteArray {
        val rnd = SecureRandom()
        val salt = ByteArray(16).also { rnd.nextBytes(it) }
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val (magic, kdf) = FORMATS.first()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(kdf, password, salt), GCMParameterSpec(128, iv))
        c.updateAAD(magic)
        return magic + salt + iv + c.doFinal(plain)
    }

    /** Throws UiException on wrong password / corrupt file. */
    fun decrypt(blob: ByteArray, password: CharArray): ByteArray {
        val head = if (blob.size > MAGIC_LEN + 28) blob.copyOfRange(0, MAGIC_LEN) else null
        val (magic, kdf) = FORMATS.firstOrNull { head != null && it.first.contentEquals(head) }
            ?: throw dev.panoterm.UiException(R.string.backup_not_ptbak)
        val salt = blob.copyOfRange(MAGIC_LEN, MAGIC_LEN + 16)
        val iv = blob.copyOfRange(MAGIC_LEN + 16, MAGIC_LEN + 28)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(kdf, password, salt), GCMParameterSpec(128, iv))
        c.updateAAD(magic)
        return try {
            c.doFinal(blob, MAGIC_LEN + 28, blob.size - MAGIC_LEN - 28)
        } catch (e: Exception) {
            throw dev.panoterm.UiException(R.string.backup_bad_pw)
        }
    }

    fun export(hosts: HostRepository, keys: KeyRepository, knownHostsFile: File, snippets: Snippets, password: CharArray): Pair<ByteArray, Summary> {
        val exp = keys.exportable()
        val pws = hosts.hosts.value.mapNotNull { h -> runCatching { hosts.password(h.id) }.getOrNull()?.let { h.id to it } }
        val json = JSONObject()
            .put("version", 1)
            .put("hosts", JSONArray(hosts.hosts.value.map { it.toJson() }))
            .put("keys", JSONArray(exp.map { (info, pem) ->
                JSONObject().put("info", info.toJson()).put("pem", Base64.encodeToString(pem, Base64.NO_WRAP))
            }))
            .put("passwords", JSONObject().apply {
                pws.forEach { (id, pw) -> put(id, Base64.encodeToString(pw, Base64.NO_WRAP)) }
            })
            .put("knownHosts", if (knownHostsFile.exists()) knownHostsFile.readText() else "")
            .put("snippets", snippets.toJson())
        val plain = json.toString().toByteArray()
        exp.forEach { it.second.fill(0) }
        pws.forEach { it.second.fill(0) }
        val skipped = keys.keys.value.count { it.hardware }
        return try {
            encrypt(plain, password) to Summary(hosts.hosts.value.size, exp.size, skipped)
        } finally {
            plain.fill(0)
        }
    }

    fun import(blob: ByteArray, password: CharArray, hosts: HostRepository, keys: KeyRepository, knownHosts: KnownHosts, snippets: Snippets): Summary {
        val plain = decrypt(blob, password)
        try {
            val o = JSONObject(plain.decodeToString())
            var nKeys = 0
            o.optJSONArray("keys")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val k = arr.getJSONObject(i)
                    val pem = Base64.decode(k.getString("pem"), Base64.NO_WRAP)
                    if (keys.restore(SshKeyInfo.fromJson(k.getJSONObject("info")), pem)) nKeys++
                    pem.fill(0)
                }
            }
            var nHosts = 0
            o.optJSONArray("hosts")?.let { arr ->
                for (i in 0 until arr.length()) { hosts.upsert(Host.fromJson(arr.getJSONObject(i))); nHosts++ }
            }
            o.optJSONObject("passwords")?.let { m ->
                m.keys().forEach { id ->
                    if (hosts.get(id) == null) return@forEach
                    val pw = Base64.decode(m.getString(id), Base64.NO_WRAP)
                    try { runCatching { hosts.setPassword(id, pw) } } finally { pw.fill(0) }
                }
            }
            knownHosts.merge(o.optString("knownHosts"))
            o.optJSONArray("snippets")?.let { snippets.importJson(it) }
            return Summary(nHosts, nKeys, 0)
        } finally {
            plain.fill(0)
        }
    }
}
