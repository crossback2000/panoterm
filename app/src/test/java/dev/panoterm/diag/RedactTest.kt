package dev.panoterm.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RedactTest {
    private val known = listOf(
        Redact.Known("devbox.example.org", Redact.Kind.HOST),
        Redact.Known("devbox", Redact.Kind.HOST),
        Redact.Known("alice", Redact.Kind.USER),
        Redact.Known("root", Redact.Kind.USER),
        Redact.Known("Work Server", Redact.Kind.NAME),
    )

    private fun r(s: String) = Redact.apply(s, known)

    @Test fun knownValuesNumberedLongestFirst() {
        val out = r("dial devbox.example.org:22 as alice; devbox again; Work Server")
        assertFalse(out.contains("devbox"))
        assertFalse(out.contains("alice"))
        assertFalse(out.contains("Work Server"))
        assertTrue(out, out.contains("<host"))
        assertTrue(out, out.contains("<user1>"))
    }

    @Test fun knownValuesWholeWordsOnly() {
        // "alice" inside "malice" is not the user name.
        assertEquals("malice", r("malice"))
        assertEquals("/home/<user1>/project", r("/home/alice/project"))
    }

    @Test fun trivialNamesKept() {
        assertEquals("ssh: handshake failed for root", r("ssh: handshake failed for root"))
    }

    @Test fun ipv4ByKind() {
        assertEquals("<ip-tailnet>:22", r("100.101.102.103:22"))
        assertEquals("<ip-private>", r("192.168.0.10"))
        assertEquals("<ip-private>", r("10.1.2.3"))
        assertEquals("<ip>", r("8.8.8.8"))
        assertEquals("127.0.0.1", r("127.0.0.1"))
    }

    @Test fun versionsAndTimesKept() {
        assertEquals("1.3.21", r("1.3.21"))
        assertEquals("12-01 14:02:11.123 I/ssh/ab12: connected", r("12-01 14:02:11.123 I/ssh/ab12: connected"))
        assertEquals("Android 15 (SDK 35)", r("Android 15 (SDK 35)"))
    }

    @Test fun ipv6() {
        assertEquals("<ip6-tailnet>", r("fd7a:115c:a1e0::1234:5678"))
        assertEquals("[<ip6>]:22", r("[2001:db8:1:2:3:4:5:6]:22"))
        assertEquals("<ip6-linklocal>", r("fe80::1"))
        assertEquals("::1", r("::1"))
    }

    @Test fun tailnetNamesUrlsEmailsKeys() {
        assertEquals("<name>.ts.net", r("laptop.tail1234.ts.net"))
        assertEquals("https://login.tailscale.com/<…>", r("https://login.tailscale.com/a/abc123def"))
        assertEquals("http://<host>/<…>", r("http://intranet.corp/secret?token=x"))
        assertEquals("<email>", r("someone@mail.example.com"))
        assertEquals("nodekey:<hidden>", r("nodekey:0123abcdef"))
        assertEquals("tskey-auth:<hidden>", r("tskey-auth-kAbc123-XYZ"))
    }

    @Test fun pemBlocks() {
        val out = r("x -----BEGIN OPENSSH PRIVATE KEY-----\nAAAA\nBBBB\n-----END OPENSSH PRIVATE KEY----- y")
        assertEquals("x <private key> y", out)
    }
}
