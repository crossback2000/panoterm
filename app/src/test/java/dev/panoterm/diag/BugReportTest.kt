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
        assertEquals("PanoTerm 1.3.21\n\nSessions: 0", param(link.url, "environment"))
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

    @Test fun attachmentHintCountsTowardLimit() {
        val hint = "Saved on the phone, please attach:\n- Full report: Downloads/PanoTerm/panoterm-report-1.txt"
        val logs = (1..2000).joinToString("\n") { "line $it" }
        val link = BugReport.issueUrl(report(logs), null, hint, maxLength = 7000)
        assertEquals(hint, param(link.url, "attachments"))
        assertTrue(link.url.length <= 7000)
    }

    @Test fun longCrashAndLogStayWithinDefaultLimit() {
        // A signed-in browser's github.com cookies plus a 4,000-char link got a 500.
        val crash = (1..40).joinToString("\n") { "\tat dev.panoterm.some.LongClassName.method$it(LongClassName.kt:$it) 한글" }
        val logs = (1..2000).joinToString("\n") { "line $it 한글" }
        val hint = "휴대폰에 저장해 뒀어요. 첨부해 주세요:\n- 전체 보고서: 다운로드/PanoTerm/panoterm-report-1.txt"
        val link = BugReport.issueUrl(report(logs, crash), "Crash: X", hint)
        assertTrue(link.url.length <= BugReport.MAX_URL)
        assertTrue(BugReport.MAX_URL <= 2000)
        assertFalse(link.complete)
        assertTrue(param(link.url, "logs")!!.startsWith("--- crash ---\n\tat dev.panoterm"))
    }

    @Test fun noLogsNoParam() {
        val link = BugReport.issueUrl(report(""), null)
        assertEquals(null, param(link.url, "logs"))
        assertTrue(link.complete)
    }
}
