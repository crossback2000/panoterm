package dev.panoterm.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import java.io.File

/**
 * Hosts in hosts.json. Login passwords are kept apart, one file per host in
 * [secretsDir] (<id>.pw), encrypted with [SecretBox] like private keys.
 */
class HostRepository(private val file: File, private val secretsDir: File = File(file.parentFile, "host_secrets")) {
    private val _hosts = MutableStateFlow(load())
    val hosts: StateFlow<List<Host>> = _hosts

    private fun load(): List<Host> {
        val arr = readJsonArray(file) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { runCatching { Host.fromJson(arr.getJSONObject(it)) }.getOrNull() }
    }

    fun get(id: String): Host? = _hosts.value.firstOrNull { it.id == id }

    @Synchronized
    fun upsert(h: Host) {
        val cur = _hosts.value
        val next = if (cur.any { it.id == h.id }) cur.map { if (it.id == h.id) h else it } else cur + h
        save(next)
        onChanged?.invoke(h)
    }

    /** Notifies open sessions about edited hosts. */
    var onChanged: ((Host) -> Unit)? = null

    @Synchronized
    fun delete(id: String) {
        save(_hosts.value.filterNot { it.id == id })
        setPassword(id, null)
    }

    private fun save(list: List<Host>) {
        writeAtomic(file, JSONArray(list.map { it.toJson() }).toString().toByteArray())
        _hosts.value = list
    }

    // ---- passwords ----

    /** <id>.pw. Ids also come from backup files, so anything but a UUID is refused (no "../"). */
    private fun pwFile(id: String): File {
        require(KeyRepository.ID.matches(id)) { "bad host id" }
        return File(secretsDir, "$id.pw")
    }

    fun hasPassword(id: String): Boolean = runCatching { pwFile(id).exists() }.getOrDefault(false)

    /** Decrypted UTF-8 password, or null. Caller should zero it after use. */
    fun password(id: String): ByteArray? {
        val f = runCatching { pwFile(id) }.getOrNull() ?: return null
        if (!f.exists()) return null
        return SecretBox.decrypt(f.readBytes())
    }

    /** Stores [pw] encrypted (null or empty removes it). Does not keep a reference to [pw]. */
    @Synchronized
    fun setPassword(id: String, pw: ByteArray?) {
        val f = pwFile(id)
        if (pw == null || pw.isEmpty()) {
            f.delete()
            return
        }
        writeAtomic(f, SecretBox.encrypt(pw))
    }
}
