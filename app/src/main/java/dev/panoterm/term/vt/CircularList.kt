package dev.panoterm.term.vt

/**
 * Ring buffer of lines: pushing onto a full list drops the oldest one. A port of xterm.js
 * 6.0.0 `CircularList` (common/CircularList.ts), MIT, with its trim / insert / delete
 * notifications (they keep markers on their line).
 */
internal class CircularList<T : Any>(maxLength: Int) {
    interface Listener {
        fun onTrim(amount: Int)
        fun onInsert(index: Int, amount: Int)
        fun onDelete(index: Int, amount: Int)
    }

    var listener: Listener? = null
    private var array = arrayOfNulls<Any>(maxLength)
    // Kept exactly like xterm.js: not wrapped around after splice / trimStart / shiftElements.
    private var startIndex = 0L
    private var len = 0

    var maxLength: Int = maxLength
        set(newMaxLength) {
            if (field == newMaxLength) return
            val newArray = arrayOfNulls<Any>(newMaxLength)
            for (i in 0 until minOf(newMaxLength, len)) newArray[i] = slot(i).let { if (it < 0) null else array[it] }
            array = newArray
            field = newMaxLength
            startIndex = 0L
        }

    var length: Int
        get() = len
        set(newLength) {
            // xterm.js clears these raw (not start-relative) slots; kept identical.
            if (newLength > len) for (i in len until newLength) if (i < array.size) array[i] = null
            len = newLength
        }

    val isFull get() = len == maxLength

    /*
     * Slot of a position, as xterm.js computes it: (start + index) % maxLength with JavaScript's
     * remainder. A negative result names no slot (array[-n] is a plain property: reads undefined,
     * writes are lost) — except -0, which JavaScript turns into slot 0.
     */
    private fun slot(index: Int): Int {
        if (maxLength == 0) return -1
        val sum = startIndex + index
        return if (sum >= 0) (sum % maxLength).toInt() else if (sum % maxLength == 0L) 0 else -1
    }

    @Suppress("UNCHECKED_CAST")
    operator fun get(index: Int): T? = slot(index).let { if (it < 0) null else array[it] as T? }

    operator fun set(index: Int, value: T?) { val k = slot(index); if (k >= 0) array[k] = value }

    fun push(value: T) {
        set(len, value)
        if (len == maxLength) {
            startIndex = (startIndex + 1) % maxLength
            listener?.onTrim(1)
        } else {
            len++
        }
    }

    /** Full list only: advances the start and returns the line that fell out, for reuse. */
    fun recycle(): T {
        check(len == maxLength) { "Can only recycle when the buffer is full" }
        startIndex = (startIndex + 1) % maxLength
        listener?.onTrim(1)
        return get(len - 1)!!
    }

    fun pop(): T? = get(len-- - 1)

    fun splice(start: Int, deleteCount: Int, vararg items: T) {
        if (deleteCount != 0) {
            for (i in start until len - deleteCount) set(i, get(i + deleteCount))
            len -= deleteCount
            listener?.onDelete(start, deleteCount)
        }
        for (i in len - 1 downTo start) set(i + items.size, get(i))
        for (i in items.indices) set(start + i, items[i])
        if (items.isNotEmpty()) listener?.onInsert(start, items.size)
        if (len + items.size > maxLength) {
            val countToTrim = len + items.size - maxLength
            startIndex += countToTrim
            len = maxLength
            listener?.onTrim(countToTrim)
        } else {
            len += items.size
        }
    }

    fun trimStart(count: Int) {
        val c = if (count > len) len else count
        startIndex += c
        len -= c
        listener?.onTrim(c)
    }

    fun shiftElements(start: Int, count: Int, offset: Int) {
        if (count <= 0) return
        require(start in 0 until len) { "start argument out of range" }
        require(start + offset >= 0) { "Cannot shift elements in list beyond index 0" }
        if (offset > 0) {
            for (i in count - 1 downTo 0) set(start + i + offset, get(start + i))
            val expandListBy = start + count + offset - len
            if (expandListBy > 0) {
                len += expandListBy
                while (len > maxLength) {
                    len--
                    startIndex++
                    listener?.onTrim(1)
                }
            }
        } else {
            for (i in 0 until count) set(start + i + offset, get(start + i))
        }
    }

}
