package dev.panoterm.term

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit

/**
 * Fetching a tmux pane's history in pages ([TmuxHistory]): joining pages by their text, and the
 * scripts against a real tmux server (a private one: own TMUX_TMPDIR, never the user's sessions;
 * skipped without tmux), with output arriving and tmux trimming its oldest lines in between.
 */
class TmuxHistoryTest {
    // ---------- pure ----------

    @Test fun mergeJoinsWhereTheTextMatches() {
        val current = (100 until 110).map { "line $it" }
        val page = (60 until 140).map { "line $it" } // ends OVERLAP rows into current
        assertEquals((60 until 110).map { "line $it" }, TmuxHistory.mergeOlder(current, page))
    }

    @Test fun mergeIgnoresColorsAndReplacesAPartialFirstLine() {
        val current = listOf("tail of a long line", "\u001b[32mgreen\u001b[0m", "plain", "x")
        val page = listOf("older", "head and tail of a long line", "\u001b[32mgreen\u001b[39m  ", "plain", "x")
        assertEquals(listOf("older", "head and tail of a long line", "\u001b[32mgreen\u001b[0m", "plain", "x"), TmuxHistory.mergeOlder(current, page))
    }

    @Test fun mergeTakesTheMatchNearestWhereItShouldBe() {
        // Repeated output: the anchor matches at several places; the one OVERLAP rows from the end wins.
        val rep = List(200) { if (it % 2 == 0) "tick" else "tock" }
        val current = rep.subList(0, 50)
        val page = List(100) { "old $it" } + rep.subList(0, TmuxHistory.OVERLAP)
        val merged = TmuxHistory.mergeOlder(current, page)!!
        assertEquals(100 + 50, merged.size)
        assertEquals("old 99", merged[99])
    }

    @Test fun mergeRefusesAPageThatDoesNotJoin() {
        assertNull(TmuxHistory.mergeOlder(listOf("a", "b", "c"), listOf("x", "y", "z")))
        assertNull(TmuxHistory.mergeOlder(listOf("a", "b", "c"), listOf("b", "c"))) // nothing older
    }

    @Test fun parseNeedsTheEndMarker() {
        val out = "B buffer3 1700000000\nS 0 0 0 80 23 0 0 1234\nline 1\nline 2\n\u001eEND\n"
        val c = TmuxHistory.parse(out, captured = true)!!
        assertEquals(listOf("line 1", "line 2"), c.lines)
        assertEquals(1234, c.pane.historySize)
        assertEquals("buffer3 1700000000", c.pane.topBuffer)
        assertTrue(c.pane.historyView)
        assertNull(TmuxHistory.parse("S 0 0 0 80 23 0 0 1234\nline 1\nli", captured = true))
        val claude = TmuxHistory.parse("S 1 1 0 80 23 0 0 0\n\u001eEND\n", captured = false)!!.pane
        assertFalse(claude.historyView)
        assertTrue(claude.handsOver)
    }

    @Test fun newBufferOutput() {
        assertEquals("copied\ntext", TmuxHistory.parseNewBuffer("N\ncopied\ntext\n"))
        assertNull(TmuxHistory.parseNewBuffer("X\n"))
        assertNull(TmuxHistory.parseNewBuffer(null))
    }

    // ---------- against tmux ----------

    private var tmp: File? = null
    private lateinit var sock: File

    private fun sh(script: String, timeoutS: Long = 20): String {
        val env = listOf("env", "-u", "TMUX", "-u", "TMUX_PANE", "TMUX_TMPDIR=${tmp!!}", "LANG=C.UTF-8")
        val p = ProcessBuilder(env + listOf("sh", "-c", script)).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor(timeoutS, TimeUnit.SECONDS)
        return out
    }

    /** One of the app's commands ("sh -c '...'"), run as the server runs it. */
    private fun app(command: String) = sh(command.removePrefix("sh -c '").removeSuffix("'"))
    private fun t(args: String) = "tmux -S '$sock' $args"

    private fun startServer(limit: Int, cmd: String) {
        assumeTrue(runCatching { ProcessBuilder("sh", "-c", "command -v tmux").start().inputStream.bufferedReader().readText().isNotBlank() }.getOrDefault(false))
        tmp = Files.createTempDirectory("pt-hist").toFile()
        val uid = ProcessBuilder("id", "-u").start().inputStream.bufferedReader().readText().trim()
        val dir = Files.createDirectory(tmp!!.toPath().resolve("tmux-$uid"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        sock = dir.resolve("default").toFile()
        File(tmp, "run.sh").writeText(cmd)
        sh(t("-f /dev/null -u new -d -s main -x 70 -y 20 \"sh $tmp/run.sh\"") + " && " + t("set -g history-limit $limit"))
        Thread.sleep(300)
        assumeTrue("private tmux server did not start", sock.exists())
    }

    @After fun tearDown() {
        val d = tmp ?: return
        if (sock.exists()) sh(t("kill-server"))
        d.deleteRecursively()
    }

    private fun waitFor(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 60000
        while (System.currentTimeMillis() < end) { if (ok()) return; Thread.sleep(100) }
        throw AssertionError("timed out: $what")
    }

    private fun fullHistory() = sh(t("capture-pane -p -J -t main -S - -E -1")).removeSuffix("\n").split('\n').map { it.trimEnd() }

    /** Fetches the newest page, then older pages until the start, as the history view does. */
    private fun fetchAll(between: () -> Unit = {}): List<String> {
        val first = TmuxHistory.parse(app(TmuxHistory.command("main", -TmuxHistory.PAGE)), captured = true)!!
        var lines = first.lines!!
        var depth = minOf(TmuxHistory.PAGE, first.pane.historySize)
        var size = first.pane.historySize
        while (depth < size) {
            between()
            val c = TmuxHistory.parse(app(TmuxHistory.command("main", -(depth + TmuxHistory.PAGE), -depth + TmuxHistory.OVERLAP - 1)), captured = true)!!
            lines = TmuxHistory.mergeOlder(lines, c.lines!!) ?: break
            depth += TmuxHistory.PAGE
            size = c.pane.historySize
        }
        return lines
    }

    // One awk process: a shell loop forking per line takes longer than the wait on a busy CI runner.
    private val printer = "awk 'BEGIN { x = sprintf(\"%90s\", \"\"); gsub(/ /, \"x\", x); for (i = 1; i <= 3500; i++) printf \"L%04d \\033[3%dm한글 색\\033[0m %s\\n\", i, i % 7, substr(x, 1, i % 90) }'; sleep 600\n"

    @Test fun pagesAddUpToTheWholeHistory() {
        startServer(5000, printer)
        waitFor("output") { sh(t("capture-pane -p -t main")).contains("L3500") }
        val got = fetchAll().map { TmuxHistory.plain(it) }.dropLastWhile { it.isEmpty() }
        val want = sh(t("capture-pane -p -J -t main -S -")).split('\n').map { it.trimEnd() }.dropLastWhile { it.isEmpty() }
        assertEquals(want.size, got.size)
        assertEquals(want, got)
    }

    @Test fun pagesJoinWhileOutputComesAndTmuxTrims() {
        // At the history limit every new line trims the oldest one: the line numbers shift by an amount tmux does not tell.
        startServer(2500, printer.replace("sleep 600", "j=0; while :; do j=\$((j+1)); echo \"more \$j\"; sleep 0.002; done"))
        waitFor("output") { sh(t("capture-pane -p -J -t main -S -")).contains("more 300") }
        val got = fetchAll { Thread.sleep(150) }.map { TmuxHistory.plain(it) }
        // Every fetched line is a real line and they are consecutive: no line twice, none missing.
        val numbered = got.mapNotNull { Regex("^L(\\d{4}) ").find(it)?.groupValues?.get(1)?.toInt() }
        assertTrue("only ${numbered.size} numbered lines", numbered.size > 500)
        assertEquals((numbered.first()..numbered.last()).toList(), numbered)
        val more = got.mapNotNull { Regex("^more (\\d+)$").find(it)?.groupValues?.get(1)?.toInt() }
        if (more.isNotEmpty()) assertEquals((more.first()..more.last()).toList(), more)
    }

    @Test fun paneState() {
        // A program on its own screen that takes the mouse (as Claude Code's fullscreen mode does).
        startServer(2000, "printf 'shell\\n'; sleep 1; printf '\\033[?1049h\\033[?1002h\\033[?1006hfull screen'; sleep 600\n")
        val before = TmuxHistory.parse(app(TmuxHistory.command("main")), captured = false)!!.pane
        assertTrue(before.historyView)
        waitFor("alternate screen") { sh(t("display -p -t main '#{alternate_on}'")).trim() == "1" }
        val p = TmuxHistory.parse(app(TmuxHistory.command("main", -TmuxHistory.PAGE)), captured = true)!!
        assertFalse(p.pane.historyView)
        assertTrue(p.pane.handsOver)
        assertEquals(70, p.pane.width)
    }

    @Test fun newBufferComesBack() {
        startServer(2000, "sleep 600\n")
        sh(t("set-buffer -b first 'old text'"))
        val before = TmuxHistory.parse(app(TmuxHistory.command("main")), captured = false)!!.pane.topBuffer
        assertTrue(before.startsWith("first "))
        assertNull(TmuxHistory.parseNewBuffer(app(TmuxHistory.newBufferCommand(before, seconds = 1))))
        Thread { Thread.sleep(400); sh(t("set-buffer 'copied 한글\nsecond line'")) }.start()
        assertEquals("copied 한글\nsecond line", TmuxHistory.parseNewBuffer(app(TmuxHistory.newBufferCommand(before, seconds = 3))))
        // No buffer at all before: any buffer is new.
        assertNotNull(TmuxHistory.parseNewBuffer(app(TmuxHistory.newBufferCommand("", seconds = 1))))
    }
}
