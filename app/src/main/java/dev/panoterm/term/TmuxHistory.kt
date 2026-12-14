package dev.panoterm.term

/**
 * The history of the tmux pane on screen, for the local history view and for copying beyond one
 * screen. With tmux attached the terminal only holds what tmux draws (the alternate screen, no
 * scrollback); the lines above live in tmux. They are fetched over the side channel
 * ([TermSession.execQuiet]) with `capture-pane -p -e -J` (colors kept, wrapped rows joined so they
 * re-wrap at the view's width), [PAGE] rows at a time, newest first.
 *
 * Paging does not rely on line numbers: new output pushes the history up and, at tmux's
 * history-limit, trims its oldest lines without saying how many. Each older page overlaps the
 * lines already fetched by [OVERLAP] rows and is joined where its text matches them ([mergeOlder]).
 *
 * The same script also reports the pane's state ([Pane]), which decides how a selection can go
 * past the screen: the history view for programs that print into the pane's history (a shell,
 * Claude Code's default mode, agy), or handing the drag to a program that draws its own screen
 * and takes the mouse (Claude Code's fullscreen mode), which then copies through a tmux buffer.
 */
object TmuxHistory {
    /** Rows per fetch: about 40–80 KB with colors, well under the side channel's 256 KB. */
    const val PAGE = 1000
    /** Rows an older page shares with the lines already fetched, to find where it joins. */
    const val OVERLAP = 40
    /** Lines kept at most (joined lines; each may wrap to several rows). */
    const val MAX_LINES = 20000
    /** Lines compared to find where an older page joins. */
    private const val ANCHOR = 8
    private const val END = "\u001eEND"

    data class Pane(
        /** The program in the pane drew on its own alternate screen (vim, less, Claude Code fullscreen). */
        val alternate: Boolean,
        /** The program in the pane takes mouse events itself. */
        val mouse: Boolean,
        /** tmux copy mode (or another mode) is on in the pane. */
        val inMode: Boolean,
        val width: Int,
        val height: Int,
        val top: Int,
        val left: Int,
        val historySize: Int,
        /** Newest tmux buffer before a drag was handed over ("name created"), "" for none. */
        val topBuffer: String,
    ) {
        /** Its history can be shown locally: the program prints into the pane and leaves the mouse to tmux. */
        val historyView get() = !alternate && !mouse && !inMode
        /** A drag past the screen goes to the program: it scrolls and selects by itself. */
        val handsOver get() = mouse && !inMode
    }

    class Capture(val pane: Pane, val lines: List<String>?)

    /** Pane state, and when [start] is given the rows [start]..[end] (end null = the screen's last row). */
    fun command(name: String, start: Int? = null, end: Int? = null): String {
        val n = name.replace(Regex("[^A-Za-z0-9_.-]"), "_")
        val fmt = "S #{alternate_on} #{mouse_any_flag} #{pane_in_mode} #{pane_width} #{pane_height} #{pane_top} #{pane_left} #{history_size}"
        // One tmux command for the state and the capture, so no output can come in between.
        val capture = if (start == null) "" else
            " \\; capture-pane -p -e -J -t \"\$P\" -S $start" + (if (end != null) " -E $end" else "")
        val script = listOf(
            TmuxStatus.FIND_TMUX,
            "[ -n \"\$T\" ] || exit 0",
            "P=\"=$n:\"",
            "\"\$T\" -u list-buffers -F \"B #{buffer_name} #{buffer_created}\" 2>/dev/null | head -n 1",
            "\"\$T\" -u display -p -t \"\$P\" \"$fmt\"$capture 2>/dev/null || exit 0",
            "printf \"\\036END\\n\"",
        )
        return "sh -c '${script.joinToString("\n")}'"
    }

    /** null: no tmux, no such session, or the output was cut short. */
    fun parse(out: String?, captured: Boolean): Capture? {
        if (out == null) return null
        val all = out.split('\n')
        val s = all.indexOfFirst { it.startsWith("S ") }
        if (s < 0) return null
        val f = all[s].split(' ')
        if (f.size < 9) return null
        fun int(i: Int) = f[i].trim().toIntOrNull() ?: 0
        val buffer = all.subList(0, s).firstOrNull { it.startsWith("B ") }?.substring(2)?.trim() ?: ""
        val pane = Pane(int(1) == 1, int(2) == 1, int(3) == 1, int(4), int(5), int(6), int(7), int(8), buffer)
        if (!captured) return Capture(pane, null)
        val e = all.lastIndexOf(END)
        if (e < s) return null // cut short: the end marker never came
        return Capture(pane, all.subList(s + 1, e).toList())
    }

    /** Text of a captured line without its color sequences and trailing blanks. */
    fun plain(line: String): String = SGR.replace(line, "").trimEnd()

    private val SGR = Regex("\u001b\\[[0-9;:]*m")

    /**
     * [current] (oldest first) with the lines of the older [page] that come before it, or null
     * when the page does not join it. The page ends [OVERLAP] rows into [current]; where it joins
     * is found by text, the match nearest the expected place winning when lines repeat. The line
     * the page shares with [current]'s first one replaces it: a capture that began in the middle
     * of a wrapped line has only its tail.
     */
    fun mergeOlder(current: List<String>, page: List<String>): List<String>? {
        if (current.isEmpty() || page.isEmpty()) return null
        val from = if (current.size >= 2) 1 else 0
        val anchor = current.subList(from, minOf(current.size, from + ANCHOR)).map(::plain)
        val pagePlain = page.map(::plain)
        val expected = page.size - OVERLAP + from
        var best = -1
        for (j in pagePlain.indices) {
            val n = minOf(anchor.size, pagePlain.size - j)
            if (n < minOf(anchor.size, 2)) break
            var ok = true
            for (t in 0 until n) if (pagePlain[j + t] != anchor[t]) { ok = false; break }
            if (ok && (best < 0 || kotlin.math.abs(j - expected) < kotlin.math.abs(best - expected))) best = j
        }
        val first = best - from // where current[0] is in the page
        if (best < 0 || first <= 0) return null
        val out = ArrayList<String>(first + current.size)
        out.addAll(page.subList(0, first))
        if (from == 1) { out.add(page[first]); out.addAll(current.subList(1, current.size)) } else out.addAll(current)
        return out
    }

    /**
     * Waits up to about [seconds] for a tmux buffer newer than [before] ("name created", from
     * [Pane.topBuffer]) and prints "N" and its text, or "X" when none came.
     */
    fun newBufferCommand(before: String, seconds: Int = 2): String {
        val old = before.replace(Regex("[^A-Za-z0-9_. -]"), "")
        val tries = seconds * 10
        val script = listOf(
            TmuxStatus.FIND_TMUX,
            "[ -n \"\$T\" ] || { echo X; exit 0; }",
            "i=0",
            "while [ \$i -lt $tries ]; do",
            "B=\$(\"\$T\" -u list-buffers -F \"#{buffer_name} #{buffer_created}\" 2>/dev/null | head -n 1)",
            "if [ -n \"\$B\" ] && [ \"\$B\" != \"$old\" ]; then echo N; \"\$T\" -u show-buffer -b \"\${B%% *}\"; exit 0; fi",
            "sleep 0.1; i=\$((i+1))",
            "done",
            "echo X",
        )
        return "sh -c '${script.joinToString("\n")}'"
    }

    /** The buffer's text from [newBufferCommand]'s output, or null when no new buffer came. */
    fun parseNewBuffer(out: String?): String? {
        if (out == null || !out.startsWith("N\n")) return null
        return out.substring(2).removeSuffix("\n").ifEmpty { null }
    }
}
