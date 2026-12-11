package dev.panoterm.term

/**
 * What an agent (Claude Code, a build...) in a session or tmux window is doing, for the
 * status tabs. Ordered by how urgently the user should look: WAITING beats WORKING beats IDLE.
 */
enum class AgentState { OFFLINE, IDLE, WORKING, WAITING }

fun maxState(a: AgentState, b: AgentState): AgentState = if (a.ordinal >= b.ordinal) a else b

/**
 * Activity of one session from its raw output stream (works without tmux and while no
 * screen shows the session):
 *  - WAITING: an approval prompt is on screen, or the program rang the bell / sent a
 *    notification (Claude Code's Notification hook) and the user hasn't answered or looked yet.
 *  - WORKING: steady output (a spinner, a build log). Echo of the user's own typing and
 *    occasional redraws (a tmux status clock) don't count.
 */
class ActivityTracker(private val now: () -> Long = System::currentTimeMillis) {
    private val chunks = LongArray(64)
    private var head = 0
    private var count = 0
    private var lastInput = 0L
    @Volatile var promptOnScreen = false
    @Volatile var attention = false
        private set

    @Synchronized
    fun onOutput() {
        val t = now()
        if (t - lastInput < ECHO_MS) return
        chunks[head] = t
        head = (head + 1) % chunks.size
        if (count < chunks.size) count++
    }

    @Synchronized
    fun onInput() {
        lastInput = now()
        attention = false
    }

    fun onAttention() { attention = true }

    /** The user is looking at this session: a bell or notification has been seen. */
    fun seen() { attention = false }

    @Synchronized
    fun state(): AgentState {
        if (promptOnScreen || attention) return AgentState.WAITING
        val since = now() - WINDOW_MS
        var recent = 0
        for (i in 0 until count) if (chunks[i] >= since) recent++
        return if (recent >= WORKING_CHUNKS) AgentState.WORKING else AgentState.IDLE
    }

    companion object {
        const val ECHO_MS = 800L
        const val WINDOW_MS = 3000L
        /** A spinner redraws many times a second; a tmux status clock at most once. */
        const val WORKING_CHUNKS = 6
    }
}

/** One tmux window of the session, as last polled. */
data class TmuxWindow(
    val index: Int,
    val name: String,
    val command: String,
    val active: Boolean,
    val state: AgentState,
    /** Hash of the visible pane text: a change between polls = something is running. */
    val hash: Int,
    /** The server's checksum of the pane, sent back with the next poll ("" = none). */
    val sum: String = "",
    /** [state] for when the pane stays as it is (nothing changing on it). */
    val restState: AgentState = AgentState.IDLE,
)

object TmuxStatus {
    private const val RS = '\u001e'
    private const val US = '\u001f'
    /** Line sent instead of the pane tail when its checksum matches the one the app sent. */
    private const val GS = "\u001d"
    /** Script lines that set T to the tmux binary (empty when there is none). No single quotes. */
    const val FIND_TMUX = "T=\n" +
        "for t in tmux /opt/homebrew/bin/tmux /usr/local/bin/tmux /home/linuxbrew/.linuxbrew/bin/tmux " +
        "\"\$HOME/.local/bin/tmux\" \"\$HOME/.nix-profile/bin/tmux\" /run/current-system/sw/bin/tmux; do " +
        "if command -v \"\$t\" >/dev/null 2>&1; then T=\$t; break; fi; done"

    /** Pane lines sent per window: enough for Claude Code's approval box and status line. */
    const val TAIL_LINES = 40

    /**
     * Server-side script listing the windows of tmux session [name]. Output per window: a header
     * "<RS>W\t<index>\t<active>\t<command>\t<name>", a line "<US><cksum of the whole visible
     * pane>", then only the last [TAIL_LINES] pane lines (prompt and status detection look at the
     * bottom; the checksum still catches a change anywhere). This runs every 2–5 s over mobile
     * data, so the full panes of every window would add up to many MB per hour.
     * [known] (window index to the checksum from the last poll) skips the tail of windows whose
     * pane has not changed since: the server then sends a lone GS line, and the app keeps what it
     * concluded from that pane before. With Claude idle in most windows this is most of the data.
     * Prints nothing when tmux or the session is missing.
     * -u: without a UTF-8 locale (Tailscale SSH and some sshd setups pass no LANG to commands)
     * tmux writes format output with every tab and non-ASCII character replaced by "_", and
     * the tab-separated header could not be read at all.
     * Same quoting rules as [TermSession.tmuxCommand] (no single quotes inside).
     */
    fun pollCommand(name: String, known: Map<Int, String> = emptyMap()): String {
        val n = name.replace(Regex("[^A-Za-z0-9_.-]"), "_")
        // cksum prints "<crc> <length>": only digits and a space, so nothing here can break the quoting.
        val k = known.entries.filter { it.value.matches(Regex("[0-9]+ [0-9]+")) }.joinToString(",") { "${it.key}:${it.value}" }
        val script = listOf(
            FIND_TMUX,
            "[ -n \"\$T\" ] || exit 0",
            "K=\",$k,\"",
            "\"\$T\" -u list-windows -t \"=$n\" -F \"#{window_index}\t#{window_active}\t#{pane_current_command}\t#{window_name}\" 2>/dev/null |",
            "while IFS=\"\t\" read -r i a c w; do",
            "p=\$(\"\$T\" capture-pane -p -J -t \"=$n:\$i\" 2>/dev/null)",
            "printf \"\\036W\\t%s\\t%s\\t%s\\t%s\\n\" \"\$i\" \"\$a\" \"\$c\" \"\$w\"",
            "s=\$(printf %s \"\$p\" | cksum)",
            "printf \"\\037%s\\n\" \"\$s\"",
            "case \"\$K\" in *\",\$i:\$s,\"*) printf \"\\035\\n\" ;; *) printf \"%s\\n\" \"\$p\" | tail -n $TAIL_LINES ;; esac",
            "done",
        )
        return "sh -c '${script.joinToString("\n")}'"
    }

    /** Command that makes the attached client show window [index] of session [name]. */
    fun selectCommand(name: String, index: Int): String {
        val n = name.replace(Regex("[^A-Za-z0-9_.-]"), "_")
        return "sh -c 'for t in tmux /opt/homebrew/bin/tmux /usr/local/bin/tmux /home/linuxbrew/.linuxbrew/bin/tmux " +
            "\"\$HOME/.local/bin/tmux\" \"\$HOME/.nix-profile/bin/tmux\" /run/current-system/sw/bin/tmux; do " +
            "if command -v \"\$t\" >/dev/null 2>&1; then exec \"\$t\" select-window -t \"=$n:$index\"; fi; done'"
    }

    /**
     * Parses [pollCommand]'s output. [previous] (by window index) gives the last hashes so a
     * pane whose text changed since the last poll counts as WORKING.
     */
    fun parse(out: String, previous: Map<Int, TmuxWindow>): List<TmuxWindow> {
        val result = mutableListOf<TmuxWindow>()
        val blocks = out.split(RS).filter { it.startsWith("W\t") }
        for (b in blocks) {
            val nl = b.indexOf('\n').let { if (it < 0) b.length else it }
            val head = b.substring(2, nl).split('\t', limit = 4)
            val index = head.getOrNull(0)?.trim()?.toIntOrNull() ?: continue
            var lines = if (nl < b.length) b.substring(nl + 1).split('\n') else emptyList()
            // Checksum of the whole pane from the server (older scripts: hash the text here).
            val sum = lines.firstOrNull()?.takeIf { it.startsWith(US) }
            if (sum != null) lines = lines.drop(1)
            val old = previous[index]
            val state: AgentState
            val rest: AgentState
            val hash: Int
            if (lines.firstOrNull() == GS) {
                // The server skipped the pane: it is the same as at the last poll.
                rest = old?.restState ?: AgentState.IDLE
                state = rest
                hash = sum?.hashCode() ?: old?.hash ?: 0
            } else {
                val text = lines.dropLastWhile { it.isBlank() }
                hash = sum?.hashCode() ?: text.joinToString("\n").hashCode()
                rest = classify(text, changed = false)
                state = classify(text, changed = old != null && old.hash != hash)
            }
            result += TmuxWindow(
                index = index,
                active = head.getOrNull(1)?.trim() == "1",
                command = head.getOrNull(2)?.trim().orEmpty(),
                name = head.getOrNull(3)?.trim().orEmpty(),
                state = state,
                hash = hash,
                sum = sum?.removePrefix(US.toString())?.trim().orEmpty(),
                restState = rest,
            )
        }
        return result
    }

    fun classify(lines: List<String>, changed: Boolean): AgentState = when {
        findPrompt(lines) -> AgentState.WAITING
        // Claude Code's status line while it works: "✻ Thinking… (12s · esc to interrupt)".
        lines.takeLast(12).any { it.contains("esc to interrupt", ignoreCase = true) } -> AgentState.WORKING
        changed -> AgentState.WORKING
        else -> AgentState.IDLE
    }

    /** A choice prompt in the pane: the same detection as on screen ([PanoText.findPrompt]). */
    fun findPrompt(lines: List<String>): Boolean = PanoText.findPrompt(lines) != null
}

/**
 * Notices that Claude has finished a turn, for a "work finished" notification without any
 * server-side hook: it was WORKING for at least [minWorkMs] (a quick answer doesn't count), then
 * IDLE for [quietMs] (a moment between steps doesn't count). WAITING (an approval prompt, a
 * bell or a hook notification) and OFFLINE cancel it: the user has already been told, or there is
 * nothing to report.
 */
class DoneDetector(private val minWorkMs: Long = 15_000, private val quietMs: Long = 3_000) {
    private var workStart = 0L
    private var armed = false
    private var idleSince = 0L

    /** Feed the session's state about once a second. True exactly once when the work has ended. */
    fun update(state: AgentState, now: Long): Boolean {
        when (state) {
            AgentState.WORKING -> {
                if (workStart == 0L) workStart = now
                idleSince = 0L
                if (now - workStart >= minWorkMs) armed = true
            }
            AgentState.IDLE -> {
                workStart = 0L
                if (armed) {
                    if (idleSince == 0L) idleSince = now
                    if (now - idleSince >= quietMs) { reset(); return true }
                }
            }
            else -> reset()
        }
        return false
    }

    fun reset() { workStart = 0L; armed = false; idleSince = 0L }
}
