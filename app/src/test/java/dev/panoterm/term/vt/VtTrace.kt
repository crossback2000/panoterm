package dev.panoterm.term.vt

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Debugging aid for differential failures (not a test), the native twin of
 * tools/vt-reference/trace.mjs:
 *   VtTraceKt case.json   → the dump after the first n steps, for every n
 *   VtTraceKt --dir DIR   → "name<TAB>final dump" for every DIR/ *.json
 * Run with java -cp <app test + main classes>:<kotlin-stdlib>:<org.json>.
 */
fun main(args: Array<String>) {
    fun run(case: JSONObject, dir: File): String = try {
        VtDump.run(case) { File(dir, it).readBytes() }.last().toString()
    } catch (e: Throwable) {
        JSONObject().put("crash", e.toString()).toString()
    }
    fun withoutChecks(case: JSONObject, n: Int): JSONObject {
        val steps = case.getJSONArray("steps")
        val prefix = JSONArray()
        for (i in 0 until minOf(n, steps.length())) { val s = steps.getJSONObject(i); if (!s.has("check")) prefix.put(s) }
        return JSONObject(case.toString()).put("steps", prefix)
    }
    val out = StringBuilder()
    if (args[0] == "--dir") {
        val dir = File(args[1])
        for (f in dir.listFiles { x -> x.name.endsWith(".json") }!!.sortedBy { it.name }) {
            val case = JSONObject(f.readText())
            out.append(f.name).append('\t').append(run(withoutChecks(case, Int.MAX_VALUE), dir)).append('\n')
        }
    } else {
        val file = File(args[0])
        val case = JSONObject(file.readText())
        for (n in 0..case.getJSONArray("steps").length()) out.append(run(withoutChecks(case, n), file.parentFile)).append('\n')
    }
    print(out)
}
