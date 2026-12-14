package dev.panoterm.term.vt

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Character clusters sized as tmux sizes them, and tmux's own redraw sequences. tmux places
 * every character after a cluster by cursor position, so a width that differs from tmux's
 * shifts the rest of the row and the next positioned write lands on a character.
 * The widths below were measured in tmux 3.4 (cursor_x after the text).
 */
class TmuxClusterTest {
    private fun row(t: Terminal, y: Int) = t.buffer.lines[t.buffer.ybase + y]!!.translateToString(true)

    @Test fun clusterWidthsMatchTmux() {
        val tmux = listOf(
            "❤" to 1, "❤️" to 2, "☺" to 1, "☺️" to 2, "✔︎" to 1,
            "👍" to 2, "👍🏽" to 2, "🏽" to 2, "a🏽" to 3,
            "🇰" to 2, "🇰🇷" to 2,
            "👨‍👩‍👧" to 2, "🏳️‍🌈" to 2,
            "1️⃣" to 2, "é" to 1, "가" to 2, "가" to 2, "a️" to 2, "한️" to 2,
        )
        for ((s, w) in tmux) {
            assertEquals("stringWidth ${s.codePoints().toArray().map { Integer.toHexString(it) }}", w, Terminal.stringWidth(s))
            val t = Terminal(20, 3, 0)
            t.write(s)
            assertEquals("cursor after ${s.codePoints().toArray().map { Integer.toHexString(it) }}", w, t.buffer.x)
        }
    }

    @Test fun clustersArePrintedAsOneCell() {
        val t = Terminal(20, 3, 0)
        t.write("👍🏽|🇰🇷|❤️|")
        val line = t.buffer.lines[0]!!
        val c = CellData()
        assertEquals("👍🏽", line.loadCell(0, c).getChars())
        assertEquals("🇰🇷", line.loadCell(3, c).getChars())
        assertEquals("❤️", line.loadCell(6, c).getChars())
        assertEquals(2, line.loadCell(6, c).getWidth())
    }

    /** A row exactly as tmux 3.4 drew it: clusters rewritten after BS, the rest placed by cursor position. */
    @Test fun tmuxRowWithEmojiKeepsEveryCharacter() {
        val t = Terminal(100, 20, 0)
        t.write("\u001b[10;1HL127 emoji 😀 👍\b\b👍🏽 ❤\b❤️" +
            "\u001b(B\u001b[m\u001b[10;20H 🇰\b\b🇰🇷 é(e\bé) end")
        assertEquals("L127 emoji 😀 👍🏽 ❤️ 🇰🇷 é(é) end", row(t, 9))
    }

    /** A VS16 that makes the last cell's character wide moves it to the next row, as a wide character would. */
    @Test fun vs16AtTheLastColumnWraps() {
        val t = Terminal(10, 3, 0)
        t.write("123456789❤️")
        assertEquals("123456789", row(t, 0))
        assertEquals("❤️", row(t, 1))
        assertEquals(true, t.buffer.lines[1]!!.isWrapped)
    }

    /** tmux 3.4 scrolling a row that begins with a wide character carried over from the row above. */
    @Test fun tmuxWideRedrawKeepsTheCharacter() {
        val t = Terminal(10, 3, 0)
        t.write("\u001b[2;1H색\b\u001b[1K\u001b[C \u001b[K긴 줄")
        assertEquals("색 긴 줄", row(t, 1))
    }

    /** The same with colours, as tmux sends it: SGR between the character and BS. */
    @Test fun tmuxWideRedrawWithColours() {
        val t = Terminal(10, 3, 0)
        t.write("\u001b[2;1H\u001b[44m색\u001b[49m\b\u001b[1K\u001b[C\u001b[44m \u001b[49m\u001b[K\u001b[44m긴 줄\u001b[49m")
        assertEquals("색 긴 줄", row(t, 1))
    }

    @Test fun otherEraseSequencesStillErase() {
        val cases = mapOf(
            "색\u001b[1K" to "",                  // no BS: cursor after the character, EL1 erases it
            "x색\b\u001b[1K" to "",               // not at column 0
            "색 \b\b\u001b[1K" to "",             // something printed in between
            "색\b\u001b[m\u001b[1K" to "",        // another sequence in between
            "색\b\u001b[2K" to "",                // erase the whole line
            "색\b\b\u001b[1K" to "",              // BS twice: column 0
            "ab\b\u001b[1K" to "",                    // narrow characters
        )
        for ((input, want) in cases) {
            val t = Terminal(10, 3, 0)
            t.write(input)
            assertEquals(input.map { Integer.toHexString(it.code) }.toString(), want, row(t, 0).trim())
        }
    }

    /**
     * Random clusters, cursor moves and erases at small widths: no exception, and every wide cell
     * keeps its right half. (Insert/delete characters, insert mode and DECAWM off are left out:
     * xterm.js itself leaves split wide cells with them, so the property does not hold there.)
     */
    @Test fun fuzzClustersKeepCellsConsistent() {
        val pieces = listOf(
            "a", "\uAC00", "\u2764", "\uFE0F", "\uFE0E", "\uD83D\uDC4D", "\uD83C\uDFFD", "\uD83C\uDDF0", "\uD83C\uDDF7",
            "\u200D", "\u0301", "\u20E3", "1", " ", "\b", "\r", "\n", "\u001b[1K", "\u001b[K", "\u001b[C", "\u001b[D",
            "\u001b[2;1H", "\u001b[44m", "\u001b[m", "\u001b[2J", "\u001b[2K", "\u001b[2X",
        )
        val rnd = java.util.Random(20261215)
        val c = CellData()
        val failures = ArrayList<String>()
        repeat(3000) { n ->
            val cols = 2 + rnd.nextInt(6)
            val t = Terminal(cols, 3, 5)
            val sb = StringBuilder()
            repeat(40) { sb.append(pieces[rnd.nextInt(pieces.size)]) }
            t.write(sb.toString())
            for (y in 0 until t.buffer.lines.length) {
                val line = t.buffer.lines[y]!!
                for (x in 0 until cols) {
                    if (line.loadCell(x, c).getWidth() == 2 && (x + 1 >= cols || line.loadCell(x + 1, c).getWidth() != 0)) {
                        failures.add("case $n cols=$cols row=$y x=$x: " + sb.toString().map { if (it.code < 32 || it.code > 126) "\\u%04x".format(it.code) else it.toString() }.joinToString(""))
                    }
                }
            }
        }
        assertEquals(failures.take(3).joinToString("\n"), 0, failures.size)
    }
}
