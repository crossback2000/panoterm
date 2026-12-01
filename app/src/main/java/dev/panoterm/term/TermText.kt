package dev.panoterm.term

import dev.panoterm.term.vt.BufferLine
import dev.panoterm.term.vt.CellData
import dev.panoterm.term.vt.Content
import dev.panoterm.term.vt.Terminal

/**
 * Reading the terminal's buffer as text: rows, logical lines, the line being typed, Claude
 * Code's slash menu, scrollback search matches, links and selected text. No Android here, so
 * it runs in unit tests; TermTextDifferentialTest compares it with the former term.js functions
 * running on xterm.js with the same buffers.
 */
internal class TermText(private val term: Terminal) {
    private val buf get() = term.buffer

    /** Row [y] of the active buffer, or null outside it (xterm's buffer.getLine). */
    fun line(y: Int): BufferLine? = if (y in 0 until buf.lines.length) buf.lines[y] else null

    /** Row [y] (absolute) as text, trailing blanks dropped (xterm translateToString(true)). */
    fun rowText(y: Int): String = line(y)?.translateToString(true) ?: ""

    fun isWrapped(y: Int): Boolean = line(y)?.isWrapped == true

    val length get() = buf.lines.length

    /** Logical lines (soft-wrapped rows joined) in rows [from, to). */
    fun logicalLines(from: Int, to: Int): List<String> {
        val out = ArrayList<String>()
        for (y in maxOf(0, from) until minOf(to, length)) {
            val l = line(y) ?: continue
            val s = l.translateToString(true)
            if (l.isWrapped && out.isNotEmpty()) out[out.size - 1] = out[out.size - 1] + s else out.add(s)
        }
        return out
    }

    data class InputLine(val text: String, val start: Int, val y: Int)

    /** Text of the current input line up to the cursor (soft-wrapped rows joined). */
    fun inputLine(): InputLine {
        val y = buf.ybase + buf.y
        var start = y
        while (start > 0 && line(start)?.isWrapped == true) start--
        val s = StringBuilder()
        for (i in start until y) line(i)?.let { s.append(it.translateToString(false)) }
        line(y)?.let { s.append(it.translateToString(false, 0, buf.x)) }
        return InputLine(s.toString(), start, y)
    }

    private fun isRule(s: String) = RULE.containsMatchIn(s)

    /** The input line, whether it is Claude Code's input box, and the "/" menu Claude shows. */
    fun inputContext(): Triple<String, Boolean, List<Pair<String, String>>> {
        val inp = inputLine()
        val claude = inp.start > 0 && isRule(rowText(inp.start - 1))
        val menu = ArrayList<Pair<String, String>>()
        if (claude && SLASH_TYPED.containsMatchIn(inp.text)) {
            val above = ArrayList<Pair<String, String>>()
            var y = inp.start - 2
            while (y >= maxOf(0, inp.start - 30)) {
                val m = MENU_ROW.find(rowText(y)) ?: break
                above.add(0, m.groupValues[1] to PanoText.jsTrim(m.groups[2]?.value ?: ""))
                y--
            }
            menu.addAll(above)
            var k = inp.y + 1
            while (k < length && k <= inp.y + 4 && !isRule(rowText(k))) k++
            if (k < length && isRule(rowText(k))) {
                for (r in k + 1 until minOf(length, k + 30)) {
                    val m = MENU_ROW.find(rowText(r)) ?: break
                    menu.add(m.groupValues[1] to PanoText.jsTrim(m.groups[2]?.value ?: ""))
                }
            }
        }
        return Triple(inp.text, claude, menu)
    }

    /** A scrollback search match: [row] absolute, [col] first cell, [w] cells on the first row. */
    data class Match(val row: Int, val col: Int, val w: Int)

    /**
     * Every match of [q] in the buffer, oldest first (at most 5000). Matched per logical line
     * and mapped back to cells, so wide characters land on the right column.
     */
    fun searchMatches(q: String): List<Match> {
        val out = ArrayList<Match>()
        val rows = ArrayList<Int>()
        val text = StringBuilder()
        val cell = CellData()
        fun flush() {
            if (rows.isEmpty()) return
            val idx = PanoText.findAll(text.toString(), q)
            if (idx.isNotEmpty()) {
                // String index → cell, one entry per UTF-16 unit; the right half of a wide char is skipped.
                val mapRow = ArrayList<Int>()
                val mapCol = ArrayList<Int>()
                val mapW = ArrayList<Int>()
                for (y in rows) {
                    val l = line(y)!!
                    for (x in 0 until term.cols) {
                        l.loadCell(x, cell)
                        val w = cell.getWidth()
                        if (w == 0) continue
                        val ch = cell.getChars().ifEmpty { " " }
                        repeat(ch.length) { mapRow.add(y); mapCol.add(x); mapW.add(w) }
                    }
                }
                for (i in idx) {
                    val bi = i + q.length - 1
                    if (i >= mapRow.size || bi >= mapRow.size || bi < 0) continue
                    out.add(Match(mapRow[i], mapCol[i], if (mapRow[bi] == mapRow[i]) mapCol[bi] + mapW[bi] - mapCol[i] else term.cols - mapCol[i]))
                    if (out.size >= 5000) break
                }
            }
            rows.clear()
            text.setLength(0)
        }
        var y = 0
        while (y < length && out.size < 5000) {
            val l = line(y)
            if (l != null) {
                if (!l.isWrapped) flush()
                rows.add(y)
                text.append(l.translateToString(false))
            }
            y++
        }
        flush()
        return out.take(5000)
    }

    // ---------- links ----------

    /** A link on screen: rows / cols inclusive, absolute rows. */
    data class Link(val uri: String, val startRow: Int, val startCol: Int, val endRow: Int, val endCol: Int, val osc8: Boolean)

    /** The OSC 8 hyperlink at a cell, if the program marked one there. */
    fun osc8At(row: Int, col: Int): String? {
        val l = line(row) ?: return null
        if (col !in 0 until l.length) return null
        val ext = l.getExtended(col) ?: return null
        if (l.getBg(col) and dev.panoterm.term.vt.Bg.HAS_EXTENDED == 0 || ext.urlId == 0) return null
        return term.linkUri(ext.urlId)
    }

    /** Web links (http/https) found on row [y]'s window of wrapped rows, as xterm's web-links addon finds them. */
    fun webLinks(y: Int): List<Link> {
        val (lines, startLineIndex) = windowedLineStrings(y)
        val line = lines.joinToString("")
        val result = ArrayList<Link>()
        for (m in URL_REGEX.findAll(line)) {
            val text = m.value
            if (!isUrl(text)) continue
            val (startY, startX) = mapStrIdx(startLineIndex, 0, m.range.first)
            val (endY, endX) = mapStrIdx(startY, startX, text.length)
            if (startY == -1 || startX == -1 || endY == -1 || endX == -1) continue
            // xterm ranges: start x+1 .. end x (1-based, inclusive) → 0-based inclusive cells
            result.add(Link(text, startY, startX, endY, endX - 1, false))
        }
        return result
    }

    private fun windowedLineStrings(lineIndex: Int): Pair<List<String>, Int> {
        var topIdx = lineIndex
        var bottomIdx = lineIndex
        val lines = ArrayList<String>()
        val first = line(lineIndex) ?: return lines to topIdx
        val currentContent = first.translateToString(true)
        if (first.isWrapped && (currentContent.isEmpty() || currentContent[0] != ' ')) {
            var length = 0
            while (true) {
                val l = line(--topIdx) ?: break
                if (length >= 2048) break
                val content = l.translateToString(true)
                length += content.length
                lines.add(content)
                if (!l.isWrapped || content.indexOf(' ') != -1) break
            }
            lines.reverse()
        }
        lines.add(currentContent)
        var length = 0
        while (true) {
            val l = line(++bottomIdx) ?: break
            if (!l.isWrapped || length >= 2048) break
            val content = l.translateToString(true)
            length += content.length
            lines.add(content)
            if (content.indexOf(' ') != -1) break
        }
        return lines to topIdx
    }

    private fun mapStrIdx(lineIndex0: Int, rowIndex: Int, stringIndex0: Int): Pair<Int, Int> {
        var lineIndex = lineIndex0
        var stringIndex = stringIndex0
        var start = rowIndex
        val cell = CellData()
        while (stringIndex != 0) {
            val l = line(lineIndex) ?: return -1 to -1
            for (i in start until l.length) {
                l.loadCell(i, cell)
                val chars = cell.getChars()
                val width = cell.getWidth()
                if (width != 0) {
                    stringIndex -= chars.length.let { if (it == 0) 1 else it }
                    if (i == l.length - 1 && chars == "") {
                        val next = line(lineIndex + 1)
                        if (next != null && next.isWrapped) {
                            next.loadCell(0, cell)
                            if (cell.getWidth() == 2) stringIndex += 1
                        }
                    }
                }
                if (stringIndex < 0) return lineIndex to i
            }
            lineIndex++
            start = 0
        }
        return lineIndex to start
    }

    /** The link under cell ([row], [col]): an OSC 8 hyperlink first, else a web address. */
    fun linkAt(row: Int, col: Int): Link? {
        osc8At(row, col)?.let { return Link(it, row, col, row, col, true) }
        for (l in webLinks(row)) {
            val after = row > l.startRow || (row == l.startRow && col >= l.startCol)
            val before = row < l.endRow || (row == l.endRow && col <= l.endCol)
            if (after && before) return l
        }
        return null
    }

    // ---------- selection text ----------

    /**
     * Text of the cells from ([startCol], [startRow]) to ([endCol] exclusive, [endRow]), as
     * xterm's selection reads it: trailing blanks of each row dropped, soft-wrapped rows joined,
     * no-break spaces made plain.
     */
    fun selectionText(startCol: Int, startRow: Int, endCol: Int, endRow: Int): String {
        val result = ArrayList<String>()
        fun tr(y: Int, s: Int, e: Int?): String = line(y)?.let { it.translateToString(true, s, e ?: it.length) } ?: ""
        result.add(tr(startRow, startCol, if (startRow == endRow) endCol else null))
        for (i in startRow + 1..endRow - 1) {
            val t = tr(i, 0, null)
            if (line(i)?.isWrapped == true) result[result.size - 1] = result.last() + t else result.add(t)
        }
        if (startRow != endRow) {
            val t = tr(endRow, 0, endCol)
            if (line(endRow)?.isWrapped == true) result[result.size - 1] = result.last() + t else result.add(t)
        }
        return result.joinToString("\n") { it.replace(' ', ' ') }
    }

    /** Cell content check used by word selection: true for a non-blank character or a wide char's right half. */
    fun isWordCell(line: BufferLine, x: Int): Boolean {
        if (x !in 0 until line.length) return false
        val content = line.getContent(x)
        val chars = line.getString(x)
        if (chars.isEmpty()) return (content shr Content.WIDTH_SHIFT) == 0
        return !chars.any { PanoText.isJsSpace(it) }
    }

    companion object {
        /** term.js: a Claude Code input box border (only ─/━, unlike PanoText.isRule). */
        private val RULE = Regex("^[\\t\\n\\u000B\\f\\r \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]*[─━]{10,}[\\t\\n\\u000B\\f\\r \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]*\\z")
        private const val SP = "[\\t\\n\\u000B\\f\\r \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]"
        /** Claude Code's slash menu row: "  ❯ /copy      Copy the last…" or "    /config   Open settings". */
        private val MENU_ROW = Regex("^$SP*(?:[❯>›]$SP*)?(/[\\w:.\\-]+)(?:$SP{2,}([^\\n\\r\\u2028\\u2029]*))?\\z")
        private val SLASH_TYPED = Regex("^$SP*[│┃|]?$SP*[>❯]$SP?/[^\\t\\n\\u000B\\f\\r \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]*\\z")

        /** @xterm/addon-web-links 0.12 strictUrlRegex. */
        val URL_REGEX = Regex("(https?|HTTPS?):[/]{2}[^$SP_CHARS\"'!*(){}|\\\\^<>`]*[^$SP_CHARS\"':,.!?{}|\\\\^~\\[\\]`()<>]")
        private const val SP_CHARS = "\\t\\n\\u000B\\f\\r \\u00A0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF"

        /**
         * The web-links addon's isUrl: `new URL(text)` must succeed and the text must start with
         * the parsed origin (scheme://[user[:pass]@]host[:port]). A small WHATWG-like check: the
         * host must be ASCII (a parser would turn anything else into punycode, which the text
         * then doesn't start with) and free of forbidden characters; a default port is dropped.
         */
        fun isUrl(s: String): Boolean {
            val sep = s.indexOf("://")
            if (sep <= 0) return false
            val scheme = s.substring(0, sep).lowercase()
            if (scheme != "http" && scheme != "https") return false
            val rest = s.substring(sep + 3)
            val authority = rest.substring(0, rest.indexOfAny(charArrayOf('/', '?', '#', '\\')).let { if (it < 0) rest.length else it })
            val at = authority.lastIndexOf('@')
            val userInfo = if (at >= 0) authority.substring(0, at) else null
            var hostPort = if (at >= 0) authority.substring(at + 1) else authority
            if (hostPort.isEmpty()) return false
            var port: String? = null
            if (hostPort.startsWith("[")) {
                val close = hostPort.indexOf(']')
                if (close < 0) return false
                if (close + 1 < hostPort.length) {
                    if (hostPort[close + 1] != ':') return false
                    port = hostPort.substring(close + 2)
                }
                hostPort = hostPort.substring(0, close + 1)
            } else {
                val colon = hostPort.lastIndexOf(':')
                if (colon >= 0) { port = hostPort.substring(colon + 1); hostPort = hostPort.substring(0, colon) }
                if (hostPort.isEmpty() || hostPort.any { it.code > 0x7e || it.code <= 0x20 || it in FORBIDDEN_HOST }) return false
            }
            if (port != null && port.isNotEmpty() && (!port.all { it in '0'..'9' } || port.length > 5 || port.toInt() > 65535)) return false
            // An IPv4-looking host is rewritten by a URL parser unless already canonical (1.2.3.4).
            val last = hostPort.trimEnd('.').substringAfterLast('.')
            if (!hostPort.startsWith("[") && last.isNotEmpty() && (last.all { it in '0'..'9' } || last.startsWith("0x", ignoreCase = true))) {
                val parts = hostPort.split('.')
                if (parts.size != 4 || parts.any { p -> p.isEmpty() || !p.all { it in '0'..'9' } || (p.length > 1 && p[0] == '0') || p.length > 3 || p.toInt() > 255 }) return false
            }
            val defaultPort = if (scheme == "http") "80" else "443"
            val shownPort = if (port.isNullOrEmpty() || port.trimStart('0').ifEmpty { "0" } == defaultPort) "" else ":" + port.trimStart('0').ifEmpty { "0" }
            // new URL() keeps "user@" / "user:pass@" only when there is a user name.
            val user = userInfo?.substringBefore(':') ?: ""
            val pass = userInfo?.substringAfter(':', "") ?: ""
            val cred = if (user.isEmpty()) "" else if (pass.isNotEmpty()) "$user:$pass@" else "$user@"
            val base = scheme + "://" + cred + hostPort.lowercase() + shownPort
            return s.lowercase().startsWith(base.lowercase())
        }

        private const val FORBIDDEN_HOST = "#%/:<>?@[\\]^|"
    }
}
