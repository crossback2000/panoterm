package dev.panoterm.term

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit

/**
 * The app's background tmux commands, run the way an SSH exec channel without a locale runs
 * them (Tailscale SSH passes no LANG): `env -i`. tmux then replaces tabs and non-ASCII text in
 * format output with "_" unless it is started with -u, and the status tabs found no windows.
 *
 * Uses a private tmux server (own TMUX_TMPDIR), never the user's sessions. Skipped without tmux.
 */
class TmuxNoLocaleTest {
    private lateinit var tmp: File
    /** The private server's socket: where tmux puts it for TMUX_TMPDIR=[tmp] (tmux-<uid>/default). */
    private lateinit var sock: File

    /**
     * Runs [script] for the private server only. TMUX and TMUX_PANE are always removed: a test
     * JVM started from inside tmux inherits them, and tmux then ignores TMUX_TMPDIR and talks to
     * the user's own server. [bare]: no locale at all, like an SSH exec channel without LANG.
     */
    private fun sh(script: String, bare: Boolean): String {
        val env = if (bare) listOf("env", "-i", "HOME=${System.getProperty("user.home")}", "PATH=/usr/bin:/bin", "TMUX_TMPDIR=$tmp")
        else listOf("env", "-u", "TMUX", "-u", "TMUX_PANE", "TMUX_TMPDIR=$tmp", "LANG=C.UTF-8")
        val p = ProcessBuilder(env + listOf("sh", "-c", script)).redirectErrorStream(true).start()
        p.waitFor(10, TimeUnit.SECONDS)
        return p.inputStream.bufferedReader().readText()
    }

    /** tmux on the private socket, by explicit path: never the user's server. */
    private fun t(args: String) = "tmux -S '$sock' $args"

    @Before fun setUp() {
        assumeTrue(runCatching { ProcessBuilder("sh", "-c", "command -v tmux").start().inputStream.bufferedReader().readText().isNotBlank() }.getOrDefault(false))
        tmp = Files.createTempDirectory("pt-tmux").toFile()
        val uid = ProcessBuilder("id", "-u").start().inputStream.bufferedReader().readText().trim()
        // tmux only uses a socket directory nobody else can enter.
        val dir = Files.createDirectory(tmp.toPath().resolve("tmux-$uid"), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        sock = dir.resolve("default").toFile()
        File(tmp, "한글").mkdirs()
        sh(t("-f /dev/null -u new -d -s main -n claude -x 80 -y 20 'sleep 60'") + " && " +
            t("-u new-window -d -t main:1 -n 작업 -c '$tmp/한글' 'sleep 60'") + " && " +
            t("-u new-window -d -t main:2 -n logs 'sleep 60'"), bare = false)
        Thread.sleep(300)
        assumeTrue("private tmux server did not start", sock.exists())
    }

    @After fun tearDown() {
        if (!::tmp.isInitialized) return
        if (::sock.isInitialized && sock.exists()) sh(t("kill-server"), bare = false)
        tmp.deleteRecursively()
    }

    @Test fun statusPollReadsEveryWindowWithoutLocale() {
        val out = sh(TmuxStatus.pollCommand("main").removePrefix("sh -c '").removeSuffix("'"), bare = true)
        val windows = TmuxStatus.parse(out, emptyMap())
        assertEquals(listOf(0, 1, 2), windows.map { it.index })
        assertEquals(listOf("claude", "작업", "logs"), windows.map { it.name })
        assertEquals(listOf(true, false, false), windows.map { it.active })
        assertEquals("sleep", windows[1].command)
    }

    @Test fun selectWindowWorksWithoutLocale() {
        sh(TmuxStatus.selectCommand("main", 2).removePrefix("sh -c '").removeSuffix("'"), bare = true)
        val windows = TmuxStatus.parse(sh(TmuxStatus.pollCommand("main").removePrefix("sh -c '").removeSuffix("'"), bare = true), emptyMap())
        assertEquals(2, windows.single { it.active }.index)
    }

    @Test fun paneFolderKeepsHangulWithoutLocale() {
        sh(t("select-window -t main:1"), bare = false)
        val cmd = Completion.cwdCommand("main", "~")
        // cwdCommand wraps the script in shq(): run it through sh exactly as the server would.
        val out = sh(cmd, bare = true)
        assertEquals("$tmp/한글", out.lineSequence().first { it.startsWith("CWD:") }.removePrefix("CWD:").trim())
    }
}
