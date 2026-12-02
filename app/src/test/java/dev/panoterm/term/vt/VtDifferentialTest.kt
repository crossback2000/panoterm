package dev.panoterm.term.vt

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * The native emulator against xterm.js 6.0.0 (the renderer PanoTerm used before): every
 * fixture under resources/vt/cases was run through xterm.js by tools/vt-reference/run-cases.mjs,
 * and the emulator must end up in the same state — every cell (character, width, colors,
 * attributes, links), wrap flags, cursor, scroll position, saved cursor, tab stops, modes, title,
 * theme and every reply sent back to the program.
 *
 * Random cases: `node tools/vt-reference/run-cases.mjs --fuzz 2000 7` then run this test with
 * `-Dvt.fuzzDir=/tmp/panoterm-vt-fuzz` (gradle: VT_FUZZ_DIR env var).
 */
class VtDifferentialTest {
    private val resDir: File = File(javaClass.classLoader!!.getResource("vt")!!.toURI())

    @Test
    fun fixtures() {
        val files = File(resDir, "cases").walkTopDown().filter { it.isFile && it.name.endsWith(".json") }.sortedBy { it.path }.toList()
        assertTrue("no VT fixtures found", files.size > 50)
        check(files) { File(resDir, it).readBytes() }
    }

    @Test
    fun fuzz() {
        val dir = (System.getProperty("vt.fuzzDir") ?: System.getenv("VT_FUZZ_DIR"))?.let(::File) ?: return
        val files = dir.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name } ?: return
        check(files) { File(dir, it).readBytes() }
    }

    private fun check(files: List<File>, readFile: (String) -> ByteArray) {
        val failures = ArrayList<String>()
        var skipped = 0
        for (f in files) {
            val case = JSONObject(f.readText())
            val expected = case.getJSONArray("checks")
            val actual = try {
                VtDump.run(case, readFile)
            } catch (e: Throwable) {
                failures.add("${f.parentFile.name}/${f.name}: crashed: ${e.stackTraceToString().lines().take(8).joinToString("\n    ")}")
                continue
            }
            for (i in 0 until expected.length()) {
                // xterm.js left a broken buffer (see reference.mjs): nothing to compare from here on.
                if (expected.getJSONObject(i).optBoolean("invalid")) { skipped++; break }
                val diff = compare(expected.getJSONObject(i), actual[i])
                if (diff != null) {
                    failures.add("${f.parentFile.name}/${f.name} [check $i]: $diff")
                    break
                }
            }
        }
        println("VT differential: ${files.size} cases, ${failures.size} differ, $skipped cut short where xterm.js broke its own buffer")
        if (failures.isNotEmpty()) {
            fail("${failures.size} of ${files.size} cases differ from xterm.js:\n" + failures.take(15).joinToString("\n\n"))
        }
    }

    private fun compare(exp: JSONObject, act: JSONObject): String? {
        for (k in listOf("cols", "rows", "alt", "modes", "title", "theme", "replies")) {
            val e = exp.get(k).toString()
            val a = act.get(k).toString()
            if (e != a) return "$k:\n    xterm:  ${show(e)}\n    native: ${show(a)}"
        }
        for (b in listOf("normal", "altBuffer")) {
            val eb = exp.getJSONObject(b)
            val ab = act.getJSONObject(b)
            for (k in listOf("x", "y", "ybase", "ydisp", "scrollTop", "scrollBottom", "savedX", "savedY", "maxLength", "tabs")) {
                val e = eb.get(k).toString()
                val a = ab.get(k).toString()
                if (e != a) return "$b.$k: xterm $e, native $a"
            }
            val el = eb.getJSONArray("lines")
            val al = ab.getJSONArray("lines")
            if (el.length() != al.length()) return "$b: ${el.length()} lines in xterm, ${al.length()} native\n" + firstLineDiff(el, al)
            val d = firstLineDiff(el, al)
            if (d.isNotEmpty()) return "$b: $d"
        }
        return null
    }

    private fun firstLineDiff(el: JSONArray, al: JSONArray): String {
        for (i in 0 until minOf(el.length(), al.length())) {
            val e = el.getJSONObject(i)
            val a = al.getJSONObject(i)
            if (e.toString() != a.toString()) {
                return "line $i differs (wrapped ${e.getInt("w")}/${a.getInt("w")}, length ${e.getInt("n")}/${a.getInt("n")}):\n" +
                    "    xterm:  ${VtDump.lineText(e.getString("cells"))}\n" +
                    "    native: ${VtDump.lineText(a.getString("cells"))}\n" +
                    "    xterm cells:  ${e.getString("cells").take(400)}\n" +
                    "    native cells: ${a.getString("cells").take(400)}"
            }
        }
        return ""
    }

    private fun show(s: String) = s.map { if (it.code < 0x20) "^" + (it.code + 64).toChar() else it.toString() }.joinToString("").take(500)
}
