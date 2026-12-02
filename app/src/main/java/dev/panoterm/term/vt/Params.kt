package dev.panoterm.term.vt

/**
 * CSI / DCS parameters with sub parameters (`38:2::255:0:0`). A port of xterm.js 6.0.0
 * `Params` (common/parser/Params.ts), MIT. -1 marks an omitted sub parameter.
 */
internal class Params(val maxLength: Int = 32, val maxSubParamsLength: Int = 32) {
    val params = IntArray(maxLength)
    var length = 0
    private val subParams = IntArray(maxSubParamsLength)
    private var subParamsLength = 0
    private val subParamsIdx = IntArray(maxLength)
    private var rejectDigits = false
    private var rejectSubDigits = false
    private var digitIsSub = false

    fun clone(): Params {
        val p = Params(maxLength, maxSubParamsLength)
        params.copyInto(p.params)
        p.length = length
        subParams.copyInto(p.subParams)
        p.subParamsLength = subParamsLength
        subParamsIdx.copyInto(p.subParamsIdx)
        p.rejectDigits = rejectDigits
        p.rejectSubDigits = rejectSubDigits
        p.digitIsSub = digitIsSub
        return p
    }

    fun reset() {
        length = 0
        subParamsLength = 0
        rejectDigits = false
        rejectSubDigits = false
        digitIsSub = false
    }

    fun addParam(value: Int) {
        digitIsSub = false
        if (length >= maxLength) {
            rejectDigits = true
            return
        }
        subParamsIdx[length] = (subParamsLength shl 8) or subParamsLength
        params[length++] = value
    }

    fun addSubParam(value: Int) {
        digitIsSub = true
        if (length == 0) return
        if (rejectDigits || subParamsLength >= maxSubParamsLength) {
            rejectSubDigits = true
            return
        }
        subParams[subParamsLength++] = value
        subParamsIdx[length - 1]++
    }

    fun hasSubParams(idx: Int): Boolean = (subParamsIdx[idx] and 0xFF) - (subParamsIdx[idx] shr 8) > 0

    fun getSubParams(idx: Int): IntArray? {
        val start = subParamsIdx[idx] shr 8
        val end = subParamsIdx[idx] and 0xFF
        return if (end - start > 0) subParams.copyOfRange(start, end) else null
    }

    fun addDigit(value: Int) {
        val len = if (digitIsSub) subParamsLength else length
        if (rejectDigits || len == 0 || (digitIsSub && rejectSubDigits)) return
        val store = if (digitIsSub) subParams else params
        val cur = store[len - 1]
        store[len - 1] = if (cur != -1) minOf(cur.toLong() * 10 + value, MAX_VALUE.toLong()).toInt() else value
    }

    /** For tests and diagnostics: `[1, [2, 3], 4]` style like xterm's toArray(). */
    fun toList(): List<Any> {
        val res = ArrayList<Any>()
        for (i in 0 until length) {
            res.add(params[i])
            val start = subParamsIdx[i] shr 8
            val end = subParamsIdx[i] and 0xFF
            if (end - start > 0) res.add(subParams.copyOfRange(start, end).toList())
        }
        return res
    }

    companion object {
        const val MAX_VALUE = 0x7FFFFFFF
    }
}
