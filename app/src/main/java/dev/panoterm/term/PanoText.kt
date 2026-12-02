package dev.panoterm.term

/**
 * Text analysis over terminal lines: table extraction (table lens), reader cards, approval
 * prompt detection, Claude Code input box / message / paragraph / sentence selection, and
 * scrollback search matching. Pure functions over strings (no terminal, no Android).
 *
 * Ported from the former WebView renderer's tables.js; the differential test
 * (PanoTextDifferentialTest) checks it against that JavaScript on recorded screens and random
 * inputs, so JavaScript's string semantics are reproduced on purpose: [isJsSpace] is JS's `\s`
 * (wider than Java's), [jsTrim] is String.prototype.trim, `$` is the end of input.
 */
object PanoText {
    data class Table(val header: Boolean, val rows: List<List<String>>)
    /** A choice prompt: question, numbered options, and whether the options are checkboxes ([multi]). */
    data class Prompt(val q: String, val opts: List<Pair<String, String>>, val multi: Boolean = false)
    data class RowRange(val start: Int, val end: Int, val text: String)
    data class Cell(val row: Int, val col: Int)
    data class Span(val s: Cell, val e: Cell, val text: String)

    // ---------- JavaScript string semantics ----------

    /** JavaScript's `\s`: ASCII whitespace, NBSP, the Unicode space separators, line separators, BOM. */
    fun isJsSpace(c: Char): Boolean = when (c) {
        ' ', '\t', '\n', '\u000B', '\u000C', '\r', '\u00A0', '\u1680', '\u2028', '\u2029', '\u202F', '\u205F', '\u3000', '\uFEFF' -> true
        else -> c in ' '..' '
    }

    /** `\s` inside a regex character class. */
    private const val S = "\\t\\n\\u000B\\f\\r \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF"
    private const val SP = "[$S]"

    fun jsTrim(s: String): String {
        var a = 0
        var b = s.length
        while (a < b && isJsSpace(s[a])) a++
        while (b > a && isJsSpace(s[b - 1])) b--
        return s.substring(a, b)
    }

    fun jsTrimStart(s: String): String { var a = 0; while (a < s.length && isJsSpace(s[a])) a++; return s.substring(a) }
    fun jsTrimEnd(s: String): String { var b = s.length; while (b > 0 && isJsSpace(s[b - 1])) b--; return s.substring(0, b) }

    private fun rx(p: String) = Regex(p)

    // ---------- tables ----------

    private val VBAR = rx("[│┃║]")
    private val BORDER_CHARS = rx("^[─-╿+|:\\- ]+\\z")
    private val BORDER_RUN = rx("[─━═╌╍┄┅┈┉\\-]{3,}")
    private val MD_BORDER = rx("^\\|($SP*:?-+:?$SP*\\|)+\\z")

    fun isBorder(s: String): Boolean {
        val t = jsTrim(s)
        if (t.length <= 2) return false
        if (BORDER_CHARS.containsMatchIn(t) && BORDER_RUN.containsMatchIn(t)) return true
        return MD_BORDER.containsMatchIn(t)
    }

    private fun isBoxRow(s: String) = VBAR.containsMatchIn(s) && !isBorder(s)
    private fun isMdRow(s: String): Boolean { val t = jsTrim(s); return t.length > 2 && t[0] == '|' && t[t.length - 1] == '|' && !isBorder(s) }
    private fun isTableLine(s: String) = isBorder(s) || isBoxRow(s) || isMdRow(s)

    fun cells(s: String): List<String> {
        var t = jsTrim(s)
        if (VBAR.containsMatchIn(t)) {
            t = t.replaceFirst(rx("^[│┃║]"), "").replaceFirst(rx("[│┃║]\\z"), "")
            return jsSplit(t, VBAR).map { jsTrim(it) }
        }
        t = t.replaceFirst(rx("^\\|"), "").replaceFirst(rx("\\|\\z"), "")
        return t.split('|').map { jsTrim(it) }
    }

    /** String.prototype.split with a regex (no captures): keeps empty leading / trailing pieces. */
    private fun jsSplit(s: String, r: Regex): List<String> = s.split(r)

    fun parseBlock(lines: List<String>): Table? =
        parseBlockRaw(lines)?.let { (header, rows) -> Table(header, rows.map { r -> r.map { it ?: "" } }) }

    /**
     * Rows of the table; null marks a hole: JavaScript wrote a later row line's cell past the
     * end of the first line's cells, leaving the ones in between unset (the reader skips them).
     */
    private fun parseBlockRaw(lines: List<String>): Pair<Boolean, List<List<String?>>>? {
        val n = lines.size
        var first = 0
        var last = n - 1
        while (first <= last && isBorder(lines[first])) first++
        while (last >= first && isBorder(lines[last])) last--
        if (first > last) return null
        var innerBorders = 0
        for (i in first..last) if (isBorder(lines[i])) innerBorders++
        val rows = ArrayList<MutableList<String?>>()
        var header = false
        if (innerBorders > 1) {
            var group: MutableList<String?>? = null
            for (i in first..last) {
                if (isBorder(lines[i])) { if (group != null) rows.add(group); group = null; continue }
                val c = cells(lines[i])
                if (group == null) group = c.toMutableList()
                else c.forEachIndexed { k, v ->
                    if (v.isNotEmpty()) {
                        while (group.size <= k) group.add(null)
                        val cur = group[k]
                        group[k] = if (!cur.isNullOrEmpty()) "$cur $v" else v
                    }
                }
            }
            if (group != null) rows.add(group)
            header = true
        } else {
            for (i in first..last) {
                if (isBorder(lines[i])) { if (rows.size == 1) header = true; continue }
                rows.add(cells(lines[i]).toMutableList())
            }
        }
        if (rows.size < 2) return null
        val width = rows.maxOf { it.size }
        if (width < 2) return null
        rows.forEach { r -> while (r.size < width) r.add("") }
        return header to rows
    }

    fun findTables(lines: List<String>): List<Table> {
        val tables = ArrayList<Table>()
        val block = ArrayList<String>()
        fun flush() {
            if (block.size >= 3) parseBlock(block)?.let { tables.add(it) }
            block.clear()
        }
        for (s in lines) if (isTableLine(s)) block.add(s) else flush()
        flush()
        return tables
    }

    fun tablesToCards(lines: List<String>): List<String> {
        val out = ArrayList<String>()
        val block = ArrayList<String>()
        fun flush() {
            val t = if (block.size >= 3) parseBlockRaw(block) else null
            if (t == null) { out.addAll(block); block.clear(); return }
            val (header, rows) = t
            val head = if (header) rows[0] else null
            val body = if (header) rows.drop(1) else rows
            for (r in body) {
                r.forEachIndexed { i, cell ->
                    if (cell == null) return@forEachIndexed // forEach skips holes
                    val label = if (head != null && !head.getOrNull(i).isNullOrEmpty()) head[i] + ": " else ""
                    out.add((if (i == 0) "▸ " else "   ") + label + cell)
                }
                out.add("")
            }
            block.clear()
        }
        for (s in lines) {
            if (isTableLine(s)) block.add(s)
            else { if (block.isNotEmpty()) flush(); out.add(s) }
        }
        if (block.isNotEmpty()) flush()
        return out
    }

    // ---------- reader ----------

    private val MSG_MARK_LINE = rx("^$SP*[⏺●]$SP")

    /** mode "last": from Claude's last response marker (⏺/●) to the end; otherwise the last 400 lines. */
    fun readerText(logical: List<String>, mode: String): String {
        val lines = logical.map { jsTrimEnd(it) }
        var start = maxOf(0, lines.size - 400)
        if (mode == "last") {
            for (i in lines.indices.reversed()) {
                if (MSG_MARK_LINE.containsMatchIn(lines[i])) { start = i; break }
            }
        }
        var end = lines.size
        while (end > start && jsTrim(lines[end - 1]).isEmpty()) end--
        return tablesToCards(lines.subList(start, end)).joinToString("\n")
    }

    // ---------- approval prompt ----------

    private val QUESTION = rx("(Do you want|Would you like|Allow |Proceed\\?|진행하시겠|허용하시겠)")
    private const val DOT = "[^\\n\\r\\u2028\\u2029]"
    private val OPTION = rx("^$SP*[│┃|]?$SP*(?:❯|›|>|▶)?$SP*(\\d)\\.$SP+($DOT+?)$SP*[│┃|]?$SP*\\z")
    private val LABEL_TAIL = rx("$SP{2,}$DOT*\\z")

    // Claude Code's spinner while it works: "* Slithering…", "* Transmogrifying… (7s · ↓ 177 tokens)",
    // "✻ Thinking… (12s · esc to interrupt)". Finished turns read "✻ Sautéed for 16s · done …".
    private val SPINNER = rx("^$SP*[·✢✳✶✻✽*]$SP+[^$S…]+…$SP*(?:\\(|\\z)")

    /** Claude Code is working (its spinner or "esc to interrupt" near the bottom of [view]). */
    fun agentBusy(view: List<String>): Boolean =
        view.takeLast(15).any { SPINNER.containsMatchIn(it) || it.contains("esc to interrupt", ignoreCase = true) }

    /** A choice prompt on screen: a selection menu ([findSelectMenu]), else a question with options ([findQuestionPrompt]). */
    fun findPrompt(view: List<String>): Prompt? = findSelectMenu(view) ?: findQuestionPrompt(view)

    // A menu item: optional cursor (❯ › ▶), number, label. Group 1 = cursor, 2 = number, 3 = label.
    private val MENU_ITEM = rx("^$SP*[│┃|]?$SP*(❯|›|▶)?$SP*(\\d{1,2})\\.$SP+($DOT+?)$SP*[│┃|]?$SP*\\z")
    private val MENU_RULE = rx("^$SP*[─━╌═┄┈]{3,}$SP*\\z")
    private val CHECKBOX = rx("^\\[[^\\]]?\\]")
    private val BULLET = rx("^[●○☐☒•◆◇]$SP*")

    private fun indentOf(s: String): Int { var i = 0; while (i < s.length && isJsSpace(s[i])) i++; return if (i == s.length) -1 else i }

    /**
     * A selection menu as Claude Code draws it, whatever the question says: the last line with a
     * cursor (`❯ 2. …`) and the numbered items around it (1, 2, 3 … in order, at least two), with
     * their wrapped or description lines indented deeper than the numbers and rules between items.
     * The line just above the items is the question; a rule there instead means the cursor line is
     * Claude's own input box (someone typing "1. …"), not a menu. Checkbox items (`[ ]`, `[✔]`)
     * make a multi-select menu: a number toggles an item there instead of answering.
     */
    fun findSelectMenu(view: List<String>): Prompt? {
        var ci = -1
        var col = 0
        for (i in view.indices.reversed()) {
            val m = MENU_ITEM.find(view[i]) ?: continue
            if (m.groups[1] == null) continue
            ci = i; col = m.groups[2]!!.range.first; break
        }
        if (ci < 0) return null
        fun inBlock(s: String): Boolean { val ind = indentOf(s); return ind < 0 || ind > col || MENU_ITEM.containsMatchIn(s) }
        var top = ci
        while (top > 0 && inBlock(view[top - 1])) top--
        if (top == 0) return null
        val qLine = view[top - 1]
        if (MENU_RULE.containsMatchIn(qLine)) return null
        var end = ci + 1
        while (end < view.size) {
            val s = view[end]
            if (inBlock(s)) { end++; continue }
            if (MENU_RULE.containsMatchIn(s)) {
                var j = end + 1
                while (j < view.size && indentOf(view[j]) < 0) j++
                if (j < view.size && MENU_ITEM.containsMatchIn(view[j])) { end = j; continue }
            }
            break
        }
        val opts = ArrayList<Pair<String, String>>()
        for (i in top until end) {
            val m = MENU_ITEM.find(view[i]) ?: continue
            opts.add(m.groupValues[2] to m.groupValues[3].replaceFirst(LABEL_TAIL, ""))
        }
        if (opts.size < 2 || opts.withIndex().any { (k, o) -> o.first != (k + 1).toString() }) return null
        val q = jsTrim(jsTrim(qLine.replace(rx("[│┃|]"), "")).replaceFirst(BULLET, ""))
        return Prompt(q, opts, multi = opts.any { CHECKBOX.containsMatchIn(it.second) })
    }

    /** The last question line in view followed by >= 2 numbered options, or null (the rules of the JavaScript reference). */
    fun findQuestionPrompt(view: List<String>): Prompt? {
        var qi = -1
        for (i in view.indices.reversed()) if (QUESTION.containsMatchIn(view[i])) { qi = i; break }
        if (qi < 0) return null
        val opts = ArrayList<Pair<String, String>>()
        for (i in qi + 1 until view.size) {
            val m = OPTION.find(view[i]) ?: continue
            opts.add(m.groupValues[1] to m.groupValues[2].replaceFirst(LABEL_TAIL, ""))
        }
        if (opts.size < 2) return null
        return Prompt(jsTrim(view[qi].replace(rx("[│┃|]"), "")), opts)
    }

    // ---------- Claude Code selection ----------

    /** Columns a string takes: wide (CJK, Hangul, fullwidth, emoji) characters take two. */
    fun strWidth(s: String): Int {
        var w = 0
        var i = 0
        while (i < s.length) {
            val c = s.codePointAt(i)
            i += Character.charCount(c)
            w += if ((c in 0x1100..0x115f) || (c in 0x2e80..0xa4cf) || (c in 0xac00..0xd7a3) ||
                (c in 0xf900..0xfaff) || (c in 0xfe30..0xfe4f) || (c in 0xff00..0xff60) ||
                (c in 0xffe0..0xffe6) || (c in 0x1f300..0x1faff) || (c in 0x20000..0x3fffd)) 2 else 1
        }
        return w
    }

    private val RULE = rx("^$SP*[╭╰]?[─━]{10,}[╮╯]?$SP*\\z")
    fun isRule(s: String) = RULE.containsMatchIn(s)
    private val BOX_FIRST = rx("^$SP*(?:[│┃|]$SP*)?[❯>][$S ]?")
    private val BOXED = rx("^$SP*[│┃|]")

    /**
     * The Claude Code input box around row [i]: (start, end) row indexes of the text rows and
     * what was typed — without "❯ ", the border and the indent, with the rows Claude broke to
     * fit the width joined again (a real line break stays). Null outside a box or when empty.
     */
    fun claudeInput(rows: List<String>, i: Int, cols: Int): RowRange? {
        if (i < 0 || i >= rows.size || isRule(rows[i])) return null
        var k = i
        var m = i
        while (k >= 0 && i - k <= 60 && !isRule(rows[k])) k--
        while (m < rows.size && m - i <= 60 && !isRule(rows[m])) m++
        if (k < 0 || m >= rows.size || !isRule(rows[k]) || !isRule(rows[m]) || m - k < 2) return null
        if (!BOX_FIRST.containsMatchIn(rows[k + 1])) return null
        val boxed = BOXED.containsMatchIn(rows[k + 1])
        val lines = ArrayList<String>()
        for (y in k + 1 until m) {
            var s = rows[y].replace('\u00A0', ' ')
            if (boxed) s = s.replaceFirst(rx("^$SP*[│┃|] ?"), "").replaceFirst(rx("[│┃|]$SP*\\z"), "")
            s = if (y == k + 1) s.replaceFirst(rx("^$SP*[❯>] ?"), "") else s.replaceFirst(rx("^ {1,2}"), "")
            lines.add(jsTrimEnd(s))
        }
        val width = cols - 4 - (if (boxed) 4 else 0)
        val text = StringBuilder(lines[0])
        for (j in 1 until lines.size) {
            val prev = lines[j - 1]
            val next = lines[j]
            val first = next.split(' ')[0]
            val wrapped = next != "" && prev != "" && strWidth(prev) + 1 + strWidth(first) > width
            if (wrapped) text.append(if (strWidth(prev) >= width) "" else " ").append(next)
            else text.append('\n').append(next)
        }
        if (jsTrim(text.toString()).isEmpty()) return null
        return RowRange(k + 1, m - 1, text.toString())
    }

    private val MSG_START = rx("^[●⏺❯](?:[$S ]|\\z)")
    private val TOOL_MARK = rx("^($SP*)⎿($SP)")
    private val INDENTED = rx("^[$S ]")
    private val NON_INDENTED_START = rx("^$SP")

    /**
     * The Claude Code message (reply, tool call or earlier prompt) row [i] belongs to. It starts
     * at a "● " row and runs over the indented and blank rows after it. The text drops the
     * "● " / "⎿" marks and the shared indent; Claude's own line breaks stay.
     */
    fun claudeBlock(rows: List<String>, i: Int, cols: Int): RowRange? {
        if (i < 0 || i >= rows.size) return null
        var k = i
        while (k >= 0 && i - k <= 2000) {
            val s = rows[k]
            if (MSG_START.containsMatchIn(s)) break
            if (isRule(s) || (jsTrim(s) != "" && !NON_INDENTED_START.containsMatchIn(s))) return null
            k--
        }
        if (k < 0 || !MSG_START.containsMatchIn(rows[k])) return null
        var m = k + 1
        while (m < rows.size && (jsTrim(rows[m]) == "" || INDENTED.containsMatchIn(rows[m])) && !isRule(rows[m])) m++
        var e = m - 1
        while (e > k && jsTrim(rows[e]) == "") e--
        if (i > e) return null
        val first = jsTrimEnd(rows[k].replace('\u00A0', ' ').replaceFirst(rx("^[●⏺❯] ?"), ""))
        val rest = ArrayList<String>()
        for (y in k + 1..e) {
            val r = rows[y].replace('\u00A0', ' ')
            val mark = TOOL_MARK.find(r)
            rest.add(jsTrimEnd(if (mark == null) r else r.replaceRange(mark.range, mark.groupValues[1] + " " + mark.groupValues[2])))
        }
        var indent = Int.MAX_VALUE
        for (s in rest) if (s != "") indent = minOf(indent, s.length - jsTrimStart(s).length)
        if (indent == Int.MAX_VALUE) indent = 0
        val out = listOf(first) + rest.map { if (indent >= it.length) "" else it.substring(indent) }
        val text = StringBuilder(out[0])
        for (j in 1 until out.size) {
            val prevWidth = strWidth(jsTrimEnd(rows[k + j - 1]))
            val wrapped = cols != 0 && out[j] != "" && out[j - 1] != "" && !PARA_START.containsMatchIn(rows[k + j]) &&
                prevWidth + 1 + strWidth(out[j].split(' ')[0]) > cols - 4
            text.append(if (wrapped) ' ' else '\n').append(out[j])
        }
        return RowRange(k, e, text.toString())
    }

    // ---------- paragraph / sentence selection ----------

    private val PARA_START = rx("^$SP*(?:[●⏺⎿](?:[$S ]|\\z)|[-*•·]$SP|\\d{1,3}[.)]$SP|[│┃├┌└╭╰|])")
    private val LEAD_MARK = rx("^$SP*(?:[●⏺⎿❯][$S ]?)?")
    private val LEAD_SPACE = rx("^$SP*")
    private fun blankRow(s: String?) = s == null || jsTrim(s) == ""

    private fun paragraphRows(rows: List<String>, i: Int): IntArray? {
        if (i < 0 || i >= rows.size || blankRow(rows[i]) || isRule(rows[i])) return null
        var k = i
        var m = i
        while (k > 0 && i - k < 400 && !PARA_START.containsMatchIn(rows[k]) && !blankRow(rows[k - 1]) && !isRule(rows[k - 1])) k--
        while (m + 1 < rows.size && m - i < 400 && !blankRow(rows[m + 1]) && !isRule(rows[m + 1]) && !PARA_START.containsMatchIn(rows[m + 1])) m++
        return intArrayOf(k, m)
    }

    private class FChar(val ch: String, val row: Int, val col: Int, val w: Int)

    private fun flowText(rows: List<String>, start: Int, end: Int, cols: Int, wrapped: List<Boolean>?): List<FChar> {
        val chars = ArrayList<FChar>()
        var prevWidth = 0
        for (y in start..end) {
            // tables.js meant to turn no-break spaces into spaces here but replaced ' ' with ' ':
            // they are kept, as they were.
            val s = rows[y]
            val soft = wrapped != null && wrapped.getOrElse(y) { false }
            val lead = if (soft) 0 else (if (y == start) LEAD_MARK.find(s)!!.value else LEAD_SPACE.find(s)!!.value).length
            val bodyStr = jsTrimEnd(s.substring(lead))
            if (y > start && !soft) {
                val first = strWidth(s.substring(lead).split(' ')[0])
                chars.add(FChar(if (prevWidth + 1 + first > cols - 4) " " else "\n", -1, -1, 0))
            }
            var col = strWidth(s.substring(0, lead))
            var k = 0
            while (k < bodyStr.length) {
                val cp = bodyStr.codePointAt(k)
                val ch = String(Character.toChars(cp))
                k += ch.length
                val w = strWidth(ch)
                chars.add(FChar(ch, y, col, w))
                col += w
            }
            prevWidth = col
        }
        return chars
    }

    private fun isSpaceStr(s: String) = s.any { isJsSpace(it) }

    private fun rangeOf(f: List<FChar>, a0: Int, b0: Int): Span? {
        var a = a0
        var b = b0
        while (a <= b && isSpaceStr(f[a].ch)) a++
        while (b >= a && isSpaceStr(f[b].ch)) b--
        if (a > b) return null
        val s = f[a]
        val e = f[b]
        return Span(Cell(s.row, s.col), Cell(e.row, e.col + e.w - 1), f.subList(a, b + 1).joinToString("") { it.ch })
    }

    private fun charIndexAt(f: List<FChar>, row: Int, col: Int): Int {
        var best = -1
        for (j in f.indices) {
            val c = f[j]
            if (c.row < 0) continue
            if (c.row < row || (c.row == row && c.col <= col)) best = j else break
        }
        return best
    }

    /** The paragraph around row [i] (first / last cell, clean text) or null. [wrapped][y]: row y continues y-1. */
    fun paragraphAt(rows: List<String>, i: Int, cols: Int, wrapped: List<Boolean>?): Span? {
        val p = paragraphRows(rows, i) ?: return null
        val f = flowText(rows, p[0], p[1], cols, wrapped)
        return if (f.isNotEmpty()) rangeOf(f, 0, f.size - 1) else null
    }

    private val SENT_END = rx("[.!?。！？…]")
    private val CLOSERS = rx("[\"'”’)\\]」』]")

    /**
     * The sentence around cell ([i], [col]) or null. A sentence ends at . ! ? 。 (and closing
     * quotes / brackets after it) followed by a space or the end, or at a real line break.
     */
    fun sentenceAt(rows: List<String>, i: Int, col: Int, cols: Int, wrapped: List<Boolean>?): Span? {
        val p = paragraphRows(rows, i) ?: return null
        val f = flowText(rows, p[0], p[1], cols, wrapped)
        val at = charIndexAt(f, i, col)
        if (at < 0) return null
        val n = f.size
        fun ch(j: Int) = if (j in 0 until n) f[j].ch else ""
        fun endAt(j: Int): Int {
            if (ch(j) == "\n") return j - 1
            if (!SENT_END.containsMatchIn(ch(j))) return -1
            var k = j
            while (SENT_END.containsMatchIn(ch(k + 1)) || CLOSERS.containsMatchIn(ch(k + 1))) k++
            return if (k + 1 >= n || isJsSpaceStr(ch(k + 1))) k else -1
        }
        var a = 0
        for (j in at - 1 downTo 0) {
            val e = endAt(j)
            if (e in 0 until at) { a = e + 1; break }
        }
        var b = n - 1
        for (j in maxOf(at, a) until n) {
            val e = endAt(j)
            if (e >= 0 && e >= at) { b = e; break }
            if (e >= 0 && ch(j) == "\n") { b = e; break }
        }
        return rangeOf(f, a, b)
    }

    /** /\s/.test(ch): any JS whitespace character in it. */
    private fun isJsSpaceStr(s: String) = s.any { isJsSpace(it) }

    // ---------- scrollback search ----------

    /**
     * Start indexes of [q] in [text], left to right, not overlapping. Smart case like tmux and
     * less: a query without capitals ignores case, one with capitals matches it exactly.
     */
    fun findAll(text: String, q: String): List<Int> {
        val out = ArrayList<Int>()
        if (q.isEmpty()) return out
        val fold = q == jsLower(q)
        val hay = if (fold) jsLower(text) else text
        val needle = if (fold) jsLower(q) else q
        if (hay.length != text.length) return out
        var i = hay.indexOf(needle)
        while (i >= 0) { out.add(i); i = hay.indexOf(needle, i + needle.length) }
        return out
    }

    /** String.prototype.toLowerCase (locale independent). */
    fun jsLower(s: String): String = s.lowercase(java.util.Locale.ROOT)
}
