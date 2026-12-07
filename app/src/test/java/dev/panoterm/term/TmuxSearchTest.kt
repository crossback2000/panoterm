package dev.panoterm.term

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit

class TmuxSearchTest {
    private fun script(cmd: String) = cmd.removePrefix("sh -c '").removeSuffix("'")

    @Test fun anyQueryStaysInsideTheSingleQuotes() {
        val nasty = "it's \"\$(rm -rf ~)\" `x` \\ \$HOME ; | & 한글"
        for (op in TmuxSearch.Op.entries) {
            val cmd = TmuxSearch.command("main", op, nasty)
            assertTrue(cmd.startsWith("sh -c '") && cmd.endsWith("'"))
            assertFalse("$op", script(cmd).contains('\''))
            assertFalse("$op", script(cmd).contains("rm -rf"))
        }
    }

    @Test fun sessionNameIsSanitized() {
        assertTrue(TmuxSearch.command("a b;c", TmuxSearch.Op.OLDER, "x").contains("P=\"=a_b_c:\""))
    }

    @Test fun octalEncodesUtf8Bytes() {
        assertEquals("\\101\\047", TmuxSearch.octal("A'"))
        assertEquals("\\355\\225\\234", TmuxSearch.octal("한"))
    }

    @Test fun smartCase() {
        assertTrue(TmuxSearch.smartCaseFold("error"))
        assertFalse(TmuxSearch.smartCaseFold("Error"))
        assertTrue(TmuxSearch.command("m", TmuxSearch.Op.START, "error").contains("grep -c -i -F"))
        assertTrue(TmuxSearch.command("m", TmuxSearch.Op.START, "Error").contains("grep -c -F"))
    }

    @Test fun parseCount() {
        assertEquals(12, TmuxSearch.parseCount("N 12\n"))
        assertEquals(0, TmuxSearch.parseCount("N 0"))
        assertNull(TmuxSearch.parseCount("E\n"))
        assertNull(TmuxSearch.parseCount(null))
    }

    // ---- against a real tmux (skipped where there is none, e.g. CI) ----

    /**
     * A private tmux server under [dir]: TMUX_TMPDIR points the app's commands at it, and TMUX /
     * TMUX_PANE are removed so a test JVM started inside the user's tmux cannot reach that server.
     */
    private class PrivateTmux(val dir: File) {
        val sock: File = run {
            val uid = ProcessBuilder("id", "-u").start().inputStream.bufferedReader().readText().trim()
            val d = Files.createDirectory(dir.toPath().resolve("tmux-$uid"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
            d.resolve("default").toFile()
        }

        fun sh(cmd: String): String {
            val p = ProcessBuilder("env", "-u", "TMUX", "-u", "TMUX_PANE", "TMUX_TMPDIR=$dir", "LANG=C.UTF-8", "sh", "-c", cmd)
                .redirectErrorStream(true).start()
            p.waitFor(10, TimeUnit.SECONDS)
            return p.inputStream.bufferedReader().readText()
        }

        /** tmux by explicit socket path: never the user's server. */
        fun t(args: String) = sh("tmux -S '$sock' $args")

        /** Same, with the arguments passed as they are (no shell in between). */
        fun tmux(vararg args: String) {
            ProcessBuilder(listOf("env", "-u", "TMUX", "-u", "TMUX_PANE", "LANG=C.UTF-8", "tmux", "-S", sock.path) + args)
                .redirectErrorStream(true).start().waitFor(10, TimeUnit.SECONDS)
        }
    }

    private fun hasTmux() = runCatching {
        ProcessBuilder("sh", "-c", "command -v tmux").start().inputStream.bufferedReader().readText().isNotBlank()
    }.getOrDefault(false)

    @Test fun searchesTmuxHistory() {
        assumeTrue(hasTmux())
        val dir = Files.createTempDirectory("pt-tmux").toFile()
        val tm = PrivateTmux(dir)
        val s = "panoterm_test"
        tm.tmux(
            "-f", "/dev/null", "-u", "new", "-d", "-s", s, "-x", "80", "-y", "10",
            "for i in \$(seq 1 40); do echo row \$i 안녕 it\\'s; done; sleep 30",
        )
        try {
            Thread.sleep(800)
            assumeTrue("private tmux server did not start", tm.sock.exists())
            fun pos() = tm.t("display -p -t =$s: \"#{pane_in_mode} #{e|-:#{e|+:#{history_size},#{copy_cursor_y}},#{scroll_position}}\"").trim()
            val q = "안녕 it's"
            assertEquals(40, TmuxSearch.parseCount(tm.sh(TmuxSearch.command(s, TmuxSearch.Op.START, q))))
            val newest = pos()
            assertTrue(newest, newest.startsWith("1 "))
            tm.sh(TmuxSearch.command(s, TmuxSearch.Op.OLDER, q))
            val older = pos()
            assertEquals(newest.substringAfter(' ').toInt() - 1, older.substringAfter(' ').toInt())
            tm.sh(TmuxSearch.command(s, TmuxSearch.Op.NEWER, q))
            assertEquals(newest, pos())
            tm.sh(TmuxSearch.command(s, TmuxSearch.Op.END, q))
            assertTrue(pos().startsWith("0 "))
            // No match: count 0, copy mode untouched.
            assertEquals(0, TmuxSearch.parseCount(tm.sh(TmuxSearch.command(s, TmuxSearch.Op.START, "zzz"))))
            assertTrue(pos().startsWith("0 "))
        } finally {
            if (tm.sock.exists()) tm.t("kill-server")
            dir.deleteRecursively()
        }
    }
}
