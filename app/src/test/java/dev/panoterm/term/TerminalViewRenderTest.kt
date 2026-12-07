package dev.panoterm.term

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

/**
 * Draws [TerminalView] with Android's real graphics stack (Robolectric native graphics) and
 * checks the pixels: borders join without gaps, colors land in the right cells, wide characters
 * take two cells, the cursor and the selection show. The PNGs are written to
 * app/build/render/ for a look.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h600dp-xxhdpi", application = android.app.Application::class)
class TerminalViewRenderTest {
    private val outDir = File("build/render").apply { mkdirs() }

    private class Recorder : TerminalView.Callbacks {
        var ready = false
        val sent = StringBuilder()
        var prompt: ApprovalPrompt? = null
        override fun onReady(cols: Int, rows: Int) { ready = true }
        override fun onResize(cols: Int, rows: Int) {}
        override fun onTermData(bytes: ByteArray) { sent.append(String(bytes, Charsets.ISO_8859_1)) }
        override fun onModes(appCursor: Boolean, bracketedPaste: Boolean) {}
        override fun onTap() {}
        override fun onFontSize(size: Int) {}
        override fun onOpenUrl(url: String, confirm: Boolean) {}
        override fun onPrompt(prompt: ApprovalPrompt?) { this.prompt = prompt }
        override fun onGesture(name: String) {}
        override fun onSelectStart() {}
        override fun onSelection(active: Boolean, dragging: Boolean, rect: android.graphics.Rect?, kind: String, next: String) {}
        override fun onPasteMenu(x: Int, y: Int) {}
        val copyMode = mutableListOf<Boolean>()
        override fun onTmuxCopyMode(shown: Boolean) { copyMode.add(shown) }
    }

    private fun newView(w: Int, h: Int, font: Int = 14, rec: Recorder = Recorder()): TerminalView {
        val v = TerminalView(RuntimeEnvironment.getApplication())
        v.bind(font, rec)
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        idle()
        return v
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))

    private fun render(v: TerminalView, name: String): Bitmap {
        idle()
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        File(outDir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return bmp
    }

    // Geometry the view uses (see TerminalView): padding 4dp / 2dp, D2Coding at fontSize dp.
    private fun cellBox(v: TerminalView, col: Int, row: Int): android.graphics.RectF {
        val f = TerminalView::class.java.getDeclaredField("cellW").apply { isAccessible = true }
        val g = TerminalView::class.java.getDeclaredField("cellH").apply { isAccessible = true }
        val cw = f.getFloat(v); val ch = g.getFloat(v)
        val d = v.resources.displayMetrics.density
        return android.graphics.RectF(4 * d + col * cw, 2 * d + row * ch, 4 * d + (col + 1) * cw, 2 * d + (row + 1) * ch)
    }

    private fun pixelsIn(b: Bitmap, r: android.graphics.RectF, pred: (Int) -> Boolean): Int {
        var n = 0
        for (y in r.top.toInt() + 1 until r.bottom.toInt() - 1) for (x in r.left.toInt() + 1 until r.right.toInt() - 1) {
            if (x in 0 until b.width && y in 0 until b.height && pred(b.getPixel(x, y))) n++
        }
        return n
    }

    /** tmux's default status line (black on green) in the light theme: the text must stand out. */
    @Test
    fun tmuxStatusLineReadsInLightTheme() {
        val v = newView(1200, 300)
        v.setLightTheme(true)
        v.write("\u001b[30;42m[main] 0:bash* 1:claude  00:41 03-Dec-26\u001b[0m".toByteArray())
        val b = render(v, "tmux-status-light")
        // In the cells of "main": the darkest and lightest pixels (cell and glyph) differ enough.
        var lo = 1f; var hi = 0f
        for (col in 1..4) {
            val r = cellBox(v, col, 0)
            for (y in r.top.toInt() + 1 until r.bottom.toInt() - 1) for (x in r.left.toInt() + 1 until r.right.toInt() - 1) {
                val l = TerminalView.luminance(b.getPixel(x, y) and 0xFFFFFF)
                lo = minOf(lo, l); hi = maxOf(hi, l)
            }
        }
        val ratio = (hi + 0.05f) / (lo + 0.05f)
        assertTrue("status text contrast $ratio", ratio >= 3f)
    }

    @Test
    fun boxDrawingJoinsWithoutGaps() {
        val v = newView(1200, 900)
        v.write(("┌──────┬──────┐\r\n│ 앱   │ 장점 │\r\n├──────┼──────┤\r\n╭──────╮ ╔══╦══╗ ┏━━┳━━┓ ╒══╤══╕\r\n│ 둥근 │ ║  ║  ║ ┃  ┃  ┃ │  │  │\r\n" +
            "╰──────╯ ╠══╬══╣ ┣━━╋━━┫ ╞══╪══╡\r\n         ╚══╩══╝ ┗━━┻━━┛ ╘══╧══╛\r\n ▐▛███▜▌ ░▒▓█ ┄┅┆ ╱╲╳").toByteArray())
        val b = render(v, "box-drawing")
        // Row 0 (┌───): every pixel column between the first and the last cell has a lit pixel on the line.
        val first = cellBox(v, 0, 0)
        val last = cellBox(v, 14, 0)
        val cy = ((first.top + first.bottom) / 2).toInt()
        var gaps = 0
        for (x in ((first.left + first.right) / 2).toInt() until ((last.left + last.right) / 2).toInt()) {
            val lit = (cy - 2..cy + 2).any { y -> Color.red(b.getPixel(x, y)) > 128 }
            if (!lit) gaps++
        }
        assertEquals("gaps in a horizontal border", 0, gaps)
        // Column 0 (│ on rows 0..2): the vertical line runs through the row boundaries.
        val c0 = cellBox(v, 0, 0)
        val cx = ((c0.left + c0.right) / 2).toInt()
        var vgaps = 0
        for (y in ((c0.top + c0.bottom) / 2).toInt() until ((cellBox(v, 0, 2).top + cellBox(v, 0, 2).bottom) / 2).toInt()) {
            if ((cx - 2..cx + 2).none { x -> Color.red(b.getPixel(x, y)) > 128 }) vgaps++
        }
        assertEquals("gaps in a vertical border", 0, vgaps)
    }

    @Test
    fun colorsAttributesAndWideCharacters() {
        val v = newView(1200, 900)
        val s = "\u001b[31mR\u001b[0m\u001b[42m G \u001b[0m\u001b[38;2;10;120;250mB\u001b[0m \u001b[7minv\u001b[0m \u001b[1;31mbold\u001b[0m\r\n" +
            "한글표 😀 漢字\r\n\u001b[4munder\u001b[0m \u001b[4:3mcurly\u001b[0m \u001b[9mstrike\u001b[0m \u001b[2mdim\u001b[0m"
        v.write(s.toByteArray())
        val b = render(v, "colors")
        // Red text in cell 0: some strongly red pixels.
        assertTrue(pixelsIn(b, cellBox(v, 0, 0)) { Color.red(it) > 150 && Color.green(it) < 80 } > 3)
        // Green background over cells 1..3 (SGR 42 = #4e9a06).
        assertTrue(pixelsIn(b, cellBox(v, 1, 0)) { it == Color.rgb(0x4e, 0x9a, 0x06) } > 10)
        // Truecolor text.
        assertTrue(pixelsIn(b, cellBox(v, 4, 0)) { Color.blue(it) > 180 && Color.red(it) < 80 } > 3)
        // Inverse: white background cell.
        assertTrue(pixelsIn(b, cellBox(v, 6, 0)) { it == Color.WHITE } > 10)
        // Hangul is drawn across two cells: ink in both halves of '한'.
        val ink = { c: Int -> Color.red(c) > 100 }
        assertTrue(pixelsIn(b, cellBox(v, 0, 1), ink) > 3 && pixelsIn(b, cellBox(v, 1, 1), ink) > 3)
        // The third Hangul syllable starts at column 4 (two cells each).
        assertTrue(pixelsIn(b, cellBox(v, 4, 1), ink) > 3)
    }

    @Test
    fun cursorSelectionAndSearchHighlight() {
        val v = newView(1200, 900)
        v.setTermFocused(true)
        v.write("hello world\r\nsecond line\r\n$ ".toByteArray())
        var b = render(v, "cursor")
        // Block cursor (white) at row 2, col 2.
        assertTrue(pixelsIn(b, cellBox(v, 2, 2)) { it == Color.WHITE } > 20)
        v.selectAllText()
        b = render(v, "selection")
        // Selected blank cells are #4D4D4D.
        assertTrue(pixelsIn(b, cellBox(v, 20, 0)) { it == Color.rgb(0x4d, 0x4d, 0x4d) } > 20)
        v.clearSelectionText()
        var hit: SearchHit? = null
        v.searchFind("world") { hit = it }
        assertEquals(SearchHit(1, 0), hit)
        b = render(v, "search")
        assertTrue(pixelsIn(b, cellBox(v, 6, 0)) { it == Color.rgb(0xff, 0xb3, 0x00) } > 10)
    }

    @Test
    fun repliesAndPromptReachTheCallbacks() {
        val rec = Recorder()
        val v = newView(1200, 900, rec = rec)
        v.write("\u001b[6n\u001b]11;?\u0007".toByteArray())
        v.write("| a | b |\r\n|---|---|\r\n| 1 | 2 |\r\nDo you want to proceed?\r\n❯ 1. Yes\r\n  2. No\r\n".toByteArray())
        idle()
        assertTrue(rec.ready)
        assertTrue(rec.sent.toString(), rec.sent.startsWith("\u001b[1;1R\u001b]11;rgb:0000/0000/0000\u001b\\"))
        assertEquals(listOf("1" to "Yes", "2" to "No"), rec.prompt?.options)
    }

    /** Output that never pauses (a spinner) still lets the prompt bar go once the menu is gone. */
    @Test
    fun promptClearsWhileOutputKeepsComing() {
        val rec = Recorder()
        val v = newView(1200, 900, rec = rec)
        v.write("Do you want to proceed?\r\n❯ 1. Yes\r\n  2. No\r\n".toByteArray())
        idle()
        assertEquals(listOf("1" to "Yes", "2" to "No"), rec.prompt?.options)
        v.write("\u001b[2J\u001b[H".toByteArray())
        val looper = shadowOf(Looper.getMainLooper())
        repeat(40) { i ->
            v.write("\r* Working… (${i}s)".toByteArray())
            looper.idleFor(Duration.ofMillis(50))
        }
        assertEquals(null, rec.prompt)
    }

    /** A real Claude Code (2.1.334) permission prompt, captured from tmux with its colors. */
    @Test
    fun realClaudeCodeApprovalPromptIsDetected() {
        val rec = Recorder()
        val v = newView(1200, 900, rec = rec)
        val screen = javaClass.classLoader!!.getResource("vt/claude-approval.ans")!!.readText()
        v.write(screen.trimEnd('\n').replace("\n", "\r\n").toByteArray())
        idle()
        val p = rec.prompt
        assertEquals("Do you want to create hello.txt?", p?.question)
        assertEquals(listOf("1", "2", "3"), p!!.options.map { it.first })
        assertEquals("Yes", p.options[0].second)
        assertEquals("No", p.options[2].second)
    }

    /** A real Claude Code (2.1.334) free-form question (AskUserQuestion), captured from tmux with its colors. */
    @Test
    fun realClaudeCodeQuestionIsDetected() {
        val rec = Recorder()
        val v = newView(1200, 900, rec = rec)
        val screen = javaClass.classLoader!!.getResource("vt/claude-question.ans")!!.readText()
        v.write(screen.trimEnd('\n').replace("\n", "\r\n").toByteArray())
        idle()
        assertEquals("Which color do you prefer?", rec.prompt?.question)
        assertEquals(listOf("1", "2", "3", "4", "5"), rec.prompt!!.options.map { it.first })
        assertEquals(false, rec.prompt!!.multi)
    }

    @Test
    fun realClaudeCodeSessionRenders() {
        val dir = File(javaClass.classLoader!!.getResource("vt/rec")!!.toURI())
        for (name in listOf("claude", "tmux", "vim", "bash-colors")) {
            // Exactly the recorded size (cols, rows), up to the first resize: the program is still on screen there.
            val json = org.json.JSONObject(File(dir, "$name.json").readText())
            val probe = newView(100, 100, font = 11)
            val cw = TerminalView::class.java.getDeclaredField("cellW").apply { isAccessible = true }.getFloat(probe)
            val ch = TerminalView::class.java.getDeclaredField("cellH").apply { isAccessible = true }.getFloat(probe)
            val d = probe.resources.displayMetrics.density
            val v = newView((json.getInt("cols") * cw + 8 * d + 1).toInt(), (json.getInt("rows") * ch + 6 * d).toInt(), font = 11)
            assertEquals(json.getInt("cols"), v.term.cols)
            assertEquals(json.getInt("rows"), v.term.rows)
            val meta = json.getJSONArray("steps").getJSONObject(0)
            v.write(File(dir, "$name.bin").readBytes().copyOfRange(meta.optInt("start", 0), meta.getInt("end")))
            val b = render(v, "rec-$name")
            var lit = 0
            for (y in 0 until b.height step 4) for (x in 0 until b.width step 4) if (Color.red(b.getPixel(x, y)) + Color.green(b.getPixel(x, y)) > 200) lit++
            assertTrue("$name drew nothing", lit > 50)
        }
    }

    /** The smallest font (pinch zoom's lower bound) fits 120-column output on a 360 dp portrait phone and still draws. */
    @Test
    fun smallestFontFitsWideOutput() {
        val v = newView(1080, 1800, font = TerminalView.FONT_MIN)
        println("portrait 1080 px at font ${TerminalView.FONT_MIN}: ${v.term.cols} columns")
        assertTrue("${v.term.cols} columns", v.term.cols >= 120)
        v.write("\u001b[31mred text at the smallest size\u001b[0m".toByteArray())
        val b = render(v, "smallest-font")
        val row = cellBox(v, 0, 0).apply { right = cellBox(v, 9, 0).right }
        assertTrue(pixelsIn(b, row) { Color.red(it) > 150 && Color.green(it) < 80 } > 10)
    }

    @Test
    fun floodOfOutputIsParsedInSlicesAndCompletely() {
        val v = newView(1200, 900)
        val big = StringBuilder()
        for (i in 0 until 20000) big.append("line ").append(i).append(" 한글 \u001b[32mgreen\u001b[0m\r\n")
        val bytes = big.toString().toByteArray()
        val t0 = System.nanoTime()
        v.write(bytes)
        idle()
        val ms = (System.nanoTime() - t0) / 1_000_000
        v.inputLine { }
        val text = TermText(v.term)
        val last = text.logicalLines(text.length - 5, text.length).joinToString("\n")
        assertTrue(last.trimEnd().endsWith("line 19999 한글 green"))
        println("flood: ${bytes.size / 1024} KB parsed in $ms ms (JVM, including test looper)")
    }

    private fun wheel(v: TerminalView, notches: Float, x: Float = 50f, y: Float = 50f) {
        val p = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE }
        val c = MotionEvent.PointerCoords().apply { this.x = x; this.y = y; setAxisValue(MotionEvent.AXIS_VSCROLL, notches) }
        val e = MotionEvent.obtain(0, 0, MotionEvent.ACTION_SCROLL, 1, arrayOf(p), arrayOf(c), 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
        assertTrue(v.dispatchGenericMotionEvent(e))
        e.recycle()
        idle()
    }

    @Test
    fun mouseWheelScrollsTheScrollbackAndReachesMousePrograms() {
        val rec = Recorder()
        val v = newView(1000, 800, rec = rec)
        val b = StringBuilder()
        for (i in 0 until 200) b.append("line ").append(i).append("\r\n")
        v.write(b.toString().toByteArray())
        idle()
        val bottom = v.term.buffer.ydisp
        assertEquals(v.term.buffer.ybase, bottom)
        wheel(v, 1f) // up: older output
        assertEquals(bottom - 3, v.term.buffer.ydisp)
        wheel(v, 2f)
        assertEquals(bottom - 9, v.term.buffer.ydisp)
        wheel(v, -1f) // down
        assertEquals(bottom - 6, v.term.buffer.ydisp)
        wheel(v, 0.4f); wheel(v, 0.4f) // touchpad: fractions add up
        assertEquals(bottom - 8, v.term.buffer.ydisp)
        wheel(v, -0.4f) // turning around drops the other way's leftover (-0.4): 1.2 lines → 1
        assertEquals(bottom - 7, v.term.buffer.ydisp)
        wheel(v, -0.4f); wheel(v, -0.4f) // 0.2 + 1.2 + 1.2
        assertEquals(bottom - 5, v.term.buffer.ydisp)
        wheel(v, -100f)
        assertEquals(bottom, v.term.buffer.ydisp)

        // less / man / git log: alternate screen without mouse mode gets 3 arrow keys a notch.
        v.write("\u001b[?1049h".toByteArray())
        idle()
        rec.sent.setLength(0)
        wheel(v, -1f)
        wheel(v, 1f)
        assertEquals("\u001b[B".repeat(3) + "\u001b[A".repeat(3), rec.sent.toString())
        v.write("\u001b[?1h".toByteArray()) // application cursor keys
        idle()
        rec.sent.setLength(0)
        wheel(v, -1f)
        assertEquals("\u001bOB".repeat(3), rec.sent.toString())

        // tmux "mouse on" / vim: alternate screen with SGR mouse reporting gets wheel events.
        v.write("\u001b[?1000h\u001b[?1006h".toByteArray())
        idle()
        rec.sent.setLength(0)
        wheel(v, 1f)
        wheel(v, -1f)
        val sent = rec.sent.toString()
        assertTrue(sent, Regex("^\u001b\\[<64;\\d+;\\d+M\u001b\\[<65;\\d+;\\d+M$").matches(sent))
    }

    @Test
    fun lightThemeRendersAndReportsItsColors() {
        val rec = Recorder()
        val v = newView(1200, 900, rec = rec)
        v.setTermFocused(true)
        // A program changes the background (OSC 11); switching theme resets it to the theme's.
        v.write("\u001b]11;#123456\u0007".toByteArray())
        idle()
        v.setLightTheme(true)
        v.write("plain \u001b[31mred\u001b[33m yellow\u001b[0m\r\n$ ".toByteArray())
        var b = render(v, "light")
        assertEquals(Color.WHITE, b.getPixel(b.width - 3, b.height - 3))
        assertTrue(pixelsIn(b, cellBox(v, 2, 1)) { it == Color.rgb(0x1f, 0x23, 0x28) } > 20) // dark block cursor
        assertTrue(pixelsIn(b, cellBox(v, 7, 0)) { it == Color.rgb(0xcf, 0x22, 0x2e) } > 3) // red text
        v.selectAllText()
        b = render(v, "light-selection")
        assertTrue(pixelsIn(b, cellBox(v, 20, 0)) { it == Color.rgb(0xad, 0xd6, 0xff) } > 20)
        v.clearSelectionText()
        // Programs that ask (OSC 10 / 11) learn the light colors, and a reset (OSC 111) keeps them.
        rec.sent.setLength(0)
        v.write("\u001b]10;?\u0007\u001b]11;?\u0007".toByteArray())
        idle()
        assertEquals("\u001b]10;rgb:1f1f/2323/2828\u001b\\\u001b]11;rgb:ffff/ffff/ffff\u001b\\", rec.sent.toString())
        v.write("\u001b]11;#000000\u0007\u001b]111\u0007".toByteArray())
        rec.sent.setLength(0)
        v.write("\u001b]11;?\u0007".toByteArray())
        idle()
        assertEquals("\u001b]11;rgb:ffff/ffff/ffff\u001b\\", rec.sent.toString())
        // And back to dark.
        v.setLightTheme(false)
        b = render(v, "dark-again")
        assertEquals(Color.BLACK, b.getPixel(b.width - 3, b.height - 3))
    }

    /** tmux copy mode (a swipe scrolled tmux history) is told apart by its position indicator. */
    @Test fun tmuxCopyModeIndicator() {
        val rec = Recorder()
        val v = newView(1000, 600, rec = rec)
        // Normal screen: never copy mode, whatever the first row says.
        v.write("text [3/10]\r\n".toByteArray()); idle()
        assertEquals(false, v.tmuxCopyModeShown())
        // tmux on the alternate screen, scrolled: "[12/345]" right-aligned on the first row.
        v.write("\u001b[?1049h\u001b[H\u001b[2Jline 1\u001b[1;30H\u001b[30;43m[12/345]\u001b[0m".toByteArray()); idle()
        assertTrue(v.tmuxCopyModeShown())
        // With search results after it (mode-style: inverse here).
        v.write("\u001b[1;20H\u001b[7m[3/345] (2 results)\u001b[0m".toByteArray()); idle()
        assertTrue(v.tmuxCopyModeShown())
        // Plain program output ending in "[n/m]" is not tmux's indicator.
        v.write("\u001b[1;1H\u001b[2Kbuilding [3/10]".toByteArray()); idle()
        assertEquals(false, v.tmuxCopyModeShown())
        // Back to live output: the indicator is gone.
        v.write("\u001b[1;1H\u001b[2Kprompt> ".toByteArray()); idle()
        assertEquals(false, v.tmuxCopyModeShown())
        assertEquals(listOf(true, false), rec.copyMode)
    }

    /** A swipe in tmux copy mode sends one wheel event per 5 lines (tmux moves 5 an event); elsewhere one a line. */
    @Test fun swipeInTmuxCopyModeKeepsUpWithTheFinger() {
        val rec = Recorder()
        val v = newView(1000, 600, rec = rec)
        v.write("\u001b[?1049h\u001b[?1000h\u001b[?1006h\u001b[H\u001b[2Jlive".toByteArray()); idle()
        fun events(s: String) = Regex("\u001b\\[<(64|65);").findAll(s).map { if (it.groupValues[1] == "64") -1 else 1 }.toList()
        // Not in copy mode (Claude Code full screen, or the swipe that starts copy mode): one event a line.
        rec.sent.setLength(0)
        v.scrollBy(-3)
        assertEquals(listOf(-1, -1, -1), events(rec.sent.toString()))
        // tmux copy mode on screen: 12 lines up → 2 events (10 lines), 2 lines left over.
        v.write("\u001b[1;30H\u001b[30;43m[12/345]\u001b[0m".toByteArray()); idle()
        rec.sent.setLength(0)
        repeat(12) { v.scrollBy(-1) }
        assertEquals(listOf(-1, -1), events(rec.sent.toString()))
        // 3 more lines: with the 2 left over, one more event.
        rec.sent.setLength(0)
        v.scrollBy(-3)
        assertEquals(listOf(-1), events(rec.sent.toString()))
        // Turning around drops the leftover: 2 lines up stay pending, then 4 lines down send
        // nothing and the 5th sends one (keeping the -2 would need 7).
        rec.sent.setLength(0)
        v.scrollBy(-2)
        v.scrollBy(4)
        assertEquals(emptyList<Int>(), events(rec.sent.toString()))
        v.scrollBy(1)
        assertEquals(listOf(1), events(rec.sent.toString()))
        // A hardware wheel keeps one event a notch, copy mode or not.
        rec.sent.setLength(0)
        v.scrollBy(-1, touch = false)
        assertEquals(listOf(-1), events(rec.sent.toString()))
    }
}
