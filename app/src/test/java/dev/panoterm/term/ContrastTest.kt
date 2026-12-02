package dev.panoterm.term

import dev.panoterm.term.vt.Theme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContrastTest {
    @Test fun contrastRatioEnds() {
        assertEquals(21f, TerminalView.contrast(0x000000, 0xFFFFFF), 0.01f)
        assertEquals(1f, TerminalView.contrast(0x123456, 0x123456), 0.001f)
    }

    /** tmux's default status line is black (0) on green (2): it must read in both themes. */
    @Test fun tmuxStatusLineReadsInBothThemes() {
        for (s in listOf(Theme.LIGHT, Theme.DARK)) {
            val bg = s.ansi[2]
            val fg = TerminalView.readableOn(bg, s.ansi[0], s.foreground, s.background)
            assertTrue("contrast ${TerminalView.contrast(fg, bg)}", TerminalView.contrast(fg, bg) >= TerminalView.MIN_CONTRAST)
        }
    }

    @Test fun readableTextIsLeftAlone() {
        val s = Theme.LIGHT
        // Light theme, palette blue text on white-ish grey cell: already readable, kept.
        assertEquals(s.ansi[4], TerminalView.readableOn(0xFFFFFF, s.ansi[4], s.foreground, s.background))
        // Dark theme default: tmux black on green already reads, kept.
        val d = Theme.DARK
        assertEquals(d.ansi[0], TerminalView.readableOn(d.ansi[2], d.ansi[0], d.foreground, d.background))
    }

    /** Every 16-color pair ends up at least readable, whichever theme. */
    @Test fun all16PairsReadable() {
        for (s in listOf(Theme.LIGHT, Theme.DARK)) for (b in 0 until 16) for (f in 0 until 16) {
            val bg = s.ansi[b]
            val fg = TerminalView.readableOn(bg, s.ansi[f], s.foreground, s.background)
            val best = maxOf(TerminalView.contrast(s.foreground, bg), TerminalView.contrast(s.background, bg))
            assertTrue("fg $f on bg $b", TerminalView.contrast(fg, bg) >= minOf(TerminalView.MIN_CONTRAST, best))
        }
    }
}
