package dev.panoterm.term

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit

/**
 * Selecting past one screen of tmux, end to end: a real tmux client draws into [TerminalView]
 * (through a pty, as the SSH session would), the view's side-channel commands run against the
 * same tmux server, and the touch events are the ones a finger sends. Uses a private tmux server
 * (own TMUX_TMPDIR, never the user's sessions); skipped without tmux and script(1).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h600dp-xxhdpi", application = android.app.Application::class)
class CopyBeyondScreenTest {
    private var tmp: File? = null
    private lateinit var sock: File
    private var client: Process? = null
    private val output = ConcurrentLinkedQueue<ByteArray>()
    private val main = Handler(Looper.getMainLooper())

    private fun env() = listOf("env", "-u", "TMUX", "-u", "TMUX_PANE", "TMUX_TMPDIR=${tmp!!}", "LANG=C.UTF-8", "TERM=xterm-256color")

    private fun sh(script: String): String {
        val p = ProcessBuilder(env() + listOf("sh", "-c", script)).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor(20, TimeUnit.SECONDS)
        return out
    }

    private fun t(args: String) = "tmux -S '$sock' $args"

    private inner class Rec : TerminalView.Callbacks {
        val copied = ArrayList<String>()
        var failed = 0
        override fun onReady(cols: Int, rows: Int) {}
        override fun onResize(cols: Int, rows: Int) {}
        val sent = StringBuilder()
        override fun onTermData(bytes: ByteArray) { sent.append(String(bytes, Charsets.ISO_8859_1)); client?.outputStream?.apply { write(bytes); flush() } }
        override fun onModes(appCursor: Boolean, bracketedPaste: Boolean) {}
        override fun onTap() {}
        override fun onFontSize(size: Int) {}
        override fun onOpenUrl(url: String, confirm: Boolean) {}
        override fun onPrompt(prompt: ApprovalPrompt?) {}
        override fun onGesture(name: String) {}
        override fun onSelectStart() {}
        override fun onSelection(active: Boolean, dragging: Boolean, rect: android.graphics.Rect?, kind: String, next: String) {}
        override fun onPasteMenu(x: Int, y: Int) {}
        override fun tmuxSession() = "main"
        override fun runQuiet(command: String, timeoutMs: Int, done: (String?) -> Unit) {
            val out = sh(command.removePrefix("sh -c '").removeSuffix("'"))
            main.post { done(out) }
        }
        override fun onCopied(text: String) { copied.add(text) }
        override fun onCopyFailed() { failed++ }
    }

    private lateinit var v: TerminalView
    private val rec = Rec()

    private fun start(cmd: String) {
        assumeTrue(runCatching { ProcessBuilder("sh", "-c", "command -v tmux && command -v script").start().inputStream.bufferedReader().readLines().size == 2 }.getOrDefault(false))
        tmp = Files.createTempDirectory("pt-copy").toFile()
        val uid = ProcessBuilder("id", "-u").start().inputStream.bufferedReader().readText().trim()
        val dir = Files.createDirectory(tmp!!.toPath().resolve("tmux-$uid"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        sock = dir.resolve("default").toFile()
        v = TerminalView(RuntimeEnvironment.getApplication())
        v.bind(12, rec)
        v.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(1400, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, 1080, 1400)
        idle(100)
        val cols = v.live.cols
        val rows = v.live.rows
        File(tmp, "run.sh").writeText(cmd)
        sh(t("-f /dev/null -u new -d -s main -x $cols -y ${rows - 1} \"sh $tmp/run.sh\"") + " && " + t("set -g mouse on") + " && " + t("set -g history-limit 5000"))
        assumeTrue("private tmux server did not start", sock.exists())
        // The client in a pty of the view's size, as the SSH session's tmux client.
        val p = ProcessBuilder(env() + listOf("script", "-qfec", "stty cols $cols rows $rows; exec tmux -S '$sock' attach -t main", "/dev/null")).start()
        client = p
        Thread {
            val buf = ByteArray(65536)
            val inp = p.inputStream
            while (true) { val n = try { inp.read(buf) } catch (e: Exception) { -1 }; if (n < 0) break; output.add(buf.copyOf(n)) }
        }.apply { isDaemon = true }.start()
    }

    @After fun tearDown() {
        client?.destroy()
        val d = tmp ?: return
        if (sock.exists()) sh(t("kill-server"))
        d.deleteRecursively()
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** Lets output arrive and reach the view, for about [ms] of real time. */
    private fun pump(ms: Long = 300) {
        val end = System.currentTimeMillis() + ms
        do {
            while (true) v.write(output.poll() ?: break)
            idle(20)
            Thread.sleep(20)
        } while (System.currentTimeMillis() < end)
    }

    private fun screen(): List<String> {
        val text = TermText(v.term)
        val b = v.term.buffer
        return (0 until v.term.rows).map { text.rowText(b.ydisp + it).trimEnd() }
    }

    private fun waitScreen(what: String, ok: (List<String>) -> Boolean) {
        val end = System.currentTimeMillis() + 20000
        while (System.currentTimeMillis() < end) { pump(100); if (ok(screen())) return }
        throw AssertionError("timed out waiting for $what; screen:\n" + screen().joinToString("\n"))
    }

    private var downTime = 0L
    private fun touch(action: Int, col: Int, vr: Int, dx: Float = 0f) {
        val (x, y) = v.cellCenter(col, vr)
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downTime = now
        val e = MotionEvent.obtain(downTime, now, action, x + dx, y, 0)
        v.dispatchTouchEvent(e)
        e.recycle()
    }

    private fun selected(): String { var s = ""; v.selectionText { s = it }; return s }

    private val printer = "i=0; while [ \$i -lt 300 ]; do i=\$((i+1)); printf 'L%04d \\033[3%dmword%d 한글\\033[0m\\n' \$i \$((i%7)) \$i; done; printf 'END'; sleep 600\n"

    @Test fun dragPastTheTopCarriesTheSelectionIntoTheHistory() {
        start(printer)
        waitScreen("output") { s -> s.any { it.startsWith("END") } }
        val rows = screen()
        val at = rows.indexOfFirst { it.startsWith("L0290 ") }
        assertTrue(at > 0)
        touch(MotionEvent.ACTION_DOWN, 1, at)
        idle(500) // long press: selects the word
        assertEquals("L0290", selected())
        touch(MotionEvent.ACTION_MOVE, 0, 0)
        pump(300)
        assertTrue("history view", v.historyShown)
        repeat(60) { touch(MotionEvent.ACTION_MOVE, it % 2, 0) } // held at the top: scrolls up a line a move
        touch(MotionEvent.ACTION_MOVE, 0, 0)
        touch(MotionEvent.ACTION_UP, 0, 0)
        pump(100)
        val lines = selected().split('\n')
        val nums = lines.map { Regex("^L(\\d{4})").find(it)?.groupValues?.get(1)?.toInt() ?: -1 }
        assertEquals("last line ends at the pressed word", "L0290", lines.last())
        assertEquals((nums.first()..290).toList(), nums)
        assertTrue("selection reaches past the screen: ${nums.first()}", nums.first() < 290 - v.term.rows)
        // The middle lines are whole, colors dropped, Korean kept.
        assertEquals("L0250 word250 한글", lines[nums.indexOf(250)])
    }

    @Test fun swipeShowsTheHistoryAndBackLeavesIt() {
        start(printer)
        waitScreen("output") { s -> s.any { it.startsWith("END") } }
        val rows = v.term.rows
        touch(MotionEvent.ACTION_DOWN, 5, 2)
        for (i in 1..rows - 4) { touch(MotionEvent.ACTION_MOVE, 5, 2 + i); pump(30) }
        pump(200)
        assertTrue(v.historyShown)
        assertFalse("no tmux copy mode", sh(t("display -p -t main '#{pane_in_mode}'")).trim() == "1")
        touch(MotionEvent.ACTION_UP, 5, rows - 2)
        pump(100)
        val s = screen()
        assertTrue("older lines on screen:\n" + s.joinToString("\n"), s.first().startsWith("L0") && !s.any { it.startsWith("END") })
        // Back down to the bottom: the live screen again.
        var swipes = 0
        while (v.historyShown && swipes++ < 6) {
            touch(MotionEvent.ACTION_DOWN, 5, rows - 2)
            for (i in 1..rows - 4) { touch(MotionEvent.ACTION_MOVE, 5, rows - 2 - i); pump(10) }
            idle(300) // finger rests: no fling
            touch(MotionEvent.ACTION_UP, 5, 2)
            pump(300)
        }
        assertFalse(v.historyShown)
        assertTrue(screen().any { it.startsWith("END") })
    }

    /**
     * A program on its own screen that takes the mouse, as Claude Code's fullscreen mode:
     * it copies "press=col,row release=col,row" (1-based) into a tmux buffer on release.
     */
    private val mouseApp = """
        stty raw -echo
        exec python3 -c '
import os, re, sys, subprocess
out = sys.stdout
out.write("\x1b[?1049h\x1b[?1002h\x1b[?1006h\x1b[H")
for i in range(1, 15): out.write("row%02d alpha beta\r\n" % i)
out.flush()
buf = b""; press = None
while True:
    b = os.read(0, 1024)
    if not b: break
    buf += b
    for m in re.finditer(rb"\x1b\[<(\d+);(\d+);(\d+)([Mm])", buf):
        code, c, r, k = int(m.group(1)), m.group(2).decode(), m.group(3).decode(), m.group(4)
        if k == b"M" and code == 0: press = c + "," + r
        if k == b"m": subprocess.run(["tmux", "set-buffer", "press=%s release=%s,%s" % (press, c, r)])
    buf = buf[buf.rfind(b"\x1b"):] if b"\x1b" in buf else b""
'
    """.trimIndent() + "\n"

    @Test fun dragPastTheEdgeGoesToAProgramThatTakesTheMouse() {
        start(mouseApp)
        waitScreen("app") { s -> s.any { it.startsWith("row14") } }
        val at = screen().indexOfFirst { it.startsWith("row10") }
        touch(MotionEvent.ACTION_DOWN, 7, at) // "alpha" at columns 6..10
        idle(500)
        pump(200)
        assertEquals("alpha", selected())
        touch(MotionEvent.ACTION_MOVE, 2, 0) // the top edge: handed over
        pump(200)
        assertEquals("native selection gone", "", selected())
        touch(MotionEvent.ACTION_MOVE, 4, 1)
        touch(MotionEvent.ACTION_UP, 4, 1)
        val end = System.currentTimeMillis() + 10000
        while (rec.copied.isEmpty() && rec.failed == 0 && System.currentTimeMillis() < end) pump(100)
        // Pressed at the selection's fixed end (the word's last cell, 1-based), released under the finger.
        assertEquals(listOf("press=11,${at + 1} release=5,2"), rec.copied)
    }
}
