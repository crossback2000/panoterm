package dev.panoterm.data

import java.io.File

/** Minimal known_hosts store: one "host:port keyType base64" per line (trust on first use). */
class KnownHosts(private val file: File) {
    enum class Result { MATCH, UNKNOWN, CHANGED }

    @Synchronized
    fun check(hostPort: String, keyType: String, keyB64: String): Result {
        val entries = read().filter { it.first == hostPort }
        if (entries.isEmpty()) return Result.UNKNOWN
        return if (entries.any { it.second == keyType && it.third == keyB64 }) Result.MATCH else Result.CHANGED
    }

    /** The saved key type and base64 key for [hostPort], or null when none is saved. */
    @Synchronized
    fun entry(hostPort: String): Pair<String, String>? =
        read().lastOrNull { it.first == hostPort }?.let { it.second to it.third }

    /** Replaces any existing entry for [hostPort]. */
    @Synchronized
    fun save(hostPort: String, keyType: String, keyB64: String) {
        val kept = read().filterNot { it.first == hostPort } + Triple(hostPort, keyType, keyB64)
        writeAtomic(file, kept.joinToString("") { "${it.first} ${it.second} ${it.third}\n" }.toByteArray())
    }

    /** Adds entries from a known_hosts text (backup restore); existing hosts are kept. */
    @Synchronized
    fun merge(text: String) {
        val cur = read()
        val have = cur.map { it.first }.toSet()
        val add = text.lines().mapNotNull { line ->
            val p = line.trim().split(" ")
            if (p.size >= 3 && p[0] !in have) Triple(p[0], p[1], p[2]) else null
        }
        if (add.isNotEmpty()) writeAtomic(file, (cur + add).joinToString("") { "${it.first} ${it.second} ${it.third}\n" }.toByteArray())
    }

    val path: File get() = file

    companion object {
        /** "host:port" the way the Go core names a host (net.JoinHostPort, default port 22). */
        fun hostPort(host: String, port: Int): String {
            val p = if (port <= 0) 22 else port
            return if (host.contains(':')) "[$host]:$p" else "$host:$p"
        }

        /** OpenSSH-style "SHA256:..." fingerprint of a base64 public key, or null if it isn't base64. */
        fun fingerprint(keyB64: String): String? = runCatching {
            val raw = java.util.Base64.getDecoder().decode(keyB64)
            val d = java.security.MessageDigest.getInstance("SHA-256").digest(raw)
            "SHA256:" + java.util.Base64.getEncoder().withoutPadding().encodeToString(d)
        }.getOrNull()
    }

    private fun read(): List<Triple<String, String, String>> {
        if (!file.exists()) return emptyList()
        return file.readLines().mapNotNull { line ->
            val p = line.trim().split(" ")
            if (p.size >= 3) Triple(p[0], p[1], p[2]) else null
        }
    }
}
