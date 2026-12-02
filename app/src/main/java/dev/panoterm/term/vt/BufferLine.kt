package dev.panoterm.term.vt

/**
 * One terminal row: 3 ints per cell (content, fg, bg) plus side tables for combined text and
 * extended attributes. A port of xterm.js 6.0.0 `BufferLine` (common/buffer/BufferLine.ts),
 * MIT, including its edge cases around wide characters, so the cells match xterm.js exactly.
 */
internal class BufferLine(cols: Int, fillCellData: CellData? = null, var isWrapped: Boolean = false) {
    private var data = IntArray(cols * CELL_SIZE)
    private var combined = HashMap<Int, String>()
    private var extendedAttrs = HashMap<Int, ExtendedAttrs>()
    var length = cols
        private set

    init {
        val cell = fillCellData ?: CellData.nullCell()
        for (i in 0 until cols) setCell(i, cell)
    }

    // Reads outside the row give 0 and writes are dropped, like xterm's typed array (undefined → 0).
    private fun rd(index: Int, field: Int): Int = if (index in 0 until length) data[index * CELL_SIZE + field] else 0
    private fun wr(index: Int, field: Int, v: Int) { if (index in 0 until length) data[index * CELL_SIZE + field] = v }

    fun getWidth(index: Int) = rd(index, CONTENT) shr Content.WIDTH_SHIFT
    fun hasWidth(index: Int) = rd(index, CONTENT) and Content.WIDTH_MASK
    fun getFg(index: Int) = rd(index, FG)
    fun getBg(index: Int) = rd(index, BG)
    fun hasContent(index: Int) = rd(index, CONTENT) and Content.HAS_CONTENT_MASK
    fun getContent(index: Int) = rd(index, CONTENT)
    fun getCodePoint(index: Int): Int {
        val content = rd(index, CONTENT)
        if (content and Content.IS_COMBINED_MASK != 0) { val s = combined[index] ?: return 0; return s[s.length - 1].code }
        return content and Content.CODEPOINT_MASK
    }
    fun isCombined(index: Int) = rd(index, CONTENT) and Content.IS_COMBINED_MASK
    fun getString(index: Int): String {
        val content = rd(index, CONTENT)
        if (content and Content.IS_COMBINED_MASK != 0) return combined[index] ?: ""
        if (content and Content.CODEPOINT_MASK != 0) return cpString(content and Content.CODEPOINT_MASK)
        return ""
    }
    fun isProtected(index: Int) = rd(index, BG) and Bg.PROTECTED
    fun getExtended(index: Int): ExtendedAttrs? = extendedAttrs[index]

    fun loadCell(index: Int, cell: CellData): CellData {
        cell.content = rd(index, CONTENT)
        cell.fg = rd(index, FG)
        cell.bg = rd(index, BG)
        if (cell.content and Content.IS_COMBINED_MASK != 0) cell.combinedData = combined[index] ?: ""
        if (cell.bg and Bg.HAS_EXTENDED != 0) cell.extended = extendedAttrs[index] ?: ExtendedAttrs()
        return cell
    }

    fun setCell(index: Int, cell: CellData) {
        if (cell.content and Content.IS_COMBINED_MASK != 0) combined[index] = cell.combinedData
        if (cell.bg and Bg.HAS_EXTENDED != 0) extendedAttrs[index] = cell.extended
        wr(index, CONTENT, cell.content)
        wr(index, FG, cell.fg)
        wr(index, BG, cell.bg)
    }

    fun setCellFromCodepoint(index: Int, codePoint: Int, width: Int, attrs: AttributeData) {
        if (attrs.bg and Bg.HAS_EXTENDED != 0) extendedAttrs[index] = attrs.extended
        wr(index, CONTENT, codePoint or (width shl Content.WIDTH_SHIFT))
        wr(index, FG, attrs.fg)
        wr(index, BG, attrs.bg)
    }

    fun addCodepointToCell(index: Int, codePoint: Int, width: Int) {
        var content = rd(index, CONTENT)
        if (content and Content.IS_COMBINED_MASK != 0) {
            combined[index] = (combined[index] ?: "") + cpString(codePoint)
        } else {
            if (content and Content.CODEPOINT_MASK != 0) {
                combined[index] = cpString(content and Content.CODEPOINT_MASK) + cpString(codePoint)
                content = content and Content.CODEPOINT_MASK.inv()
                content = content or Content.IS_COMBINED_MASK
            } else {
                content = codePoint or (1 shl Content.WIDTH_SHIFT)
            }
        }
        if (width != 0) {
            content = content and Content.WIDTH_MASK.inv()
            content = content or (width shl Content.WIDTH_SHIFT)
        }
        wr(index, CONTENT, content)
    }

    fun insertCells(position: Int, n: Int, fillCellData: CellData) {
        val pos = position % length
        if (pos != 0 && getWidth(pos - 1) == 2) setCellFromCodepoint(pos - 1, 0, 1, fillCellData)
        if (n < length - pos) {
            val cell = CellData()
            for (i in length - pos - n - 1 downTo 0) setCell(pos + n + i, loadCell(pos + i, cell))
            for (i in 0 until n) setCell(pos + i, fillCellData)
        } else {
            for (i in pos until length) setCell(i, fillCellData)
        }
        if (getWidth(length - 1) == 2) setCellFromCodepoint(length - 1, 0, 1, fillCellData)
    }

    fun deleteCells(position: Int, n: Int, fillCellData: CellData) {
        val pos = position % length
        if (n < length - pos) {
            val cell = CellData()
            for (i in 0 until length - pos - n) setCell(pos + i, loadCell(pos + n + i, cell))
            for (i in length - n until length) setCell(i, fillCellData)
        } else {
            for (i in pos until length) setCell(i, fillCellData)
        }
        if (pos != 0 && getWidth(pos - 1) == 2) setCellFromCodepoint(pos - 1, 0, 1, fillCellData)
        if (getWidth(pos) == 0 && hasContent(pos) == 0) setCellFromCodepoint(pos, 0, 1, fillCellData)
    }

    fun replaceCells(startCol: Int, end: Int, fillCellData: CellData, respectProtect: Boolean = false) {
        var start = startCol
        if (respectProtect) {
            if (start != 0 && getWidth(start - 1) == 2 && isProtected(start - 1) == 0) setCellFromCodepoint(start - 1, 0, 1, fillCellData)
            if (end < length && getWidth(end - 1) == 2 && isProtected(end) == 0) setCellFromCodepoint(end, 0, 1, fillCellData)
            while (start < end && start < length) {
                if (isProtected(start) == 0) setCell(start, fillCellData)
                start++
            }
            return
        }
        if (start != 0 && getWidth(start - 1) == 2) setCellFromCodepoint(start - 1, 0, 1, fillCellData)
        if (end < length && getWidth(end - 1) == 2) setCellFromCodepoint(end, 0, 1, fillCellData)
        while (start < end && start < length) setCell(start++, fillCellData)
    }

    /** Returns true when memory could be reclaimed (unused by us; kept for parity). */
    fun resize(cols: Int, fillCellData: CellData) {
        if (cols == length) return
        if (cols > length) {
            data = data.copyOf(cols * CELL_SIZE)
            val old = length
            length = cols
            for (i in old until cols) setCell(i, fillCellData)
        } else {
            data = data.copyOf(cols * CELL_SIZE)
            combined.keys.removeAll { it >= cols }
            extendedAttrs.keys.removeAll { it >= cols }
        }
        length = cols
    }

    fun fill(fillCellData: CellData, respectProtect: Boolean = false) {
        if (respectProtect) {
            for (i in 0 until length) if (isProtected(i) == 0) setCell(i, fillCellData)
            return
        }
        combined = HashMap()
        extendedAttrs = HashMap()
        for (i in 0 until length) setCell(i, fillCellData)
    }

    fun copyFrom(line: BufferLine) {
        data = if (length != line.length) line.data.copyOf() else { line.data.copyInto(data); data }
        length = line.length
        combined = HashMap(line.combined)
        extendedAttrs = HashMap(line.extendedAttrs)
        isWrapped = line.isWrapped
    }

    fun clone(): BufferLine {
        val n = BufferLine(0)
        n.data = data.copyOf()
        n.length = length
        n.combined = HashMap(combined)
        n.extendedAttrs = HashMap(extendedAttrs)
        n.isWrapped = isWrapped
        return n
    }

    fun getTrimmedLength(): Int {
        for (i in length - 1 downTo 0) {
            if (data[i * CELL_SIZE + CONTENT] and Content.HAS_CONTENT_MASK != 0) {
                return i + (data[i * CELL_SIZE + CONTENT] shr Content.WIDTH_SHIFT)
            }
        }
        return 0
    }

    fun copyCellsFrom(src: BufferLine, srcCol: Int, destCol: Int, length: Int, applyInReverse: Boolean) {
        if (applyInReverse) {
            for (cell in length - 1 downTo 0) {
                for (i in 0 until CELL_SIZE) wr(destCol + cell, i, src.rd(srcCol + cell, i))
                if (src.rd(srcCol + cell, BG) and Bg.HAS_EXTENDED != 0) {
                    src.extendedAttrs[srcCol + cell]?.let { extendedAttrs[destCol + cell] = it } ?: extendedAttrs.remove(destCol + cell)
                }
            }
        } else {
            for (cell in 0 until length) {
                for (i in 0 until CELL_SIZE) wr(destCol + cell, i, src.rd(srcCol + cell, i))
                if (src.rd(srcCol + cell, BG) and Bg.HAS_EXTENDED != 0) {
                    src.extendedAttrs[srcCol + cell]?.let { extendedAttrs[destCol + cell] = it } ?: extendedAttrs.remove(destCol + cell)
                }
            }
        }
        // As in xterm.js: every combined entry at or after srcCol is carried over (not only the
        // copied range), keys taken up front in ascending order (Object.keys), values read as it
        // goes — which matters when a line copies within itself (reflow).
        for (key in src.combined.keys.sorted()) {
            if (key >= srcCol) src.combined[key]?.let { combined[key - srcCol + destCol] = it }
        }
    }

    /**
     * The row as text: [trimRight] drops trailing empty cells; the right half of a wide
     * character is skipped and an empty cell reads as a space (xterm's translateToString).
     */
    fun translateToString(trimRight: Boolean = false, startCol: Int = 0, endCol: Int = length, outColumns: MutableList<Int>? = null): String {
        var start = startCol
        var end = endCol
        if (trimRight) end = minOf(end, getTrimmedLength())
        outColumns?.clear()
        val result = StringBuilder()
        while (start < end) {
            val content = rd(start, CONTENT)
            val cp = content and Content.CODEPOINT_MASK
            val chars = if (content and Content.IS_COMBINED_MASK != 0) combined[start] ?: "" else if (cp != 0) cpString(cp) else " "
            result.append(chars)
            if (outColumns != null) for (i in chars.indices) outColumns.add(start)
            start += (content shr Content.WIDTH_SHIFT).let { if (it == 0) 1 else it }
        }
        outColumns?.add(start)
        return result.toString()
    }

    companion object {
        const val CELL_SIZE = 3
        private const val CONTENT = 0
        private const val FG = 1
        private const val BG = 2

        fun cpString(cp: Int): String = if (cp < 0x10000) cp.toChar().toString() else String(Character.toChars(cp))
    }
}
