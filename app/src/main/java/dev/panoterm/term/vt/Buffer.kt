package dev.panoterm.term.vt

/** A line position that follows its line when old output is trimmed or lines are inserted / deleted. */
internal class Marker(line: Int) {
    var line: Int = line
        internal set
    var isDisposed = false
        private set
    internal var onDispose: (() -> Unit)? = null

    fun dispose() {
        if (isDisposed) return
        isDisposed = true
        line = -1
        onDispose?.invoke()
    }
}

/**
 * The normal or the alternate screen: lines (scrollback + viewport), cursor, scroll region,
 * tab stops, saved cursor and markers. A port of xterm.js 6.0.0 `Buffer` and `BufferReflow`
 * (common/buffer/), MIT, including reflow on column changes (normal screen only).
 */
internal class Buffer(private val hasScrollbackOption: Boolean, private val term: Terminal) : CircularList.Listener {
    var lines: CircularList<BufferLine>
    var ydisp = 0
    var ybase = 0
    var y = 0
    var x = 0
    var scrollBottom: Int
    var scrollTop: Int
    var tabs = HashSet<Int>()
    var savedY = 0
    var savedX = 0
    val savedCurAttrData: AttributeData = DEFAULT_ATTR_DATA.clone()
    var savedCharset: Charset? = null
    val markers = ArrayList<Marker>()
    private val nullCell = CellData.nullCell()
    private var cols: Int = term.cols
    private var rows: Int = term.rows
    private var isClearing = false

    init {
        lines = CircularList(correctBufferLength(rows))
        lines.listener = this
        scrollTop = 0
        scrollBottom = rows - 1
        setupTabStops()
    }

    fun getNullCell(attr: AttributeData?): CellData {
        if (attr != null) {
            nullCell.fg = attr.fg
            nullCell.bg = attr.bg
            nullCell.extended = attr.extended
        } else {
            nullCell.fg = 0
            nullCell.bg = 0
            nullCell.extended = ExtendedAttrs()
        }
        return nullCell
    }

    fun getBlankLine(attr: AttributeData, isWrapped: Boolean = false) = BufferLine(term.cols, getNullCell(attr), isWrapped)

    val hasScrollback get() = hasScrollbackOption && lines.maxLength > rows

    private fun correctBufferLength(rows: Int): Int = if (!hasScrollbackOption) rows else rows + term.scrollback

    fun fillViewportRows(fillAttr: AttributeData? = null) {
        if (lines.length == 0) {
            val attr = fillAttr ?: DEFAULT_ATTR_DATA
            var i = rows
            while (i-- > 0) lines.push(getBlankLine(attr))
        }
    }

    fun clear() {
        ydisp = 0
        ybase = 0
        y = 0
        x = 0
        lines = CircularList(correctBufferLength(rows))
        lines.listener = this
        scrollTop = 0
        scrollBottom = rows - 1
        setupTabStops()
    }

    fun resize(newCols: Int, newRows: Int) {
        val nullCell = getNullCell(DEFAULT_ATTR_DATA)
        val newMaxLength = correctBufferLength(newRows)
        if (newMaxLength > lines.maxLength) lines.maxLength = newMaxLength
        if (lines.length > 0) {
            if (cols < newCols) {
                for (i in 0 until lines.length) lines[i]!!.resize(newCols, nullCell)
            }
            var addToY = 0
            if (rows < newRows) {
                for (yy in rows until newRows) {
                    if (lines.length < newRows + ybase) {
                        if (ybase > 0 && lines.length <= ybase + y + addToY + 1) {
                            ybase--
                            addToY++
                            if (ydisp > 0) ydisp--
                        } else {
                            lines.push(BufferLine(newCols, nullCell))
                        }
                    }
                }
            } else {
                for (yy in rows downTo newRows + 1) {
                    if (lines.length > newRows + ybase) {
                        if (lines.length > ybase + y + 1) {
                            lines.pop()
                        } else {
                            ybase++
                            ydisp++
                        }
                    }
                }
            }
            if (newMaxLength < lines.maxLength) {
                val amountToTrim = lines.length - newMaxLength
                if (amountToTrim > 0) {
                    lines.trimStart(amountToTrim)
                    ybase = maxOf(ybase - amountToTrim, 0)
                    ydisp = maxOf(ydisp - amountToTrim, 0)
                    savedY = maxOf(savedY - amountToTrim, 0)
                }
                lines.maxLength = newMaxLength
            }
            x = minOf(x, newCols - 1)
            y = minOf(y, newRows - 1)
            if (addToY != 0) y += addToY
            savedX = minOf(savedX, newCols - 1)
            scrollTop = 0
        }
        scrollBottom = newRows - 1
        if (isReflowEnabled) {
            reflow(newCols, newRows)
            if (cols > newCols) {
                for (i in 0 until lines.length) lines[i]!!.resize(newCols, nullCell)
            }
        }
        cols = newCols
        rows = newRows
        ensureViewportLines(newCols, newRows)
    }

    /**
     * Not in xterm.js: shrinking and growing a buffer with little or no scrollback can leave
     * fewer lines than ybase + rows (xterm.js then throws on the next character printed at the
     * bottom). Restore the invariant instead; a consistent buffer is never changed here, so this
     * doesn't affect the differential tests.
     */
    private fun ensureViewportLines(newCols: Int, newRows: Int) {
        // An empty buffer (the alternate screen while unused) is filled when it is activated.
        if (lines.length == 0 || lines.length >= ybase + newRows) return
        val nullCell = getNullCell(DEFAULT_ATTR_DATA)
        if (ybase > lines.length - newRows) {
            ybase = maxOf(0, lines.length - newRows)
            ydisp = minOf(ydisp, ybase)
        }
        while (lines.length < ybase + newRows) lines.push(BufferLine(newCols, nullCell))
        y = minOf(y, newRows - 1)
    }

    private val isReflowEnabled get() = hasScrollbackOption

    private fun reflow(newCols: Int, newRows: Int) {
        if (cols == newCols) return
        if (newCols > cols) reflowLarger(newCols, newRows) else reflowSmaller(newCols, newRows)
    }

    private fun reflowLarger(newCols: Int, newRows: Int) {
        val toRemove = reflowLargerGetLinesToRemove(lines, cols, newCols, ybase + y, getNullCell(DEFAULT_ATTR_DATA))
        if (toRemove.isNotEmpty()) {
            val layout = ArrayList<Int>()
            var countRemoved = 0
            var nextToRemoveIndex = 0
            var nextToRemoveStart = toRemove[nextToRemoveIndex]
            var i = 0
            while (i < lines.length) {
                if (nextToRemoveStart == i) {
                    val countToRemove = toRemove[++nextToRemoveIndex]
                    onDelete(i - countRemoved, countToRemove)
                    i += countToRemove - 1
                    countRemoved += countToRemove
                    nextToRemoveStart = if (++nextToRemoveIndex < toRemove.size) toRemove[nextToRemoveIndex] else -1
                } else {
                    layout.add(i)
                }
                i++
            }
            val newLayoutLines = layout.map { lines[it]!! }
            for (k in newLayoutLines.indices) lines[k] = newLayoutLines[k]
            lines.length = layout.size
            reflowLargerAdjustViewport(newCols, newRows, countRemoved)
        }
    }

    private fun reflowLargerAdjustViewport(newCols: Int, newRows: Int, countRemoved: Int) {
        val nullCell = getNullCell(DEFAULT_ATTR_DATA)
        var viewportAdjustments = countRemoved
        while (viewportAdjustments-- > 0) {
            if (ybase == 0) {
                if (y > 0) y--
                if (lines.length < newRows) lines.push(BufferLine(newCols, nullCell))
            } else {
                if (ydisp == ybase) ydisp--
                ybase--
            }
        }
        savedY = maxOf(savedY - countRemoved, 0)
    }

    private class ToInsert(val start: Int, val newLines: List<BufferLine>)

    private fun reflowSmaller(newCols: Int, newRows: Int) {
        val nullCell = getNullCell(DEFAULT_ATTR_DATA)
        val toInsert = ArrayList<ToInsert>()
        var countToInsert = 0
        var yy = lines.length - 1
        while (yy >= 0) {
            var nextLine = lines[yy]
            if (nextLine == null || (!nextLine.isWrapped && nextLine.getTrimmedLength() <= newCols)) { yy--; continue }
            val wrappedLines = ArrayList<BufferLine>()
            wrappedLines.add(nextLine)
            while (nextLine!!.isWrapped && yy > 0) {
                nextLine = lines[--yy]
                wrappedLines.add(0, nextLine!!)
            }
            val absoluteY = ybase + y
            if (absoluteY >= yy && absoluteY < yy + wrappedLines.size) { yy--; continue }
            val lastLineLength = wrappedLines[wrappedLines.size - 1].getTrimmedLength()
            val destLineLengths = reflowSmallerGetNewLineLengths(wrappedLines, cols, newCols)
            val linesToAdd = destLineLengths.size - wrappedLines.size
            val trimmedLines = if (ybase == 0 && y != lines.length - 1) {
                maxOf(0, y - lines.maxLength + linesToAdd)
            } else {
                maxOf(0, lines.length - lines.maxLength + linesToAdd)
            }
            val newLines = ArrayList<BufferLine>()
            for (k in 0 until linesToAdd) newLines.add(getBlankLine(DEFAULT_ATTR_DATA, true))
            if (newLines.isNotEmpty()) {
                toInsert.add(ToInsert(yy + wrappedLines.size + countToInsert, newLines))
                countToInsert += newLines.size
            }
            wrappedLines.addAll(newLines)
            // Out-of-range reads are 0 here where xterm.js gets undefined (the copy loop then stops).
            var destLineIndex = destLineLengths.size - 1
            var destCol = destLineLengths.getOrElse(destLineIndex) { 0 }
            if (destCol == 0 && destLineIndex >= 0) {
                destLineIndex--
                destCol = destLineLengths.getOrElse(destLineIndex) { 0 }
            }
            var srcLineIndex = wrappedLines.size - linesToAdd - 1
            var srcCol = lastLineLength
            while (srcLineIndex >= 0) {
                val cellsToCopy = minOf(srcCol, destCol)
                if (destLineIndex < 0 || destLineIndex >= wrappedLines.size) break
                wrappedLines[destLineIndex].copyCellsFrom(wrappedLines[srcLineIndex], srcCol - cellsToCopy, destCol - cellsToCopy, cellsToCopy, true)
                destCol -= cellsToCopy
                if (destCol == 0) {
                    destLineIndex--
                    destCol = destLineLengths.getOrElse(destLineIndex) { 0 }
                }
                srcCol -= cellsToCopy
                if (srcCol == 0) {
                    srcLineIndex--
                    val wrappedLinesIndex = maxOf(srcLineIndex, 0)
                    srcCol = getWrappedLineTrimmedLength(wrappedLines, wrappedLinesIndex, cols)
                }
            }
            for (k in wrappedLines.indices) {
                val dl = destLineLengths.getOrNull(k)
                if (dl != null && dl < newCols) wrappedLines[k].setCell(dl, nullCell)
            }
            var viewportAdjustments = linesToAdd - trimmedLines
            while (viewportAdjustments-- > 0) {
                if (ybase == 0) {
                    if (y < newRows - 1) {
                        y++
                        lines.pop()
                    } else {
                        ybase++
                        ydisp++
                    }
                } else {
                    if (ybase < minOf(lines.maxLength, lines.length + countToInsert) - newRows) {
                        if (ybase == ydisp) ydisp++
                        ybase++
                    }
                }
            }
            savedY = minOf(savedY + linesToAdd, ybase + newRows - 1)
            yy--
        }
        if (toInsert.isNotEmpty()) {
            val insertEvents = ArrayList<IntArray>()
            val originalLines = ArrayList<BufferLine?>()
            for (k in 0 until lines.length) originalLines.add(lines[k])
            val originalLinesLength = lines.length
            var originalLineIndex = originalLinesLength - 1
            var nextToInsertIndex = 0
            var nextToInsert: ToInsert? = toInsert[nextToInsertIndex]
            lines.length = minOf(lines.maxLength, lines.length + countToInsert)
            var countInsertedSoFar = 0
            var i = minOf(lines.maxLength - 1, originalLinesLength + countToInsert - 1)
            while (i >= 0) {
                if (nextToInsert != null && nextToInsert.start > originalLineIndex + countInsertedSoFar) {
                    for (nextI in nextToInsert.newLines.size - 1 downTo 0) lines[i--] = nextToInsert.newLines[nextI]
                    i++
                    insertEvents.add(intArrayOf(originalLineIndex + 1, nextToInsert.newLines.size))
                    countInsertedSoFar += nextToInsert.newLines.size
                    nextToInsert = toInsert.getOrNull(++nextToInsertIndex)
                } else {
                    lines[i] = originalLines.getOrNull(originalLineIndex--)
                }
                i--
            }
            var insertCountEmitted = 0
            for (k in insertEvents.size - 1 downTo 0) {
                insertEvents[k][0] += insertCountEmitted
                onInsert(insertEvents[k][0], insertEvents[k][1])
                insertCountEmitted += insertEvents[k][1]
            }
            val amountToTrim = maxOf(0, originalLinesLength + countToInsert - lines.maxLength)
            if (amountToTrim > 0) onTrim(amountToTrim)
        }
    }

    fun setupTabStops(i0: Int? = null) {
        var i: Int
        if (i0 != null) {
            i = i0
            if (!tabs.contains(i)) i = prevStop(i)
        } else {
            tabs = HashSet()
            i = 0
        }
        while (i < cols) {
            tabs.add(i)
            i += TAB_STOP_WIDTH
        }
    }

    fun prevStop(x0: Int = x): Int {
        var xx = x0
        while (!tabs.contains(--xx) && xx > 0) { /* scan */ }
        return if (xx >= cols) cols - 1 else if (xx < 0) 0 else xx
    }

    fun nextStop(x0: Int = x): Int {
        var xx = x0
        while (!tabs.contains(++xx) && xx < cols) { /* scan */ }
        return if (xx >= cols) cols - 1 else if (xx < 0) 0 else xx
    }

    fun clearMarkers(yy: Int) {
        isClearing = true
        var i = 0
        while (i < markers.size) {
            if (markers[i].line == yy) {
                markers[i].dispose()
                markers.removeAt(i)
            } else i++
        }
        isClearing = false
    }

    fun clearAllMarkers() {
        isClearing = true
        for (m in markers.toList()) m.dispose()
        markers.clear()
        isClearing = false
    }

    fun addMarker(line: Int): Marker {
        val marker = Marker(line)
        markers.add(marker)
        marker.onDispose = { if (!isClearing) markers.remove(marker) }
        return marker
    }

    // CircularList notifications: keep markers on their line.
    override fun onTrim(amount: Int) {
        for (m in markers.toList()) {
            m.line -= amount
            if (m.line < 0) m.dispose()
        }
    }

    override fun onInsert(index: Int, amount: Int) {
        for (m in markers.toList()) if (m.line >= index) m.line += amount
    }

    override fun onDelete(index: Int, amount: Int) {
        for (m in markers.toList()) {
            if (m.line >= index && m.line < index + amount) m.dispose()
            if (m.line > index) m.line -= amount
        }
    }

    companion object {
        const val TAB_STOP_WIDTH = 8

        fun getWrappedLineTrimmedLength(lines: List<BufferLine>, i: Int, cols: Int): Int {
            if (i == lines.size - 1) return lines[i].getTrimmedLength()
            val endsInNull = lines[i].hasContent(cols - 1) == 0 && lines[i].getWidth(cols - 1) == 1
            val followingLineStartsWithWide = lines[i + 1].getWidth(0) == 2
            if (endsInNull && followingLineStartsWithWide) return cols - 1
            return cols
        }

        fun reflowLargerGetLinesToRemove(lines: CircularList<BufferLine>, oldCols: Int, newCols: Int, bufferAbsoluteY: Int, nullCell: CellData): List<Int> {
            val toRemove = ArrayList<Int>()
            var y = 0
            while (y < lines.length - 1) {
                var i = y
                var nextLine = lines[++i]
                if (nextLine == null || !nextLine.isWrapped) { y++; continue }
                val wrappedLines = arrayListOf(lines[y]!!)
                while (i < lines.length && nextLine != null && nextLine.isWrapped) {
                    wrappedLines.add(nextLine)
                    nextLine = lines[++i]
                }
                if (bufferAbsoluteY >= y && bufferAbsoluteY < i) {
                    y += wrappedLines.size - 1
                    y++
                    continue
                }
                var destLineIndex = 0
                var destCol = getWrappedLineTrimmedLength(wrappedLines, destLineIndex, oldCols)
                var srcLineIndex = 1
                var srcCol = 0
                while (srcLineIndex < wrappedLines.size) {
                    val srcTrimmedTineLength = getWrappedLineTrimmedLength(wrappedLines, srcLineIndex, oldCols)
                    val srcRemainingCells = srcTrimmedTineLength - srcCol
                    val destRemainingCells = newCols - destCol
                    val cellsToCopy = minOf(srcRemainingCells, destRemainingCells)
                    wrappedLines[destLineIndex].copyCellsFrom(wrappedLines[srcLineIndex], srcCol, destCol, cellsToCopy, false)
                    destCol += cellsToCopy
                    if (destCol == newCols) {
                        destLineIndex++
                        destCol = 0
                    }
                    srcCol += cellsToCopy
                    if (srcCol == srcTrimmedTineLength) {
                        srcLineIndex++
                        srcCol = 0
                    }
                    if (destCol == 0 && destLineIndex != 0) {
                        if (wrappedLines[destLineIndex - 1].getWidth(newCols - 1) == 2) {
                            wrappedLines[destLineIndex].copyCellsFrom(wrappedLines[destLineIndex - 1], newCols - 1, destCol++, 1, false)
                            wrappedLines[destLineIndex - 1].setCell(newCols - 1, nullCell)
                        }
                    }
                }
                wrappedLines[destLineIndex].replaceCells(destCol, newCols, nullCell)
                var countToRemove = 0
                for (k in wrappedLines.size - 1 downTo 1) {
                    if (k > destLineIndex || wrappedLines[k].getTrimmedLength() == 0) countToRemove++ else break
                }
                if (countToRemove > 0) {
                    toRemove.add(y + wrappedLines.size - countToRemove)
                    toRemove.add(countToRemove)
                }
                y += wrappedLines.size - 1
                y++
            }
            return toRemove
        }

        fun reflowSmallerGetNewLineLengths(wrappedLines: List<BufferLine>, oldCols: Int, newCols: Int): List<Int> {
            val newLineLengths = ArrayList<Int>()
            var cellsNeeded = 0
            for (i in wrappedLines.indices) cellsNeeded += getWrappedLineTrimmedLength(wrappedLines, i, oldCols)
            var srcCol = 0
            var srcLine = 0
            var cellsAvailable = 0
            while (cellsAvailable < cellsNeeded) {
                if (cellsNeeded - cellsAvailable < newCols) {
                    newLineLengths.add(cellsNeeded - cellsAvailable)
                    break
                }
                srcCol += newCols
                val oldTrimmedLength = getWrappedLineTrimmedLength(wrappedLines, srcLine, oldCols)
                if (srcCol > oldTrimmedLength) {
                    srcCol -= oldTrimmedLength
                    srcLine++
                }
                val endsWithWide = wrappedLines[srcLine].getWidth(srcCol - 1) == 2
                if (endsWithWide) srcCol--
                val lineLength = if (endsWithWide) newCols - 1 else newCols
                newLineLengths.add(lineLength)
                cellsAvailable += lineLength
            }
            return newLineLengths
        }
    }
}
