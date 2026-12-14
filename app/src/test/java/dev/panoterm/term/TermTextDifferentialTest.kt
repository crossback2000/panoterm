package dev.panoterm.term

import dev.panoterm.term.vt.Terminal
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream

/**
 * [TermText] against the former term.js functions, xterm's selection text and the web-links
 * addon, all run on xterm.js with the same buffers (tools/vt-reference/gen-termtext.mjs): the
 * final screen of every VT fixture plus screens full of web addresses.
 */
class TermTextDifferentialTest {
    private val vtDir = File(javaClass.classLoader!!.getResource("vt")!!.toURI())

    @Test
    fun matchesTermJs() {
        val stream = javaClass.classLoader!!.getResourceAsStream("termtext/cases.json.gz")!!
        val items = JSONArray(GZIPInputStream(stream).bufferedReader().readText())
        assertTrue(items.length() > 200)
        val failures = ArrayList<String>()
        var checks = 0
        for (n in 0 until items.length()) {
            val it = items.getJSONObject(n)
            val case = if (it.has("inline")) it.getJSONObject("inline") else JSONObject(File(vtDir, it.getString("file")).readText())
            val term = replay(case)
            val tt = TermText(term)
            val name = it.getString("name")
            fun check(what: String, expected: Any?, actual: Any?) {
                checks++
                val e = norm(expected); val a = norm(actual)
                if (e != a && failures.size < 25) failures.add("$name $what:\n    js:     ${e.toString().take(400)}\n    kotlin: ${a.toString().take(400)}")
            }
            val rows = it.getJSONArray("rows")
            for (k in 0 until rows.length()) {
                val r = rows.getJSONArray(k)
                val y = r.getInt(0)
                check("rowText($y)", r.get(1), tt.rowText(y))
                check("isWrapped($y)", r.get(2), tt.isWrapped(y))
            }
            check("logicalLines", it.get("logical"), tt.logicalLines(0, tt.length))
            val inp = tt.inputLine()
            check("inputLine", it.get("input"), mapOf("text" to inp.text, "start" to inp.start, "y" to inp.y))
            val (line, claude, menu) = tt.inputContext()
            check("inputContext", it.get("context"), mapOf("line" to line, "claude" to claude, "menu" to menu.map { m -> listOf(m.first, m.second) }))
            val queries = listOf("a", "e", "the", "한글", "│", "line", "x", "https", "😀", "가나")
            val search = it.getJSONArray("search")
            queries.forEachIndexed { qi, q ->
                check("search '$q'", search.get(qi), tt.searchMatches(q).take(300).map { m -> mapOf("row" to m.row, "col" to m.col, "w" to m.w) })
            }
            val links = it.getJSONArray("links")
            for (k in 0 until rows.length()) {
                val y = rows.getJSONArray(k).getInt(0)
                check("links($y)", links.get(k), tt.webLinks(y).map { l -> mapOf("uri" to l.uri, "startRow" to l.startRow, "startCol" to l.startCol, "endRow" to l.endRow, "endCol" to l.endCol) })
            }
            val sel = it.getJSONArray("sel")
            for (k in 0 until sel.length()) {
                val s = sel.getJSONObject(k)
                val a = s.getJSONArray("s"); val b = s.getJSONArray("e")
                check("selection $a-$b", s.get("text"), tt.selectionText(a.getInt(0), a.getInt(1), b.getInt(0), b.getInt(1)))
            }
            val words = it.getJSONArray("words")
            for (k in 0 until words.length()) {
                val w = words.getJSONObject(k)
                val y = w.getInt("y"); val x = w.getInt("x")
                check("isWordCell($x,$y)", w.get("v"), tt.line(y)?.let { l -> tt.isWordCell(l, x) } ?: false)
            }
        }
        println("TermText differential: ${items.length()} screens, $checks checks, ${failures.size} differ")
        if (failures.isNotEmpty()) fail(failures.joinToString("\n\n"))
    }

    private fun replay(case: JSONObject): Terminal {
        val term = Terminal(case.getInt("cols"), case.getInt("rows"), case.optInt("scrollback", 1000))
        term.xtermCompat = true // the reference is xterm.js, not tmux's cluster sizes
        val steps = case.getJSONArray("steps")
        for (i in 0 until steps.length()) {
            val s = steps.getJSONObject(i)
            when {
                s.has("b") -> { val b = java.util.Base64.getDecoder().decode(s.getString("b")); term.write(b, 0, b.size) }
                s.has("file") -> {
                    val all = File(vtDir, s.getString("file")).readBytes()
                    term.write(all, s.optInt("start", 0), s.optInt("end", all.size) - s.optInt("start", 0))
                }
                s.has("resize") -> { val r = s.getJSONArray("resize"); term.resize(r.getInt(0), r.getInt(1)) }
                s.has("scroll") -> term.scrollLines(s.getInt("scroll"))
            }
        }
        return term
    }

    private fun norm(v: Any?): Any? = when (v) {
        null, JSONObject.NULL -> null
        is JSONObject -> v.keys().asSequence().sorted().associateWith { k -> norm(v.get(k)) }
        is JSONArray -> (0 until v.length()).map { norm(v.get(it)) }
        is Map<*, *> -> v.keys.map { it.toString() }.sorted().associateWith { k -> norm(v[k]) }
        is List<*> -> v.map { norm(it) }
        is Number -> v.toLong()
        else -> v
    }
}
