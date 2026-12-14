package dev.panoterm.term.vt

import org.junit.Assert.assertEquals
import org.junit.Test

/** Mouse reports as xterm.js sends them: a click is a press and a release. */
class MouseReportTest {
    private fun clicks(modes: String, vararg events: Terminal.MouseEvent): String {
        val t = Terminal(80, 24, 0)
        val out = StringBuilder()
        t.listener = object : Terminal.Listener {
            override fun onData(data: String) { out.append(data) }
            override fun onBinary(data: String) { out.append(data) }
            override fun onResize(cols: Int, rows: Int) {}
            override fun onScroll(ydisp: Int) {}
            override fun onColors() {}
        }
        t.write(modes)
        for (e in events) t.mouse(e)
        return out.toString()
    }

    private fun left(col: Int, row: Int, action: Int) = Terminal.MouseEvent(col, row, 0, 0, Terminal.MOUSE_LEFT, action)

    @Test fun releaseIsReported() {
        assertEquals("\u001b[<0;3;2M\u001b[<0;3;2m",
            clicks("\u001b[?1000h\u001b[?1006h", left(2, 1, Terminal.MOUSE_DOWN), left(2, 1, Terminal.MOUSE_UP)))
        // X10 encoding: release is button 3.
        assertEquals("\u001b[M #\"\u001b[M##\"",
            clicks("\u001b[?1000h", left(2, 1, Terminal.MOUSE_DOWN), left(2, 1, Terminal.MOUSE_UP)))
    }

    @Test fun dragIsReportedWithTheButtonHeld() {
        assertEquals("\u001b[<0;1;5M\u001b[<32;4;2M\u001b[<0;4;2m",
            clicks("\u001b[?1002h\u001b[?1006h", left(0, 4, Terminal.MOUSE_DOWN), left(3, 1, Terminal.MOUSE_MOVE), left(3, 1, Terminal.MOUSE_UP)))
    }

    @Test fun sidewaysWheelActionsAreForTheWheelOnly() {
        assertEquals("", clicks("\u001b[?1000h\u001b[?1006h", left(0, 0, Terminal.MOUSE_WHEEL_LEFT)))
    }
}
