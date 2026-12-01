package dev.panoterm.diag

/**
 * Hides what identifies the user's servers and accounts in a bug report: known host names,
 * addresses and user names (numbered, so "host1" in two lines is the same host), IP addresses,
 * tailnet names, e-mail addresses, URLs, Tailscale keys and PEM blocks.
 *
 * Pure (no Android), so it is unit tested; it runs on the whole report the user sees in the
 * preview, which is exactly what is sent.
 */
object Redact {
    enum class Kind(val label: String) { HOST("host"), USER("user"), NAME("name") }

    data class Known(val value: String, val kind: Kind)

    private val PEM = Regex("-----BEGIN [A-Z0-9 ]+-----[\\s\\S]*?(-----END [A-Z0-9 ]+-----|$)")
    private val TS_KEY = Regex("\\b(nodekey|discokey|mkey|machinekey|privkey|nlpub|nlpriv|tskey(?:-[a-z]+)?)[:-][0-9A-Za-z_-]+")
    private val URL = Regex("\\b(https?|wss?|ssh)://([^/\\s\"'<>]+)[^\\s\"'<>]*")
    private val EMAIL = Regex("[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+")
    private val TS_NET = Regex("\\b[\\w-]+(?:\\.[\\w-]+)*\\.ts\\.net\\b")
    private val IPV4 = Regex("(?<![\\w.])(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})(?![\\w.]*\\d)")
    private val IPV6 = Regex("(?<![\\w:.])(?:[0-9A-Fa-f]{0,4}:){2,7}[0-9A-Fa-f]{0,4}(?![\\w:])")
    /** Public hosts whose names help a report and identify no one. */
    private val PUBLIC_HOSTS = listOf("github.com", "githubusercontent.com", "tailscale.com", "tailscale.io")

    fun apply(text: String, known: List<Known>): String {
        var s = PEM.replace(text, "<private key>")
        s = TS_KEY.replace(s) { "${it.groupValues[1]}:<hidden>" }
        s = URL.replace(s) { m ->
            val host = m.groupValues[2].substringAfterLast('@').substringBefore(':').lowercase()
            val pub = PUBLIC_HOSTS.any { host == it || host.endsWith(".$it") }
            "${m.groupValues[1]}://${if (pub) host else "<host>"}/<…>"
        }
        s = replaceKnown(s, known)
        s = EMAIL.replace(s, "<email>")
        s = TS_NET.replace(s, "<name>.ts.net")
        s = IPV4.replace(s) { m -> ipv4Label(m.groupValues.drop(1).map { it.toInt() }) ?: m.value }
        s = IPV6.replace(s) { m -> ipv6Label(m.value) ?: m.value }
        return s
    }

    /** Known values longest first (a host name may contain a user name), as whole words only. */
    private fun replaceKnown(text: String, known: List<Known>): String {
        val numbers = HashMap<Kind, Int>()
        val labels = LinkedHashMap<String, String>()
        known.map { it.copy(value = it.value.trim()) }
            .filter { it.value.length >= 2 && !isTrivial(it.value) }
            .distinctBy { it.value.lowercase() }
            .forEach { k ->
                val n = (numbers[k.kind] ?: 0) + 1
                numbers[k.kind] = n
                labels[k.value] = "<${k.kind.label}$n>"
            }
        if (labels.isEmpty()) return text
        // One pass (a detailed log is megabytes); longest first so "a.b.c" wins over "a".
        val byLower = labels.mapKeys { it.key.lowercase() }
        val alt = labels.keys.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }
        return Regex("(?<![\\w-])(?:$alt)(?![\\w-])", RegexOption.IGNORE_CASE)
            .replace(text) { byLower[it.value.lowercase()] ?: it.value }
    }

    /** Words that would wreck the report if hidden (a user called "root" is not identifying). */
    private fun isTrivial(v: String) = v.lowercase() in setOf("root", "localhost", "main", "user", "admin", "ubuntu", "pi")

    /** Keeps the kind of address (it often matters), hides the address. Null: not an address. */
    private fun ipv4Label(p: List<Int>): String? {
        if (p.any { it > 255 }) return null
        return when {
            p[0] == 127 || p.all { it == 0 } -> null // loopback / any: keep
            p[0] == 100 && p[1] in 64..127 -> "<ip-tailnet>"
            p[0] == 10 || (p[0] == 172 && p[1] in 16..31) || (p[0] == 192 && p[1] == 168) -> "<ip-private>"
            p[0] == 169 && p[1] == 254 -> "<ip-linklocal>"
            else -> "<ip>"
        }
    }

    private fun ipv6Label(v: String): String? {
        // "14:02:11" (a time) has neither "::" nor many groups.
        if (!v.contains("::") && v.count { it == ':' } < 5) return null
        if (v.none { it.isLetterOrDigit() } || v == "::1") return null
        val l = v.lowercase()
        return when {
            l.startsWith("fd7a:115c:a1e0") -> "<ip6-tailnet>"
            l.startsWith("fe80") -> "<ip6-linklocal>"
            l.startsWith("fc") || l.startsWith("fd") -> "<ip6-private>"
            else -> "<ip6>"
        }
    }
}
