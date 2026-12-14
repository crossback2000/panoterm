package dev.panoterm.term.vt

import org.json.JSONArray
import org.json.JSONObject

/**
 * Dumps the emulator state in exactly the format tools/vt-reference/reference.mjs writes for
 * xterm.js, and runs a fixture case, so the two can be compared field by field.
 */
internal object VtDump {
    class Run(val term: Terminal) : Terminal.Listener {
        val replies = StringBuilder()
        var title = ""
        override fun onData(data: String) { replies.append(data) }
        override fun onBinary(data: String) { replies.append(data) }
        override fun onTitle(title: String) { this.title = title }
        init { term.listener = this }
    }

    /** Runs [case] (a fixture JSON) and returns the dumps at each check plus the final one. */
    fun run(case: JSONObject, readFile: (String) -> ByteArray): List<JSONObject> {
        val term = Terminal(case.getInt("cols"), case.getInt("rows"), case.optInt("scrollback", 1000))
        term.xtermCompat = true // the reference is xterm.js, not tmux's cluster sizes
        // xterm.js colors: theme values and color query replies are compared with xterm.js.
        term.theme.use(Theme.XTERM)
        val run = Run(term)
        val out = ArrayList<JSONObject>()
        val steps = case.getJSONArray("steps")
        for (i in 0 until steps.length()) {
            val s = steps.getJSONObject(i)
            when {
                s.has("b") -> { val b = java.util.Base64.getDecoder().decode(s.getString("b")); term.write(b, 0, b.size) }
                s.has("w") -> term.write(s.getString("w"))
                s.has("file") -> {
                    val all = readFile(s.getString("file"))
                    val end = s.optInt("end", all.size)
                    val chunk = s.optInt("chunk", 4096)
                    var k = s.optInt("start", 0)
                    while (k < end) { val n = minOf(chunk, end - k); term.write(all, k, n); k += n }
                }
                s.has("resize") -> { val r = s.getJSONArray("resize"); term.resize(r.getInt(0), r.getInt(1)) }
                s.has("scroll") -> term.scrollLines(s.getInt("scroll"))
                s.has("check") -> out.add(dump(run))
            }
        }
        out.add(dump(run))
        return out
    }

    fun dump(run: Run): JSONObject {
        val t = run.term
        val o = JSONObject()
        o.put("cols", t.cols)
        o.put("rows", t.rows)
        o.put("alt", t.isAltBuffer)
        o.put("modes", listOf(
            "insert=${t.insertMode}",
            "convertEol=${t.convertEol}",
            "appCursor=${t.applicationCursorKeys}",
            "appKeypad=${t.applicationKeypad}",
            "bracketedPaste=${t.bracketedPasteMode}",
            "cursorStyle=${t.cursorStyle ?: "null"}",
            "cursorBlink=${t.cursorBlink?.toString() ?: "null"}",
            "cursorBlinkOption=${t.cursorBlinkOption}",
            "origin=${t.origin}",
            "reverseWrap=${t.reverseWraparound}",
            "sendFocus=${t.sendFocus}",
            "sync=${t.synchronizedOutput}",
            "wrap=${t.wraparound}",
            "cursorHidden=${t.isCursorHidden}",
            "mouse=${t.mouseProtocol}",
            "mouseEnc=${t.mouseEncoding}",
            "userScrolling=${t.isUserScrolling}",
        ).joinToString(" "))
        o.put("title", run.title)
        o.put("theme", (listOf(t.theme.foreground, t.theme.background, t.theme.cursor) + t.theme.ansi.toList()).joinToString(","))
        o.put("replies", run.replies.toString())
        o.put("normal", dumpBuffer(t.normal))
        o.put("altBuffer", dumpBuffer(t.alt))
        return o
    }

    private fun dumpBuffer(b: Buffer): JSONObject {
        val o = JSONObject()
        o.put("x", b.x); o.put("y", b.y); o.put("ybase", b.ybase); o.put("ydisp", b.ydisp)
        o.put("scrollTop", b.scrollTop); o.put("scrollBottom", b.scrollBottom)
        o.put("savedX", b.savedX); o.put("savedY", b.savedY); o.put("maxLength", b.lines.maxLength)
        o.put("tabs", b.tabs.sorted().joinToString(","))
        val lines = JSONArray()
        for (i in 0 until b.lines.length) lines.put(dumpLine(b.lines[i]!!))
        o.put("lines", lines)
        return o
    }

    fun dumpLine(line: BufferLine): JSONObject {
        val runs = ArrayList<Pair<String, Int>>()
        for (i in 0 until line.length) {
            val t = cellToken(line, i)
            if (runs.isNotEmpty() && runs.last().first == t) runs[runs.size - 1] = t to runs.last().second + 1
            else runs.add(t to 1)
        }
        val o = JSONObject()
        o.put("w", if (line.isWrapped) 1 else 0)
        o.put("n", line.length)
        o.put("cells", runs.joinToString(" ") { (t, n) -> (if (n > 1) "$n*" else "") + t })
        return o
    }

    private fun cellToken(line: BufferLine, i: Int): String {
        val content = line.getContent(i)
        val fg = line.getFg(i)
        val bg = line.getBg(i)
        val sb = StringBuilder().append(content).append('|').append(fg).append('|').append(bg)
        if (content and Content.IS_COMBINED_MASK != 0) sb.append("|c").append(jsonString(line.getString(i)))
        if (bg and Bg.HAS_EXTENDED != 0) {
            val e = line.getExtended(i)
            sb.append("|e").append(if (e != null) "${e.ext},${e.urlId}" else "none")
        }
        return sb.toString()
    }

    /** JSON.stringify for a string (escapes as V8 does, including lone surrogates). */
    fun jsonString(s: String): String {
        val sb = StringBuilder("\"")
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            when {
                ch == '"' -> sb.append("\\\"")
                ch == '\\' -> sb.append("\\\\")
                ch == '\b' -> sb.append("\\b")
                ch == '\u000c' -> sb.append("\\f")
                ch == '\n' -> sb.append("\\n")
                ch == '\r' -> sb.append("\\r")
                ch == '\t' -> sb.append("\\t")
                ch.code < 0x20 -> sb.append("\\u").append("%04x".format(ch.code))
                Character.isHighSurrogate(ch) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> { sb.append(ch).append(s[i + 1]); i++ }
                Character.isSurrogate(ch) -> sb.append("\\u").append("%04x".format(ch.code))
                else -> sb.append(ch)
            }
            i++
        }
        return sb.append('"').toString()
    }

    /** Human-readable text of a dumped line (for failure messages). */
    fun lineText(cells: String): String {
        val sb = StringBuilder()
        for (run in cells.split(' ')) {
            if (run.isEmpty()) continue
            val star = run.indexOf('*')
            val n = if (star > 0 && run.substring(0, star).all { it.isDigit() }) run.substring(0, star).toInt() else 1
            val tok = if (n > 1 || (star > 0 && run.substring(0, star).all { it.isDigit() })) run.substring(star + 1) else run
            val content = tok.substringBefore('|').toIntOrNull() ?: 0
            val cp = content and Content.CODEPOINT_MASK
            val w = content shr Content.WIDTH_SHIFT
            val ch = when {
                content and Content.IS_COMBINED_MASK != 0 -> "⟨" + tok.substringAfter("|c").substringBefore("|e") + "⟩"
                cp != 0 -> String(Character.toChars(cp))
                w == 0 -> ""
                else -> "·"
            }
            repeat(n) { sb.append(ch) }
        }
        return sb.toString()
    }
}
