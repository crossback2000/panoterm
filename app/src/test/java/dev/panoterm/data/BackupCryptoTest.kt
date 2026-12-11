package dev.panoterm.data

import dev.panoterm.net.UpdateChecker
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.Test
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters

class BackupCryptoTest {
    companion object {
        /** Argon2id by BouncyCastle (the Go core's native library is not loaded in JVM tests). */
        fun bcArgon2id(pw: ByteArray, salt: ByteArray, t: Int, m: Int, p: Int): ByteArray {
            val g = Argon2BytesGenerator()
            g.init(
                Argon2Parameters.Builder(Argon2Parameters.ARGON2_id).withVersion(Argon2Parameters.ARGON2_VERSION_13)
                    .withSalt(salt).withIterations(t).withMemoryAsKB(m).withParallelism(p).build()
            )
            return ByteArray(32).also { g.generateBytes(pw, it) }
        }

        private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

        @BeforeClass @JvmStatic fun useBouncyCastle() {
            Backup.argon2id = ::bcArgon2id
        }
    }

    /**
     * BouncyCastle derives the same keys as the Go core (golang.org/x/crypto/argon2), pinned in
     * core/algos_test.go TestArgon2idKey: two independent implementations agree, so a backup
     * written by the app decrypts with the parameters documented in Backup.kt.
     */
    @Test fun argon2idMatchesGoCore() {
        val pw = Backup.utf8("correct horse 한글".toCharArray())
        val salt = ByteArray(16) { it.toByte() }
        assertEquals("a403ff0802f256e1d1d1422cc7d4484c65c1282afb5d3bf661f20675565a237f", hex(bcArgon2id(pw, salt, 2, 64, 1)))
        assertEquals("bbb6f0cef0e2c18ec68d65c12f3d94816a76809eb5a9449af7ecc4fb5acd5585", hex(bcArgon2id(pw, salt, 3, 256 * 1024, 4)))
    }

    @Test fun utf8MatchesString() {
        val s = "pä𝄞한글 \u0000"
        assertArrayEquals(s.toByteArray(Charsets.UTF_8), Backup.utf8(s.toCharArray()))
    }

    @Test fun roundTrip() {
        val data = "{\"hosts\":[\"한글 호스트\"]}".toByteArray()
        val blob = Backup.encrypt(data, "correct horse".toCharArray())
        assertTrue(blob.copyOfRange(0, 8).decodeToString() == "PANOBAK3")
        assertArrayEquals(data, Backup.decrypt(blob, "correct horse".toCharArray()))
    }

    /** A PANOBAK3 file built by hand from the documented layout and parameters decrypts. */
    @Test fun v3LayoutAndParameters() {
        val data = "v3".toByteArray()
        val pw = "새 비밀번호".toCharArray()
        val salt = ByteArray(16) { (it * 7).toByte() }
        val iv = ByteArray(12) { (it + 50).toByte() }
        val magic = "PANOBAK3".toByteArray()
        val key = bcArgon2id(pw.concatToString().toByteArray(Charsets.UTF_8), salt, 3, 256 * 1024, 4)
        val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        c.init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.GCMParameterSpec(128, iv))
        c.updateAAD(magic)
        assertArrayEquals(data, Backup.decrypt(magic + salt + iv + c.doFinal(data), pw))
    }

    /** Backups written before this format (PANOBAK2, PBKDF2 600k) must still import. */
    @Test fun legacyV2Decrypts() {
        val data = "legacy2".toByteArray()
        val pw = "old-password".toCharArray()
        val salt = ByteArray(16) { (it + 3).toByte() }
        val iv = ByteArray(12) { (it + 9).toByte() }
        val magic = "PANOBAK2".toByteArray()
        val key = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(javax.crypto.spec.PBEKeySpec(pw, salt, 600_000, 256)).encoded
        val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        c.init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.GCMParameterSpec(128, iv))
        c.updateAAD(magic)
        assertArrayEquals(data, Backup.decrypt(magic + salt + iv + c.doFinal(data), pw))
    }

    /** The magic is authenticated: relabelling a v3 file as v2 does not decrypt. */
    @Test fun magicSwapFails() {
        val blob = Backup.encrypt("secret".toByteArray(), "pw-one-123".toCharArray())
        "PANOBAK2".toByteArray().copyInto(blob)
        try { Backup.decrypt(blob, "pw-one-123".toCharArray()); fail("relabelled file accepted") } catch (_: dev.panoterm.UiException) {}
    }

    /** Backups written before v1.3.12 (PANOBAK1, 310k iterations) must still import. */
    @Test fun legacyV1Decrypts() {
        val data = "legacy".toByteArray()
        val pw = "old-password".toCharArray()
        val salt = ByteArray(16) { it.toByte() }
        val iv = ByteArray(12) { (it + 100).toByte() }
        val magic = "PANOBAK1".toByteArray()
        val key = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(javax.crypto.spec.PBEKeySpec(pw, salt, 310_000, 256)).encoded
        val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        c.init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.GCMParameterSpec(128, iv))
        c.updateAAD(magic)
        val blob = magic + salt + iv + c.doFinal(data)
        assertArrayEquals(data, Backup.decrypt(blob, pw))
    }

    @Test fun wrongPasswordFails() {
        val blob = Backup.encrypt("secret".toByteArray(), "pw-one-123".toCharArray())
        try {
            Backup.decrypt(blob, "pw-two-456".toCharArray()); fail("decrypted with wrong password")
        } catch (e: dev.panoterm.UiException) {
            assertEquals(dev.panoterm.R.string.backup_bad_pw, e.res)
        }
    }

    @Test fun tamperedFileFails() {
        val blob = Backup.encrypt("secret".toByteArray(), "pw-one-123".toCharArray())
        blob[blob.size - 1] = (blob[blob.size - 1].toInt() xor 1).toByte()
        try { Backup.decrypt(blob, "pw-one-123".toCharArray()); fail("tampered file accepted") } catch (_: dev.panoterm.UiException) {}
    }

    @Test fun notABackup() {
        try { Backup.decrypt("hello world, not a backup file at all".toByteArray(), "x".toCharArray()); fail() } catch (_: dev.panoterm.UiException) {}
    }

    @Test fun versionCompare() {
        assertTrue(UpdateChecker.isNewer("1.1.0", "1.0.0"))
        assertTrue(UpdateChecker.isNewer("1.10.0", "1.9.3"))
        assertTrue(UpdateChecker.isNewer("2.0", "1.9.9"))
        assertFalse(UpdateChecker.isNewer("1.0.0", "1.0.0"))
        assertFalse(UpdateChecker.isNewer("1.0.9", "1.1.0"))
        // Release candidates: the final version replaces them, never the other way round.
        assertTrue(UpdateChecker.isNewer("1.3.10", "1.3.10-rc1"))
        assertFalse(UpdateChecker.isNewer("1.3.10-rc1", "1.3.10"))
        assertFalse(UpdateChecker.isNewer("1.3.9", "1.3.10-rc1"))
        assertTrue(UpdateChecker.isNewer("1.3.11", "1.3.10-rc1"))
    }
}
