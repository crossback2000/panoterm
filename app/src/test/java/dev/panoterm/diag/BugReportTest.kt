package dev.panoterm.diag

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder

class BugReportTest {
    private fun report(logs: String, crash: String? = null) =
        BugReport.Report(environment = "PanoTerm 1.3.21", state = "Sessions: 0", crash = crash, logs = logs)

    private fun param(url: String, name: String): String? =
        url.substringAfter('?').split('&').firstOrNull { it.startsWith("$name=") }
            ?.substringAfter('=')?.let { URLDecoder.decode(it, "UTF-8") }

    @Test fun shortLogFitsWhole() {
        val link = BugReport.issueUrl(report("a\nb\n"), null)
        assertTrue(link.complete)
        assertEquals("a\nb", param(link.url, "logs"))
        assertTrue(link.url.contains("template=${BugReport.ISSUE_TEMPLATE}"))
        assertEquals("PanoTerm 1.3.21", param(link.url, "environment"))
    }

    @Test fun longLogKeepsNewestLinesWithinLimit() {
        val logs = (1..2000).joinToString("\n") { "12-01 14:02:11.123 I/ssh/ab12: line $it 한글" } + "\n"
        val link = BugReport.issueUrl(report(logs), "Crash: X", maxLength = 7000)
        assertFalse(link.complete)
        assertTrue(link.url.length <= 7000)
        val got = param(link.url, "logs")!!
        assertTrue(got.startsWith("…\n"))
        assertTrue(got.endsWith("line 2000 한글"))
        assertEquals("Crash: X", param(link.url, "title"))
    }

    @Test fun crashSummaryComesFirst() {
        val crash = "thread=main\nversion=1\njava.lang.IllegalStateException: boom\n\tat a.b(C.kt:1)"
        val logs = (1..2000).joinToString("\n") { "line $it" }
        val got = param(BugReport.issueUrl(report(logs, crash), null).url, "logs")!!
        assertTrue(got.startsWith("--- crash ---\nthread=main"))
        assertTrue(got.contains("IllegalStateException: boom"))
        assertTrue(got.endsWith("line 2000"))
    }

    @Test fun longCrashAndLogStayWithinDefaultLimit() {
        // A 2,000-char link got a 500 after sign-in: /login?return_to= encodes it again (2,800
        // chars) and that address comes back as the Referer, next to the new session's cookies.
        val crash = (1..40).joinToString("\n") { "\tat dev.panoterm.some.LongClassName.method$it(LongClassName.kt:$it) 한글" }
        val logs = (1..2000).joinToString("\n") { "line $it 한글" }
        val env = "PanoTerm 1.3.28 (128)\nAndroid 15 (SDK 35)\nDevice: samsung SM-S928N, arm64-v8a\nWebView: 131.0.6778.135\nLocale: ko-KR"
        val r = BugReport.Report(environment = env, state = "x".repeat(3000), crash = crash, logs = logs)
        val link = BugReport.issueUrl(r, "Crash: IllegalStateException")
        assertTrue(link.url.length <= BugReport.MAX_URL)
        assertTrue(BugReport.MAX_URL <= 1000)
        assertFalse(link.complete)
        assertEquals(env, param(link.url, "environment"))
        assertEquals(null, param(link.url, "attachments"))
        assertTrue(param(link.url, "logs")!!.startsWith("--- crash ---\n\tat dev.panoterm"))
    }

    @Test fun attachHintFillsAttachmentsFieldWithinLimit() {
        val hint = "👇 아래 'Paste, drop, or click to add files'를 눌러 최근 파일 맨 위 2개를 고르세요"
        val logs = (1..2000).joinToString("\n") { "line $it 한글" }
        val link = BugReport.issueUrl(report(logs), "Crash: IllegalStateException", hint)
        assertEquals(hint, param(link.url, "attachments"))
        assertTrue(link.url.length <= BugReport.MAX_URL)
        // Still room for some of the log.
        assertTrue(param(link.url, "logs")!!.endsWith("line 2000 한글"))
    }

    @Test fun noLogsNoParam() {
        val link = BugReport.issueUrl(report(""), null)
        assertEquals(null, param(link.url, "logs"))
        assertTrue(link.complete)
    }
}
