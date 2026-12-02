package dev.panoterm.term.vt

/**
 * Streaming UTF-8 → code point decoder. A port of xterm.js 6.0.0 `Utf8ToUtf32`
 * (common/input/TextDecoder.ts), MIT, so malformed input is dropped exactly the way the
 * previous xterm.js renderer dropped it: a sequence split across two writes is kept and
 * finished by the next one, invalid bytes and overlong / surrogate / BOM code points vanish.
 */
internal class Utf8Decoder {
    private val interim = IntArray(3)

    fun clear() = interim.fill(0)

    /** Decodes [input] (bytes [from] until [to]) into [target]; returns the number of code points. */
    fun decode(input: ByteArray, from: Int, to: Int, target: IntArray): Int {
        val length = to
        if (from >= to) return 0
        var size = 0
        var startPos = from
        if (interim[0] != 0) {
            var discardInterim = false
            var cp = interim[0]
            cp = cp and (if (cp and 0xE0 == 0xC0) 0x1F else if (cp and 0xF0 == 0xE0) 0x0F else 0x07)
            // As in xterm.js: stops at the first stored byte whose low 6 bits are 0 (a quirk kept on purpose).
            var pos = 0
            while (true) {
                pos++
                val t = (if (pos < 3) interim[pos] else 0) and 0x3F
                if (t == 0) break
                cp = (cp shl 6) or t
            }
            val type = if (interim[0] and 0xE0 == 0xC0) 2 else if (interim[0] and 0xF0 == 0xE0) 3 else 4
            val missing = type - pos
            while (startPos - from < missing) {
                if (startPos >= length) return 0
                val tmp = input[startPos++].toInt() and 0xFF
                if (tmp and 0xC0 != 0x80) {
                    startPos--
                    discardInterim = true
                    break
                } else {
                    if (pos < 3) interim[pos] = tmp
                    pos++
                    cp = (cp shl 6) or (tmp and 0x3F)
                }
            }
            if (!discardInterim) {
                if (type == 2) {
                    if (cp < 0x80) startPos-- else target[size++] = cp
                } else if (type == 3) {
                    if (!(cp < 0x0800 || (cp in 0xD800..0xDFFF) || cp == 0xFEFF)) target[size++] = cp
                } else {
                    if (!(cp < 0x010000 || cp > 0x10FFFF)) target[size++] = cp
                }
            }
            interim.fill(0)
        }
        var i = startPos
        while (i < length) {
            val byte1 = input[i++].toInt() and 0xFF
            if (byte1 < 0x80) {
                target[size++] = byte1
            } else if (byte1 and 0xE0 == 0xC0) {
                if (i >= length) { interim[0] = byte1; return size }
                val byte2 = input[i++].toInt() and 0xFF
                if (byte2 and 0xC0 != 0x80) { i--; continue }
                val codepoint = (byte1 and 0x1F) shl 6 or (byte2 and 0x3F)
                if (codepoint < 0x80) { i--; continue }
                target[size++] = codepoint
            } else if (byte1 and 0xF0 == 0xE0) {
                if (i >= length) { interim[0] = byte1; return size }
                val byte2 = input[i++].toInt() and 0xFF
                if (byte2 and 0xC0 != 0x80) { i--; continue }
                if (i >= length) { interim[0] = byte1; interim[1] = byte2; return size }
                val byte3 = input[i++].toInt() and 0xFF
                if (byte3 and 0xC0 != 0x80) { i--; continue }
                val codepoint = (byte1 and 0x0F) shl 12 or ((byte2 and 0x3F) shl 6) or (byte3 and 0x3F)
                if (codepoint < 0x0800 || (codepoint in 0xD800..0xDFFF) || codepoint == 0xFEFF) continue
                target[size++] = codepoint
            } else if (byte1 and 0xF8 == 0xF0) {
                if (i >= length) { interim[0] = byte1; return size }
                val byte2 = input[i++].toInt() and 0xFF
                if (byte2 and 0xC0 != 0x80) { i--; continue }
                if (i >= length) { interim[0] = byte1; interim[1] = byte2; return size }
                val byte3 = input[i++].toInt() and 0xFF
                if (byte3 and 0xC0 != 0x80) { i--; continue }
                if (i >= length) { interim[0] = byte1; interim[1] = byte2; interim[2] = byte3; return size }
                val byte4 = input[i++].toInt() and 0xFF
                if (byte4 and 0xC0 != 0x80) { i--; continue }
                val codepoint = (byte1 and 0x07) shl 18 or ((byte2 and 0x3F) shl 12) or ((byte3 and 0x3F) shl 6) or (byte4 and 0x3F)
                if (codepoint < 0x010000 || codepoint > 0x10FFFF) continue
                target[size++] = codepoint
            }
            // else: a lone continuation byte or 0xF8..0xFF: dropped
        }
        return size
    }
}
