package dev.panoterm.term

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TmuxCommandTest {
    private val cmd = TermSession.tmuxCommand("main")

    @Test fun wrappedInShSingleQuotes() {
        assertTrue(cmd.startsWith("exec sh -c '"))
        assertTrue(cmd.endsWith("'"))
        // The script itself must not contain single quotes (would break the wrapper).
        assertFalse(cmd.removePrefix("exec sh -c '").removeSuffix("'").contains('\''))
    }

    @Test fun looksInCommonLocations() {
        assertTrue(cmd.contains("/opt/homebrew/bin/tmux"))
        assertTrue(cmd.contains("-lc \"command -v tmux\""))
        assertTrue(cmd.contains("-u new -A -s main"))
        assertTrue(cmd.contains("777;panoterm;notmux"))
    }

    /** KillUserProcesses=yes would kill a server left in the SSH login's scope when the login ends. */
    @Test fun startsServerOutsideTheLoginScope() {
        assertTrue(cmd.contains("systemd-run --user --scope -q --collect \"\$T\" -u new-session -d -s main"))
        // Only when no server runs yet; the attach itself stays the same.
        assertTrue(cmd.indexOf("list-sessions") < cmd.indexOf("systemd-run"))
        assertTrue(cmd.indexOf("systemd-run") < cmd.indexOf("-u new -A -s main"))
    }

    /** Mouse on, so a swipe scrolls tmux history; not when the user's tmux config sets the mouse. */
    @Test fun turnsMouseOnUnlessConfigured() {
        assertTrue(cmd.contains("-u new -A -s main \\; set -q mouse on"))
        assertTrue(cmd.contains("grep -qsw mouse \"\$HOME/.tmux.conf\""))
        assertTrue(cmd.indexOf("grep -qsw mouse") < cmd.indexOf("set -q mouse on"))
    }

    @Test fun installerIsQuotedSafelyAndCoversPackageManagers() {
        val inst = TermSession.installTmuxCommand("main")
        assertTrue(inst.startsWith("exec sh -c '") && inst.endsWith("'"))
        assertFalse(inst.removePrefix("exec sh -c '").removeSuffix("'").contains('\''))
        listOf("apt-get", "dnf", "yum", "pacman", "zypper", "apk add", "brew", "pkg install").forEach {
            assertTrue("missing $it", inst.contains(it))
        }
        // After installing it attaches to tmux the same way as a normal connect.
        assertTrue(inst.contains("-u new -A -s main"))
    }

    /** Writes the generated scripts to files so they can be exercised with a real sh. */
    @Test fun dumpScript() {
        val dir = java.io.File(System.getProperty("java.io.tmpdir")!!)
        java.io.File(dir, "panoterm-tmux-cmd.txt").writeText(cmd)
        java.io.File(dir, "panoterm-tmux-install.txt").writeText(TermSession.installTmuxCommand("main"))
    }
}
