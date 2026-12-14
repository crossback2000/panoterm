package dev.panoterm.term.vt

/**
 * The terminal emulator: parses program output into the screen buffers and answers the
 * program's queries. Pure Kotlin (no Android), single-threaded.
 *
 * A port of xterm.js 6.0.0 (InputHandler, BufferService, CoreService, CoreMouseService,
 * CharsetService, UnicodeService with the Unicode 11 widths, OscLinkService and the browser
 * terminal's OSC color replies), MIT. PanoTerm rendered with exactly that version before, so
 * programs see the same terminal and the screen comes out the same; the differential tests
 * (app/src/test/.../vt) compare the two cell for cell.
 */
internal class Terminal(cols: Int = 80, rows: Int = 24, val scrollback: Int = 1000) : Parser.Handler {
    /** Everything a terminal emits. All calls happen inside [write] / [resize] / [mouse] on the caller's thread. */
    interface Listener {
        /** A reply to the program (device status, color query, SGR mouse report…), UTF-8. */
        fun onData(data: String) {}
        /** A reply that is raw bytes (X10 mouse report): each char is one byte. */
        fun onBinary(data: String) {}
        fun onBell() {}
        fun onTitle(title: String) {}
        /** The view position (ydisp) changed. */
        fun onScroll(ydisp: Int) {}
        fun onResize(cols: Int, rows: Int) {}
        /** Theme colors changed (OSC 4 / 10 / 11 / 12 and their resets). */
        fun onColors() {}
    }

    var listener: Listener? = null

    var cols = maxOf(cols, MINIMUM_COLS)
        private set
    var rows = maxOf(rows, MINIMUM_ROWS)
        private set

    // ---------- modes (CoreService, CoreMouseService) ----------
    var insertMode = false
        private set
    var convertEol = false
        private set
    var applicationCursorKeys = false
        private set
    var applicationKeypad = false
        private set
    var bracketedPasteMode = false
        private set
    /** DECSCUSR: null = the default (block, blinking per [cursorBlinkOption]). */
    var cursorStyle: String? = null
        private set
    var cursorBlink: Boolean? = null
        private set
    /** Option changed by DECSET / DECRST 12. */
    var cursorBlinkOption = true
        private set
    var origin = false
        private set
    var reverseWraparound = false
        private set
    var sendFocus = false
        private set
    /** DECSET 2026: the renderer holds the frame while this is on (at most a second). */
    var synchronizedOutput = false
    var wraparound = true
        private set
    var isCursorHidden = false
        private set
    var isCursorInitialized = false
        private set
    /** NONE, X10, VT200, DRAG, ANY. */
    var mouseProtocol = "NONE"
        private set
    /** DEFAULT, SGR, SGR_PIXELS. */
    var mouseEncoding = "DEFAULT"
        private set

    /**
     * Whether the user is looking at this terminal (its screen is open and the app in front).
     * Reported to programs that ask for focus events (DECSET 1004), like xterm.js did.
     */
    var focused = false
        private set

    fun setFocus(focused: Boolean) {
        if (this.focused == focused) return
        this.focused = focused
        if (sendFocus) listener?.onData(if (focused) "\u001b[I" else "\u001b[O")
    }

    /** User scrolled up: new output doesn't move the view. */
    var isUserScrolling = false
        private set

    // ---------- colors (ThemeService) ----------
    val theme = Theme()

    // ---------- buffers (BufferSet) ----------
    internal lateinit var normal: Buffer
        private set
    internal lateinit var alt: Buffer
        private set
    internal lateinit var buffer: Buffer
        private set
    val isAltBuffer get() = buffer === alt

    // ---------- parser state ----------
    private val parser = Parser(this)
    private val decoder = Utf8Decoder()
    private var parseBuffer = IntArray(4096)
    private var curAttrData = DEFAULT_ATTR_DATA.clone()
    private val eraseAttrDataInternal = DEFAULT_ATTR_DATA.clone()
    /** OSC 0 / 2. */
    var title = ""
        private set

    // CharsetService
    private var charset: Charset? = null
    private var glevel = 0
    private val charsets = arrayOfNulls<Charset>(4)

    // OscLinkService
    private val links = ArrayList<Link>()
    private val linksById = HashMap<String, Link>()
    private var nextLinkId = 1
    private class Link(val id: Int, val key: String?, val uri: String)

    // Mouse
    private var lastMouse: MouseEvent? = null

    // Dirty rows of the last write (viewport-relative), for partial repaints.
    var dirtyStart = 0
        private set
    var dirtyEnd = 0
        private set

    private var cachedBlankLine: BufferLine? = null

    /**
     * tmux 3.4 redrawing a scrolled row that begins with a wide character carried over from the
     * row above sends "W BS EL1": it prints the character at column 0, steps back onto its right
     * half and erases to the start of the line, which wipes the character it has just drawn
     * while tmux still shows it. 1 = a wide character was just printed at column 0 (SGR may
     * follow it), 2 = BS followed; any other output resets it, and EL1 is skipped only then.
     */
    private var tmuxWideRedraw = 0

    /**
     * Behave exactly as xterm.js 6.0.0 with its Unicode 11 provider: no tmux cluster sizes and no
     * tmux redraw fix. Only for the tests that compare the emulator with xterm.js.
     */
    internal var xtermCompat = false

    init {
        resetBuffers()
    }

    private fun resetBuffers() {
        normal = Buffer(true, this)
        normal.fillViewportRows()
        alt = Buffer(false, this)
        buffer = normal
        setupTabStops()
    }

    private fun setupTabStops(i: Int? = null) {
        normal.setupTabStops(i)
        alt.setupTabStops(i)
    }

    // =====================================================================================
    // Public API
    // =====================================================================================

    /** Feeds program output. */
    fun write(data: ByteArray, offset: Int = 0, length: Int = data.size) {
        val cursorStartX = buffer.x
        val cursorStartY = buffer.y
        dirtyStart = buffer.y; dirtyEnd = buffer.y
        var i = offset
        val end = offset + length
        while (i < end) {
            val chunkEnd = minOf(end, i + MAX_PARSEBUFFER_LENGTH)
            val need = chunkEnd - i
            if (parseBuffer.size < need) parseBuffer = IntArray(minOf(maxOf(need, parseBuffer.size * 2), MAX_PARSEBUFFER_LENGTH))
            val len = decoder.decode(data, i, chunkEnd, parseBuffer)
            parser.parse(parseBuffer, len)
            i = chunkEnd
        }
        cursorMoved = cursorMoved || buffer.x != cursorStartX || buffer.y != cursorStartY
    }

    /** Set by [write] when the cursor moved; the owner clears it. */
    var cursorMoved = false

    fun write(s: String) { val b = s.toByteArray(Charsets.UTF_8); write(b, 0, b.size) }

    fun resize(newCols: Int, newRows: Int) {
        val c = maxOf(newCols, MINIMUM_COLS)
        val r = maxOf(newRows, MINIMUM_ROWS)
        if (c == cols && r == rows) return
        cols = c
        rows = r
        normal.resize(c, r)
        alt.resize(c, r)
        setupTabStops(c)
        listener?.onResize(c, r)
    }

    /** Scrolls the view by [disp] lines (negative = back in time). */
    fun scrollLines(disp: Int) {
        val b = buffer
        if (disp < 0) {
            if (b.ydisp == 0) return
            isUserScrolling = true
        } else if (disp + b.ydisp >= b.ybase) {
            isUserScrolling = false
        }
        val old = b.ydisp
        b.ydisp = maxOf(minOf(b.ydisp + disp, b.ybase), 0)
        if (old == b.ydisp) return
        listener?.onScroll(b.ydisp)
    }

    fun scrollToBottom() = scrollLines(buffer.ybase - buffer.ydisp)
    fun scrollToLine(line: Int) { val amount = line - buffer.ydisp; if (amount != 0) scrollLines(amount) }

    /** A marker on the line [cursorYOffset] rows from the cursor (normal screen only). */
    fun addMarker(cursorYOffset: Int): Marker? {
        if (buffer !== normal) return null
        return buffer.addMarker(buffer.ybase + buffer.y + cursorYOffset)
    }

    /** The address of an OSC 8 link id stored in a cell's extended attributes. */
    fun linkUri(id: Int): String? = links.getOrNull(id - 1)?.uri

    /** Full reset (RIS), as the terminal does on ESC c. */
    fun reset() {
        // CoreTerminal.reset(): input handler, buffers, charsets, modes, mouse.
        curAttrData = DEFAULT_ATTR_DATA.clone()
        eraseAttrDataInternal.fg = 0; eraseAttrDataInternal.bg = 0; eraseAttrDataInternal.extended = ExtendedAttrs()
        resetBuffers()
        isUserScrolling = false
        charset = null; charsets.fill(null); glevel = 0
        resetCoreModes()
        mouseProtocol = "NONE"; mouseEncoding = "DEFAULT"; lastMouse = null
        cachedBlankLine = null
        listener?.onScroll(buffer.ydisp)
    }

    private fun resetCoreModes() {
        insertMode = false
        applicationCursorKeys = false
        applicationKeypad = false
        bracketedPasteMode = false
        cursorBlink = null
        cursorStyle = null
        origin = false
        reverseWraparound = false
        sendFocus = false
        synchronizedOutput = false
        wraparound = true
    }

    // ---------- mouse (CoreMouseService.triggerMouseEvent) ----------

    class MouseEvent(
        var col: Int, var row: Int, val x: Int, val y: Int,
        val button: Int, val action: Int,
        var ctrl: Boolean = false, var alt: Boolean = false, var shift: Boolean = false,
    ) {
        fun same(o: MouseEvent, pixels: Boolean) =
            (if (pixels) x == o.x && y == o.y else col == o.col && row == o.row) &&
                button == o.button && action == o.action && ctrl == o.ctrl && alt == o.alt && shift == o.shift
    }

    val mouseEventsActive get() = mouseProtocol != "NONE"

    /**
     * Reports a mouse event to the program if its mouse mode wants it ([col] / [row] 0-based).
     * Returns whether a report was sent.
     */
    fun mouse(e: MouseEvent): Boolean {
        if (e.col < 0 || e.col >= cols || e.row < 0 || e.row >= rows) return false
        if (e.button == MOUSE_WHEEL && e.action == MOUSE_MOVE) return false
        if (e.button == MOUSE_NONE && e.action != MOUSE_MOVE) return false
        // Sideways wheel actions are for the wheel only (xterm.js CoreMouseAction.LEFT / RIGHT = 2 / 3,
        // not the button numbers: comparing with those turned every button release away).
        if (e.button != MOUSE_WHEEL && (e.action == MOUSE_WHEEL_LEFT || e.action == MOUSE_WHEEL_RIGHT)) return false
        e.col++
        e.row++
        if (e.action == MOUSE_MOVE && lastMouse?.same(e, mouseEncoding == "SGR_PIXELS") == true) return false
        if (!restrict(e)) return false
        val report = encodeMouse(e)
        if (report.isNotEmpty()) {
            if (mouseEncoding == "DEFAULT") listener?.onBinary(report) else listener?.onData(report)
        }
        lastMouse = e
        return true
    }

    private fun restrict(e: MouseEvent): Boolean = when (mouseProtocol) {
        "X10" -> if (e.button == MOUSE_WHEEL || e.action != MOUSE_DOWN) false else { e.ctrl = false; e.alt = false; e.shift = false; true }
        "VT200" -> e.action != MOUSE_MOVE
        "DRAG" -> !(e.action == MOUSE_MOVE && e.button == MOUSE_NONE)
        "ANY" -> true
        else -> false
    }

    private fun mouseCode(e: MouseEvent, isSGR: Boolean): Int {
        var code = (if (e.ctrl) 16 else 0) or (if (e.shift) 4 else 0) or (if (e.alt) 8 else 0)
        if (e.button == MOUSE_WHEEL) {
            code = code or 64
            code = code or e.action
        } else {
            code = code or (e.button and 3)
            if (e.button and 4 != 0) code = code or 64
            if (e.button and 8 != 0) code = code or 128
            if (e.action == MOUSE_MOVE) code = code or MOUSE_MOVE
            else if (e.action == MOUSE_UP && !isSGR) code = code or MOUSE_NONE
        }
        return code
    }

    private fun encodeMouse(e: MouseEvent): String = when (mouseEncoding) {
        "SGR" -> "\u001b[<${mouseCode(e, true)};${e.col};${e.row}${if (e.action == MOUSE_UP && e.button != MOUSE_WHEEL) 'm' else 'M'}"
        "SGR_PIXELS" -> "\u001b[<${mouseCode(e, true)};${e.x};${e.y}${if (e.action == MOUSE_UP && e.button != MOUSE_WHEEL) 'm' else 'M'}"
        else -> {
            val p0 = mouseCode(e, false) + 32
            val p1 = e.col + 32
            val p2 = e.row + 32
            if (p0 > 255 || p1 > 255 || p2 > 255) "" else "\u001b[M${p0.toChar()}${p1.toChar()}${p2.toChar()}"
        }
    }

    // =====================================================================================
    // Parser.Handler (InputHandler)
    // =====================================================================================

    override fun print(data: IntArray, start: Int, end: Int) {
        val b = buffer
        val startX = b.x
        val cols = cols
        val wraparoundMode = wraparound
        val insert = insertMode
        val curAttr = curAttrData
        var bufferRow = b.lines[b.ybase + b.y]!!
        markDirty(b.y)
        if (b.x != 0 && end - start > 0 && bufferRow.getWidth(b.x - 1) == 2) {
            bufferRow.setCellFromCodepoint(b.x - 1, 0, 1, curAttr)
        }
        var precedingJoinState = parser.precedingJoinState
        var pos = start
        while (pos < end) {
            var code = data[pos]
            pos++
            val cs = charset
            if (code < 127 && cs != null) {
                val ch = cs[code]
                if (ch != '\u0000') code = ch.code
            }
            val currentInfo = charProperties(code, precedingJoinState)
            var chWidth = extractWidth(currentInfo)
            val shouldJoin = extractShouldJoin(currentInfo)
            val oldWidth = if (shouldJoin) extractWidth(precedingJoinState) else 0
            precedingJoinState = currentInfo
            val linkId = curAttrData.extended.urlId
            @Suppress("ControlFlowWithEmptyBody")
            if (linkId != 0) { /* OscLinkService.addLineToLink: only used for link cleanup, not needed */ }
            if (b.x + chWidth - oldWidth > cols) {
                if (wraparoundMode) {
                    val oldRow = bufferRow
                    var oldCol = b.x - oldWidth
                    b.x = oldWidth
                    b.y++
                    if (b.y == b.scrollBottom + 1) {
                        b.y--
                        scroll(eraseAttrData(), true)
                    } else {
                        if (b.y >= rows) b.y = rows - 1
                        b.lines[b.ybase + b.y]!!.isWrapped = true
                    }
                    bufferRow = b.lines[b.ybase + b.y]!!
                    if (oldWidth > 0) bufferRow.copyCellsFrom(oldRow, oldCol, 0, oldWidth, false)
                    while (oldCol < cols) oldRow.setCellFromCodepoint(oldCol++, 0, 1, curAttr)
                } else {
                    b.x = cols - 1
                    if (chWidth == 2) continue
                }
            }
            if (shouldJoin && b.x != 0) {
                val offset = if (bufferRow.getWidth(b.x - 1) != 0) 1 else 2
                bufferRow.addCodepointToCell(b.x - offset, code, chWidth)
                var delta = chWidth - oldWidth
                while (--delta >= 0) bufferRow.setCellFromCodepoint(b.x++, 0, 0, curAttr)
                continue
            }
            if (insert) {
                bufferRow.insertCells(b.x, chWidth - oldWidth, b.getNullCell(curAttr))
                if (bufferRow.getWidth(cols - 1) == 2) bufferRow.setCellFromCodepoint(cols - 1, 0, 1, curAttr)
            }
            bufferRow.setCellFromCodepoint(b.x++, code, chWidth, curAttr)
            if (chWidth > 0) {
                while (--chWidth != 0) bufferRow.setCellFromCodepoint(b.x++, 0, 0, curAttr)
            }
        }
        parser.precedingJoinState = precedingJoinState
        if (b.x < cols && end - start > 0 && bufferRow.getWidth(b.x) == 0 && bufferRow.hasContent(b.x) == 0) {
            bufferRow.setCellFromCodepoint(b.x, 0, 1, curAttr)
        }
        tmuxWideRedraw = if (!xtermCompat && startX == 0 && b.x == 2 && bufferRow.getWidth(0) == 2) 1 else 0
        markDirty(b.y)
    }

    override fun execute(code: Int) {
        val wideRedraw = tmuxWideRedraw
        tmuxWideRedraw = 0
        when (code) {
            0x07 -> listener?.onBell()
            0x0A, 0x0B, 0x0C -> lineFeed()
            0x0D -> buffer.x = 0
            0x08 -> {
                backspace()
                if (wideRedraw == 1 && buffer.x == 1) tmuxWideRedraw = 2
            }
            0x09 -> tab()
            0x0E -> setgLevel(1)
            0x0F -> setgLevel(0)
            0x84 -> index()     // C1 IND
            0x85 -> nextLine()  // C1 NEL
            0x88 -> tabSet()    // C1 HTS
        }
    }

    override fun csi(ident: Int, params: Params) {
        val p = params
        val wideRedraw = tmuxWideRedraw
        tmuxWideRedraw = 0
        when (ident) {
            '@'.code -> insertChars(p)
            (' '.code shl 8) or '@'.code -> scrollLeft(p)
            'A'.code -> cursorUp(p)
            (' '.code shl 8) or 'A'.code -> scrollRight(p)
            'B'.code -> cursorDown(p)
            'C'.code -> moveCursor(p0(p).or1(), 0)
            'D'.code -> moveCursor(-p0(p).or1(), 0)
            'E'.code -> { cursorDown(p); buffer.x = 0 }
            'F'.code -> { cursorUp(p); buffer.x = 0 }
            'G'.code -> setCursor(p0(p).or1() - 1, buffer.y)
            'H'.code, 'f'.code -> cursorPosition(p)
            'I'.code -> cursorForwardTab(p)
            'J'.code -> eraseInDisplay(p, false)
            ('?'.code shl 8) or 'J'.code -> eraseInDisplay(p, true)
            'K'.code -> if (!(wideRedraw == 2 && p0(p) == 1 && buffer.x == 1)) eraseInLine(p, false)
            ('?'.code shl 8) or 'K'.code -> eraseInLine(p, true)
            'L'.code -> insertLines(p)
            'M'.code -> deleteLines(p)
            'P'.code -> deleteChars(p)
            'S'.code -> scrollUp(p)
            'T'.code -> scrollDown(p)
            'X'.code -> eraseChars(p)
            'Z'.code -> cursorBackwardTab(p)
            '`'.code -> setCursor(p0(p).or1() - 1, buffer.y)
            'a'.code -> moveCursor(p0(p).or1(), 0)
            'b'.code -> repeatPrecedingCharacter(p)
            'c'.code -> if (p0(p) <= 0) listener?.onData("\u001b[?1;2c")
            ('>'.code shl 8) or 'c'.code -> if (p0(p) <= 0) listener?.onData("\u001b[>0;276;0c")
            'd'.code -> setCursor(buffer.x, p0(p).or1() - 1)
            'e'.code -> moveCursor(0, p0(p).or1())
            'g'.code -> tabClear(p)
            'h'.code -> setMode(p)
            ('?'.code shl 8) or 'h'.code -> setModePrivate(p)
            'l'.code -> resetMode(p)
            ('?'.code shl 8) or 'l'.code -> resetModePrivate(p)
            'm'.code -> {
                charAttributes(p)
                if (wideRedraw == 1) tmuxWideRedraw = 1
            }
            'n'.code -> deviceStatus(p)
            ('?'.code shl 8) or 'n'.code -> if (p0(p) == 6) listener?.onData("\u001b[?${buffer.y + 1};${buffer.x + 1}R")
            ('!'.code shl 8) or 'p'.code -> softReset()
            (' '.code shl 8) or 'q'.code -> setCursorStyle(p)
            'r'.code -> setScrollRegion(p)
            's'.code -> saveCursor()
            't'.code -> {} // window manipulation: all window options are off in xterm.js by default
            'u'.code -> restoreCursor()
            ('\''.code shl 8) or '}'.code -> insertColumns(p)
            ('\''.code shl 8) or '~'.code -> deleteColumns(p)
            ('"'.code shl 8) or 'q'.code -> selectProtected(p)
            ('$'.code shl 8) or 'p'.code -> requestMode(p, true)
            ((('?'.code shl 8) or '$'.code) shl 8) or 'p'.code -> requestMode(p, false)
        }
    }

    override fun esc(ident: Int) {
        tmuxWideRedraw = 0
        val fin = (ident and 0xFF).toChar()
        val inter = ident shr 8
        if (inter == 0) {
            when (fin) {
                '7' -> saveCursor()
                '8' -> restoreCursor()
                'D' -> index()
                'E' -> nextLine()
                'H' -> tabSet()
                'M' -> reverseIndex()
                '=' -> applicationKeypad = true
                '>' -> applicationKeypad = false
                'c' -> fullReset()
                'n' -> setgLevel(2)
                'o' -> setgLevel(3)
                '|' -> setgLevel(3)
                '}' -> setgLevel(2)
                '~' -> setgLevel(1)
                else -> {}
            }
            return
        }
        if (inter == '%'.code && (fin == '@' || fin == 'G')) { selectDefaultCharset(); return }
        if (inter == '#'.code && fin == '8') { screenAlignmentPattern(); return }
        if (inter in 0x28..0x2F && VtCharsets.FLAGS.indexOf(fin) >= 0) {
            if (inter == '/'.code) return
            val g = when (inter) { '('.code -> 0; ')'.code, '-'.code -> 1; '*'.code, '.'.code -> 2; '+'.code -> 3; else -> -1 }
            if (g >= 0) setgCharset(g, VtCharsets.BY_FLAG[fin])
        }
    }

    override fun oscWanted(id: Int) = id in OSC_IDS
    override fun osc(id: Int, data: String) {
        tmuxWideRedraw = 0
        when (id) {
            0, 2 -> setTitle(data)
            1 -> {} // icon name: unused
            4 -> setOrReportIndexedColor(data)
            8 -> setHyperlink(data)
            10 -> setOrReportSpecialColor(data, 0)
            11 -> setOrReportSpecialColor(data, 1)
            12 -> setOrReportSpecialColor(data, 2)
            104 -> restoreIndexedColor(data)
            110 -> { theme.restore(Theme.FOREGROUND); listener?.onColors() }
            111 -> { theme.restore(Theme.BACKGROUND); listener?.onColors() }
            112 -> { theme.restore(Theme.CURSOR); listener?.onColors() }
        }
    }

    override fun dcsWanted(ident: Int) = ident == (('$'.code shl 8) or 'q'.code)
    override fun dcs(ident: Int, params: Params, data: String) {
        tmuxWideRedraw = 0
        requestStatusString(data)
    }

    // =====================================================================================
    // InputHandler operations
    // =====================================================================================

    private fun p0(p: Params) = p.params[0]
    private fun Int.or1() = if (this == 0) 1 else this
    /** xterm.js computes with doubles: sums of huge parameters must not wrap around. */
    private fun sat(a: Int, b: Int): Int = (a.toLong() + b).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()

    private fun markDirty(y: Int) {
        if (y < dirtyStart) dirtyStart = y else if (y > dirtyEnd) dirtyEnd = y
    }

    private fun markRangeDirty(y1: Int, y2: Int) {
        val a = minOf(y1, y2); val bb = maxOf(y1, y2)
        if (a < dirtyStart) dirtyStart = a
        if (bb > dirtyEnd) dirtyEnd = bb
    }

    private fun eraseAttrData(): AttributeData {
        eraseAttrDataInternal.bg = eraseAttrDataInternal.bg and (Attr.CM_MASK or 0xFFFFFF).inv()
        eraseAttrDataInternal.bg = eraseAttrDataInternal.bg or (curAttrData.bg and 0xFC000000.toInt().inv())
        return eraseAttrDataInternal
    }

    /** BufferService.scroll: one line up within the scroll region (into scrollback at the top). */
    private fun scroll(eraseAttr: AttributeData, isWrapped: Boolean = false) {
        val b = buffer
        var newLine = cachedBlankLine
        if (newLine == null || newLine.length != cols || newLine.getFg(0) != eraseAttr.fg || newLine.getBg(0) != eraseAttr.bg) {
            newLine = b.getBlankLine(eraseAttr, isWrapped)
            cachedBlankLine = newLine
        }
        newLine.isWrapped = isWrapped
        val topRow = b.ybase + b.scrollTop
        val bottomRow = b.ybase + b.scrollBottom
        if (b.scrollTop == 0) {
            val willBufferBeTrimmed = b.lines.isFull
            if (bottomRow == b.lines.length - 1) {
                if (willBufferBeTrimmed) b.lines.recycle().copyFrom(newLine) else b.lines.push(newLine.clone())
            } else {
                b.lines.splice(bottomRow + 1, 0, newLine.clone())
            }
            if (!willBufferBeTrimmed) {
                b.ybase++
                if (!isUserScrolling) b.ydisp++
            } else {
                if (isUserScrolling) b.ydisp = maxOf(b.ydisp - 1, 0)
            }
        } else {
            val scrollRegionHeight = bottomRow - topRow + 1
            b.lines.shiftElements(topRow + 1, scrollRegionHeight - 1, -1)
            b.lines[bottomRow] = newLine.clone()
        }
        if (!isUserScrolling) b.ydisp = b.ybase
        listener?.onScroll(b.ydisp)
        // CoreTerminal: bufferService.onScroll → markRangeDirty(scrollTop, scrollBottom)
        markRangeDirty(b.scrollTop, b.scrollBottom)
    }

    private fun lineFeed() {
        val b = buffer
        markDirty(b.y)
        if (convertEol) b.x = 0
        b.y++
        if (b.y == b.scrollBottom + 1) {
            b.y--
            scroll(eraseAttrData())
        } else if (b.y >= rows) {
            b.y = rows - 1
        } else {
            b.lines[b.ybase + b.y]!!.isWrapped = false
        }
        if (b.x >= cols) b.x--
        markDirty(b.y)
    }

    private fun backspace() {
        val b = buffer
        if (!reverseWraparound) {
            restrictCursor()
            if (b.x > 0) b.x--
            return
        }
        restrictCursor(cols)
        if (b.x > 0) {
            b.x--
        } else {
            if (b.x == 0 && b.y > b.scrollTop && b.y <= b.scrollBottom && b.lines[b.ybase + b.y]?.isWrapped == true) {
                b.lines[b.ybase + b.y]!!.isWrapped = false
                b.y--
                b.x = cols - 1
                val line = b.lines[b.ybase + b.y]!!
                if (line.hasWidth(b.x) != 0 && line.hasContent(b.x) == 0) b.x--
            }
        }
        restrictCursor()
    }

    private fun tab() {
        val b = buffer
        if (b.x >= cols) return
        b.x = b.nextStop()
    }

    private fun setgLevel(level: Int) {
        glevel = level
        charset = charsets.getOrNull(level)
    }

    private fun setgCharset(g: Int, cs: Charset?) {
        charsets[g] = cs
        if (glevel == g) charset = cs
    }

    private fun restrictCursor(maxCol: Int = cols - 1) {
        val b = buffer
        b.x = minOf(maxCol, maxOf(0, b.x))
        b.y = if (origin) minOf(b.scrollBottom, maxOf(b.scrollTop, b.y)) else minOf(rows - 1, maxOf(0, b.y))
        markDirty(b.y)
    }

    private fun setCursor(x: Int, y: Int) {
        val b = buffer
        markDirty(b.y)
        if (origin) {
            b.x = x
            b.y = sat(b.scrollTop, y)
        } else {
            b.x = x
            b.y = y
        }
        restrictCursor()
        markDirty(b.y)
    }

    private fun moveCursor(x: Int, y: Int) {
        restrictCursor()
        setCursor(sat(buffer.x, x), sat(buffer.y, y))
    }

    private fun cursorUp(p: Params) {
        val diffToTop = buffer.y - buffer.scrollTop
        if (diffToTop >= 0) moveCursor(0, -minOf(diffToTop, p0(p).or1())) else moveCursor(0, -p0(p).or1())
    }

    private fun cursorDown(p: Params) {
        val diffToBottom = buffer.scrollBottom - buffer.y
        if (diffToBottom >= 0) moveCursor(0, minOf(diffToBottom, p0(p).or1())) else moveCursor(0, p0(p).or1())
    }

    private fun cursorPosition(p: Params) {
        setCursor(if (p.length >= 2) p.params[1].or1() - 1 else 0, p0(p).or1() - 1)
    }

    private fun tabClear(p: Params) {
        when (p0(p)) {
            0 -> buffer.tabs.remove(buffer.x)
            3 -> buffer.tabs = HashSet()
        }
    }

    private fun cursorForwardTab(p: Params) {
        if (buffer.x >= cols) return
        var n = minOf(p0(p).or1(), cols)
        while (n-- > 0) buffer.x = buffer.nextStop()
    }

    private fun cursorBackwardTab(p: Params) {
        if (buffer.x >= cols) return
        var n = minOf(p0(p).or1(), cols)
        while (n-- > 0) buffer.x = buffer.prevStop()
    }

    private fun selectProtected(p: Params) {
        val v = p0(p)
        if (v == 1) curAttrData.bg = curAttrData.bg or Bg.PROTECTED
        if (v == 2 || v == 0) curAttrData.bg = curAttrData.bg and Bg.PROTECTED.inv()
    }

    private fun eraseInBufferLine(y: Int, start: Int, end: Int, clearWrap: Boolean = false, respectProtect: Boolean = false) {
        val line = buffer.lines[buffer.ybase + y]!!
        line.replaceCells(start, end, buffer.getNullCell(eraseAttrData()), respectProtect)
        if (clearWrap) line.isWrapped = false
    }

    private fun resetBufferLine(y: Int, respectProtect: Boolean = false) {
        val line = buffer.lines[buffer.ybase + y]
        if (line != null) {
            line.fill(buffer.getNullCell(eraseAttrData()), respectProtect)
            buffer.clearMarkers(buffer.ybase + y)
            line.isWrapped = false
        }
    }

    private fun eraseInDisplay(p: Params, respectProtect: Boolean) {
        restrictCursor(cols)
        val b = buffer
        var j: Int
        when (p0(p)) {
            0 -> {
                j = b.y
                markDirty(j)
                eraseInBufferLine(j++, b.x, cols, b.x == 0, respectProtect)
                while (j < rows) { resetBufferLine(j, respectProtect); j++ }
                markDirty(j)
            }
            1 -> {
                j = b.y
                markDirty(j)
                eraseInBufferLine(j, 0, b.x + 1, true, respectProtect)
                if (b.x + 1 >= cols) b.lines[j + 1]?.isWrapped = false
                while (j-- > 0) resetBufferLine(j, respectProtect)
                markDirty(0)
            }
            2 -> {
                j = rows
                markDirty(j - 1)
                while (j-- > 0) resetBufferLine(j, respectProtect)
                markDirty(0)
            }
            3 -> {
                val scrollBackSize = b.lines.length - rows
                if (scrollBackSize > 0) {
                    b.lines.trimStart(scrollBackSize)
                    b.ybase = maxOf(b.ybase - scrollBackSize, 0)
                    b.ydisp = maxOf(b.ydisp - scrollBackSize, 0)
                    listener?.onScroll(0)
                }
            }
        }
    }

    private fun eraseInLine(p: Params, respectProtect: Boolean) {
        restrictCursor(cols)
        val b = buffer
        when (p0(p)) {
            0 -> eraseInBufferLine(b.y, b.x, cols, b.x == 0, respectProtect)
            1 -> eraseInBufferLine(b.y, 0, b.x + 1, false, respectProtect)
            2 -> eraseInBufferLine(b.y, 0, cols, true, respectProtect)
        }
        markDirty(b.y)
    }

    private fun insertLines(p: Params) {
        restrictCursor()
        val b = buffer
        // Each step shifts the region by a line: after rows steps more change nothing (xterm.js would loop on).
        var n = minOf(p0(p).or1(), rows)
        if (b.y > b.scrollBottom || b.y < b.scrollTop) return
        val row = b.ybase + b.y
        val scrollBottomRowsOffset = rows - 1 - b.scrollBottom
        val scrollBottomAbsolute = rows - 1 + b.ybase - scrollBottomRowsOffset + 1
        while (n-- > 0) {
            b.lines.splice(scrollBottomAbsolute - 1, 1)
            b.lines.splice(row, 0, b.getBlankLine(eraseAttrData()))
        }
        markRangeDirty(b.y, b.scrollBottom)
        b.x = 0
    }

    private fun deleteLines(p: Params) {
        restrictCursor()
        val b = buffer
        var n = minOf(p0(p).or1(), rows)
        if (b.y > b.scrollBottom || b.y < b.scrollTop) return
        val row = b.ybase + b.y
        var j = rows - 1 - b.scrollBottom
        j = rows - 1 + b.ybase - j
        while (n-- > 0) {
            b.lines.splice(row, 1)
            b.lines.splice(j, 0, b.getBlankLine(eraseAttrData()))
        }
        markRangeDirty(b.y, b.scrollBottom)
        b.x = 0
    }

    private fun insertChars(p: Params) {
        restrictCursor()
        val b = buffer
        b.lines[b.ybase + b.y]?.let {
            it.insertCells(b.x, p0(p).or1(), b.getNullCell(eraseAttrData()))
            markDirty(b.y)
        }
    }

    private fun deleteChars(p: Params) {
        restrictCursor()
        val b = buffer
        b.lines[b.ybase + b.y]?.let {
            it.deleteCells(b.x, p0(p).or1(), b.getNullCell(eraseAttrData()))
            markDirty(b.y)
        }
    }

    private fun scrollUp(p: Params) {
        val b = buffer
        var n = minOf(p0(p).or1(), rows)
        while (n-- > 0) {
            b.lines.splice(b.ybase + b.scrollTop, 1)
            b.lines.splice(b.ybase + b.scrollBottom, 0, b.getBlankLine(eraseAttrData()))
        }
        markRangeDirty(b.scrollTop, b.scrollBottom)
    }

    private fun scrollDown(p: Params) {
        val b = buffer
        var n = minOf(p0(p).or1(), rows)
        while (n-- > 0) {
            b.lines.splice(b.ybase + b.scrollBottom, 1)
            b.lines.splice(b.ybase + b.scrollTop, 0, b.getBlankLine(DEFAULT_ATTR_DATA))
        }
        markRangeDirty(b.scrollTop, b.scrollBottom)
    }

    private fun forRegionLines(action: (BufferLine) -> Unit) {
        val b = buffer
        if (b.y > b.scrollBottom || b.y < b.scrollTop) return
        for (yy in b.scrollTop..b.scrollBottom) {
            val line = b.lines[b.ybase + yy]!!
            action(line)
            line.isWrapped = false
        }
        markRangeDirty(b.scrollTop, b.scrollBottom)
    }

    private fun scrollLeft(p: Params) { val n = p0(p).or1(); forRegionLines { it.deleteCells(0, n, buffer.getNullCell(eraseAttrData())) } }
    private fun scrollRight(p: Params) { val n = p0(p).or1(); forRegionLines { it.insertCells(0, n, buffer.getNullCell(eraseAttrData())) } }
    private fun insertColumns(p: Params) { val n = p0(p).or1(); forRegionLines { it.insertCells(buffer.x, n, buffer.getNullCell(eraseAttrData())) } }
    private fun deleteColumns(p: Params) { val n = p0(p).or1(); forRegionLines { it.deleteCells(buffer.x, n, buffer.getNullCell(eraseAttrData())) } }

    private fun eraseChars(p: Params) {
        restrictCursor()
        val b = buffer
        b.lines[b.ybase + b.y]?.let {
            it.replaceCells(b.x, sat(b.x, p0(p).or1()), b.getNullCell(eraseAttrData()))
            markDirty(b.y)
        }
    }

    private fun repeatPrecedingCharacter(p: Params) {
        val joinState = parser.precedingJoinState
        if (joinState == 0) return
        val length = p0(p).or1()
        val chWidth = extractWidth(joinState)
        val b = buffer
        val x = b.x - chWidth
        val bufferRow = b.lines[b.ybase + b.y]!!
        val text = bufferRow.getString(x)
        val cps = text.codePoints().toArray()
        if (cps.isEmpty()) {
            // xterm.js prints an empty range here, which still runs print()'s edge fixes.
            print(IntArray(0), 0, 0)
            return
        }
        // xterm.js allocates the whole repetition; an absurd count is capped (1M code points) instead.
        val capped = minOf(cps.size.toLong() * length, REP_LIMIT.toLong()).toInt()
        val data = IntArray(capped)
        for (i in 0 until capped) data[i] = cps[i % cps.size]
        print(data, 0, capped)
    }

    private fun setMode(p: Params) {
        for (i in 0 until p.length) when (p.params[i]) {
            4 -> insertMode = true
            20 -> convertEol = true
        }
    }

    private fun resetMode(p: Params) {
        for (i in 0 until p.length) when (p.params[i]) {
            4 -> insertMode = false
            20 -> convertEol = false
        }
    }

    private fun setModePrivate(p: Params) {
        for (i in 0 until p.length) {
            when (p.params[i]) {
                1 -> applicationCursorKeys = true
                2 -> { setgCharset(0, null); setgCharset(1, null); setgCharset(2, null); setgCharset(3, null) }
                3 -> {} // 132 columns: needs windowOptions.setWinLines (off)
                6 -> { origin = true; setCursor(0, 0) }
                7 -> wraparound = true
                12 -> cursorBlinkOption = true
                45 -> reverseWraparound = true
                66 -> applicationKeypad = true
                9 -> mouseProtocol = "X10"
                1000 -> mouseProtocol = "VT200"
                1002 -> mouseProtocol = "DRAG"
                1003 -> mouseProtocol = "ANY"
                1004 -> { sendFocus = true; listener?.onData(if (focused) "\u001b[I" else "\u001b[O") }
                1006 -> mouseEncoding = "SGR"
                1016 -> mouseEncoding = "SGR_PIXELS"
                25 -> isCursorHidden = false
                1048 -> saveCursor()
                1049 -> { saveCursor(); activateAlt() }
                47, 1047 -> activateAlt()
                2004 -> bracketedPasteMode = true
                2026 -> synchronizedOutput = true
            }
        }
    }

    private fun activateAlt() {
        if (buffer !== alt) {
            alt.fillViewportRows(eraseAttrData())
            alt.x = normal.x
            alt.y = normal.y
            buffer = alt
            listener?.onScroll(buffer.ydisp)
        }
        isCursorInitialized = true
        markRangeDirty(0, rows - 1)
    }

    private fun activateNormal() {
        if (buffer !== normal) {
            normal.x = alt.x
            normal.y = alt.y
            alt.clearAllMarkers()
            alt.clear()
            buffer = normal
            listener?.onScroll(buffer.ydisp)
        }
    }

    private fun resetModePrivate(p: Params) {
        for (i in 0 until p.length) {
            when (val m = p.params[i]) {
                1 -> applicationCursorKeys = false
                3 -> {}
                6 -> { origin = false; setCursor(0, 0) }
                7 -> wraparound = false
                12 -> cursorBlinkOption = false
                45 -> reverseWraparound = false
                66 -> applicationKeypad = false
                9, 1000, 1002, 1003 -> mouseProtocol = "NONE"
                1004 -> sendFocus = false
                1006, 1016 -> mouseEncoding = "DEFAULT"
                25 -> isCursorHidden = true
                1048 -> restoreCursor()
                1049, 47, 1047 -> {
                    activateNormal()
                    if (m == 1049) restoreCursor()
                    isCursorInitialized = true
                    markRangeDirty(0, rows - 1)
                }
                2004 -> bracketedPasteMode = false
                2026 -> { synchronizedOutput = false; markRangeDirty(0, rows - 1) }
            }
        }
    }

    private fun requestMode(p: Params, ansi: Boolean) {
        val m = p0(p)
        fun f(v: Int) = listener?.onData("\u001b[${if (ansi) "" else "?"}$m;$v\$y")
        fun b2v(v: Boolean) = if (v) 1 else 2
        if (ansi) {
            f(when (m) { 2 -> 4; 4 -> b2v(insertMode); 12 -> 3; 20 -> b2v(convertEol); else -> 0 })
            return
        }
        f(when (m) {
            1 -> b2v(applicationCursorKeys)
            3 -> 0
            6 -> b2v(origin)
            7 -> b2v(wraparound)
            8 -> 3
            9 -> b2v(mouseProtocol == "X10")
            12 -> b2v(cursorBlinkOption)
            25 -> b2v(!isCursorHidden)
            45 -> b2v(reverseWraparound)
            66 -> b2v(applicationKeypad)
            67 -> 4
            1000 -> b2v(mouseProtocol == "VT200")
            1002 -> b2v(mouseProtocol == "DRAG")
            1003 -> b2v(mouseProtocol == "ANY")
            1004 -> b2v(sendFocus)
            1005 -> 4
            1006 -> b2v(mouseEncoding == "SGR")
            1015 -> 4
            1016 -> b2v(mouseEncoding == "SGR_PIXELS")
            1048 -> 1
            47, 1047, 1049 -> b2v(buffer === alt)
            2004 -> b2v(bracketedPasteMode)
            2026 -> b2v(synchronizedOutput)
            else -> 0
        })
    }

    private fun updateAttrColor(color0: Int, mode: Int, c1: Int, c2: Int, c3: Int): Int {
        var color = color0
        if (mode == 2) {
            color = color or Attr.CM_RGB
            color = color and Attr.RGB_MASK.inv()
            color = color or AttributeData.fromColorRGB(c1, c2, c3)
        } else if (mode == 5) {
            color = color and (Attr.CM_MASK or Attr.PCOLOR_MASK).inv()
            color = color or Attr.CM_P256 or (c1 and 0xff)
        }
        return color
    }

    private fun extractColor(params: Params, pos: Int, attr: AttributeData): Int {
        val accu = intArrayOf(0, 0, -1, 0, 0, 0)
        var cSpace = 0
        var advance = 0
        do {
            accu[advance + cSpace] = params.params[pos + advance]
            if (params.hasSubParams(pos + advance)) {
                val subparams = params.getSubParams(pos + advance)!!
                var i = 0
                do {
                    if (accu[1] == 5) cSpace = 1
                    accu[advance + i + 1 + cSpace] = subparams[i]
                } while (++i < subparams.size && i + advance + 1 + cSpace < accu.size)
                break
            }
            if ((accu[1] == 5 && advance + cSpace >= 2) || (accu[1] == 2 && advance + cSpace >= 5)) break
            if (accu[1] != 0) cSpace = 1
        } while (++advance + pos < params.length && advance + cSpace < accu.size)
        for (i in 2 until accu.size) if (accu[i] == -1) accu[i] = 0
        when (accu[0]) {
            38 -> attr.fg = updateAttrColor(attr.fg, accu[1], accu[3], accu[4], accu[5])
            48 -> attr.bg = updateAttrColor(attr.bg, accu[1], accu[3], accu[4], accu[5])
            58 -> {
                attr.extended = attr.extended.clone()
                attr.extended.underlineColor = updateAttrColor(attr.extended.underlineColor, accu[1], accu[3], accu[4], accu[5])
            }
        }
        return advance
    }

    private fun processUnderline(style0: Int, attr: AttributeData) {
        var style = style0
        attr.extended = attr.extended.clone()
        if (style == -1 || style > 5) style = 1
        attr.extended.underlineStyle = style
        attr.fg = attr.fg or Fg.UNDERLINE
        if (style == 0) attr.fg = attr.fg and Fg.UNDERLINE.inv()
        attr.updateExtended()
    }

    private fun processSGR0(attr: AttributeData) {
        attr.fg = DEFAULT_ATTR_DATA.fg
        attr.bg = DEFAULT_ATTR_DATA.bg
        attr.extended = attr.extended.clone()
        attr.extended.underlineStyle = Underline.NONE
        attr.extended.underlineColor = attr.extended.underlineColor and (Attr.CM_MASK or Attr.RGB_MASK).inv()
        attr.updateExtended()
    }

    private fun charAttributes(params: Params) {
        if (params.length == 1 && params.params[0] == 0) {
            processSGR0(curAttrData)
            return
        }
        val l = params.length
        val attr = curAttrData
        var i = 0
        while (i < l) {
            val p = params.params[i]
            when {
                p in 30..37 -> { attr.fg = attr.fg and (Attr.CM_MASK or Attr.PCOLOR_MASK).inv(); attr.fg = attr.fg or Attr.CM_P16 or (p - 30) }
                p in 40..47 -> { attr.bg = attr.bg and (Attr.CM_MASK or Attr.PCOLOR_MASK).inv(); attr.bg = attr.bg or Attr.CM_P16 or (p - 40) }
                p in 90..97 -> { attr.fg = attr.fg and (Attr.CM_MASK or Attr.PCOLOR_MASK).inv(); attr.fg = attr.fg or Attr.CM_P16 or (p - 90) or 8 }
                p in 100..107 -> { attr.bg = attr.bg and (Attr.CM_MASK or Attr.PCOLOR_MASK).inv(); attr.bg = attr.bg or Attr.CM_P16 or (p - 100) or 8 }
                p == 0 -> processSGR0(attr)
                p == 1 -> attr.fg = attr.fg or Fg.BOLD
                p == 3 -> attr.bg = attr.bg or Bg.ITALIC
                p == 4 -> {
                    attr.fg = attr.fg or Fg.UNDERLINE
                    processUnderline(if (params.hasSubParams(i)) params.getSubParams(i)!![0] else Underline.SINGLE, attr)
                }
                p == 5 -> attr.fg = attr.fg or Fg.BLINK
                p == 7 -> attr.fg = attr.fg or Fg.INVERSE
                p == 8 -> attr.fg = attr.fg or Fg.INVISIBLE
                p == 9 -> attr.fg = attr.fg or Fg.STRIKETHROUGH
                p == 2 -> attr.bg = attr.bg or Bg.DIM
                p == 21 -> processUnderline(Underline.DOUBLE, attr)
                p == 22 -> { attr.fg = attr.fg and Fg.BOLD.inv(); attr.bg = attr.bg and Bg.DIM.inv() }
                p == 23 -> attr.bg = attr.bg and Bg.ITALIC.inv()
                p == 24 -> { attr.fg = attr.fg and Fg.UNDERLINE.inv(); processUnderline(Underline.NONE, attr) }
                p == 25 -> attr.fg = attr.fg and Fg.BLINK.inv()
                p == 27 -> attr.fg = attr.fg and Fg.INVERSE.inv()
                p == 28 -> attr.fg = attr.fg and Fg.INVISIBLE.inv()
                p == 29 -> attr.fg = attr.fg and Fg.STRIKETHROUGH.inv()
                p == 39 -> { attr.fg = attr.fg and (Attr.CM_MASK or Attr.RGB_MASK).inv(); attr.fg = attr.fg or (DEFAULT_ATTR_DATA.fg and (Attr.PCOLOR_MASK or Attr.RGB_MASK)) }
                p == 49 -> { attr.bg = attr.bg and (Attr.CM_MASK or Attr.RGB_MASK).inv(); attr.bg = attr.bg or (DEFAULT_ATTR_DATA.bg and (Attr.PCOLOR_MASK or Attr.RGB_MASK)) }
                p == 38 || p == 48 || p == 58 -> i += extractColor(params, i, attr)
                p == 53 -> attr.bg = attr.bg or Bg.OVERLINE
                p == 55 -> attr.bg = attr.bg and Bg.OVERLINE.inv()
                p == 59 -> { attr.extended = attr.extended.clone(); attr.extended.underlineColor = -1; attr.updateExtended() }
            }
            i++
        }
    }

    private fun deviceStatus(p: Params) {
        when (p0(p)) {
            5 -> listener?.onData("\u001b[0n")
            6 -> listener?.onData("\u001b[${buffer.y + 1};${buffer.x + 1}R")
        }
    }

    private fun softReset() {
        isCursorHidden = false
        val b = buffer
        b.scrollTop = 0
        b.scrollBottom = rows - 1
        curAttrData = DEFAULT_ATTR_DATA.clone()
        resetCoreModes()
        charset = null; charsets.fill(null); glevel = 0
        b.savedX = 0
        b.savedY = b.ybase
        b.savedCurAttrData.fg = curAttrData.fg
        b.savedCurAttrData.bg = curAttrData.bg
        b.savedCharset = charset
        origin = false
    }

    private fun setCursorStyle(p: Params) {
        val param = if (p.length == 0) 1 else p.params[0]
        if (param == 0) {
            cursorStyle = null
            cursorBlink = null
        } else {
            when (param) {
                1, 2 -> cursorStyle = "block"
                3, 4 -> cursorStyle = "underline"
                5, 6 -> cursorStyle = "bar"
            }
            cursorBlink = param % 2 == 1
        }
    }

    private fun setScrollRegion(p: Params) {
        val top = p0(p).or1()
        var bottom = if (p.length >= 2) p.params[1] else 0
        if (p.length < 2 || bottom > rows || bottom == 0) bottom = rows
        if (bottom > top) {
            buffer.scrollTop = top - 1
            buffer.scrollBottom = bottom - 1
            setCursor(0, 0)
        }
    }

    private fun saveCursor() {
        val b = buffer
        b.savedX = b.x
        b.savedY = b.ybase + b.y
        b.savedCurAttrData.fg = curAttrData.fg
        b.savedCurAttrData.bg = curAttrData.bg
        b.savedCharset = charset
    }

    private fun restoreCursor() {
        val b = buffer
        b.x = b.savedX
        b.y = maxOf(b.savedY - b.ybase, 0)
        curAttrData.fg = b.savedCurAttrData.fg
        curAttrData.bg = b.savedCurAttrData.bg
        // xterm.js: charset = (this as any)._savedCharset (always undefined), then the buffer's if set.
        charset = null
        if (b.savedCharset != null) charset = b.savedCharset
        restrictCursor()
    }

    private fun setTitle(data: String) {
        title = data
        listener?.onTitle(data)
    }

    private fun setOrReportIndexedColor(data: String) {
        val slots = data.split(';').toMutableList()
        var changed = false
        while (slots.size > 1) {
            val idx = slots.removeAt(0)
            val spec = slots.removeAt(0)
            if (idx.isNotEmpty() && idx.all { it in '0'..'9' }) {
                val index = idx.toIntOrNull() ?: continue
                if (index in 0..255) {
                    if (spec == "?") {
                        listener?.onData("\u001b]4;$index;${toRgbString(theme.ansi[index])}\u001b\\")
                    } else {
                        parseColor(spec)?.let { theme.ansi[index] = it; changed = true }
                    }
                }
            }
        }
        if (changed) listener?.onColors()
    }

    private fun setOrReportSpecialColor(data: String, offset0: Int) {
        var offset = offset0
        val slots = data.split(';')
        for (slot in slots) {
            if (offset >= 3) break
            if (slot == "?") {
                val c = when (offset) { 0 -> theme.foreground; 1 -> theme.background; else -> theme.cursor }
                listener?.onData("\u001b]${10 + offset};${toRgbString(c)}\u001b\\")
            } else {
                parseColor(slot)?.let {
                    when (offset) { 0 -> theme.foreground = it; 1 -> theme.background = it; else -> theme.cursor = it }
                    listener?.onColors()
                }
            }
            offset++
        }
    }

    private fun restoreIndexedColor(data: String) {
        if (data.isEmpty()) {
            theme.restore(null)
            listener?.onColors()
            return
        }
        var changed = false
        for (slot in data.split(';')) {
            if (slot.isNotEmpty() && slot.all { it in '0'..'9' }) {
                val index = slot.toIntOrNull() ?: continue
                if (index in 0..255) { theme.restore(index); changed = true }
            }
        }
        if (changed) listener?.onColors()
    }

    private fun setHyperlink(data: String) {
        val idx = data.indexOf(';')
        if (idx == -1) return
        val id = data.substring(0, idx).trim()
        val uri = data.substring(idx + 1)
        if (uri.isNotEmpty()) { createHyperlink(id, uri); return }
        if (id.isNotBlank()) return
        finishHyperlink()
    }

    private fun createHyperlink(params: String, uri: String) {
        if (curAttrData.extended.urlId != 0) finishHyperlink()
        val idParam = params.split(':').firstOrNull { it.startsWith("id=") }
        val key = idParam?.substring(3)?.ifEmpty { null }
        curAttrData.extended = curAttrData.extended.clone()
        curAttrData.extended.urlId = registerLink(key, uri)
        curAttrData.updateExtended()
    }

    private fun registerLink(key: String?, uri: String): Int {
        if (key != null) {
            val k = "$key;;$uri"
            linksById[k]?.let { return it.id }
            val l = Link(nextLinkId++, k, uri)
            links.add(l); linksById[k] = l
            return l.id
        }
        val l = Link(nextLinkId++, null, uri)
        links.add(l)
        return l.id
    }

    private fun finishHyperlink() {
        curAttrData.extended = curAttrData.extended.clone()
        curAttrData.extended.urlId = 0
        curAttrData.updateExtended()
    }

    private fun nextLine() {
        buffer.x = 0
        index()
    }

    private fun selectDefaultCharset() {
        setgLevel(0)
        setgCharset(0, null)
    }

    private fun index() {
        restrictCursor()
        val b = buffer
        b.y++
        if (b.y == b.scrollBottom + 1) {
            b.y--
            scroll(eraseAttrData())
        } else if (b.y >= rows) {
            b.y = rows - 1
        }
        restrictCursor()
    }

    private fun tabSet() { buffer.tabs.add(buffer.x) }

    private fun reverseIndex() {
        restrictCursor()
        val b = buffer
        if (b.y == b.scrollTop) {
            val scrollRegionHeight = b.scrollBottom - b.scrollTop
            b.lines.shiftElements(b.ybase + b.y, scrollRegionHeight, 1)
            b.lines[b.ybase + b.y] = b.getBlankLine(eraseAttrData())
            markRangeDirty(b.scrollTop, b.scrollBottom)
        } else {
            b.y--
            restrictCursor()
        }
    }

    private fun fullReset() {
        parser.reset()
        reset()
    }

    private fun screenAlignmentPattern() {
        val cell = CellData()
        cell.content = (1 shl Content.WIDTH_SHIFT) or 'E'.code
        cell.fg = curAttrData.fg
        cell.bg = curAttrData.bg
        setCursor(0, 0)
        val b = buffer
        for (yOffset in 0 until rows) {
            val line = b.lines[b.ybase + b.y + yOffset]
            if (line != null) {
                line.fill(cell)
                line.isWrapped = false
            }
        }
        markRangeDirty(0, rows - 1)
        setCursor(0, 0)
    }

    private fun requestStatusString(data: String) {
        fun f(s: String) = listener?.onData("\u001b$s\u001b\\")
        val b = buffer
        when (data) {
            "\"q" -> f("P1\$r${if (curAttrData.isProtected()) 1 else 0}\"q")
            "\"p" -> f("P1\$r61;1\"p")
            "r" -> f("P1\$r${b.scrollTop + 1};${b.scrollBottom + 1}r")
            "m" -> f("P1\$r0m")
            " q" -> f("P1\$r${2 - (if (cursorBlinkOption) 1 else 0)} q") // option cursorStyle 'block'
            else -> f("P0\$r")
        }
    }

    // ---------- Unicode (UnicodeService + Unicode 11 provider) ----------

    internal fun charProperties(codepoint: Int, preceding: Int): Int =
        if (xtermCompat) xtermJoinProperties(codepoint, preceding) else joinProperties(codepoint, preceding)

    companion object {
        const val MINIMUM_COLS = 2
        const val MINIMUM_ROWS = 1
        private const val MAX_PARSEBUFFER_LENGTH = 131072
        private const val REP_LIMIT = 1_000_000
        private val OSC_IDS = setOf(0, 1, 2, 4, 8, 10, 11, 12, 104, 110, 111, 112)

        // CoreMouseButton / CoreMouseAction
        const val MOUSE_LEFT = 0
        const val MOUSE_MIDDLE = 1
        const val MOUSE_RIGHT = 2
        const val MOUSE_NONE = 3
        const val MOUSE_WHEEL = 4
        const val MOUSE_UP = 0
        const val MOUSE_DOWN = 1
        const val MOUSE_MOVE = 32
        const val MOUSE_WHEEL_LEFT = 2
        const val MOUSE_WHEEL_RIGHT = 3

        internal fun extractShouldJoin(v: Int) = v and 1 != 0
        internal fun extractWidth(v: Int) = (v shr 1) and 3

        /** Join state: the cluster so far ended with a zero-width joiner (the next character joins it). */
        private const val JOIN_AFTER_ZWJ = 1 shl 3
        /** Join state: the cluster so far is one regional indicator (a second one makes it a flag). */
        private const val JOIN_LONE_RI = 1 shl 4

        private const val ZWJ = 0x200D
        private const val VS16 = 0xFE0F
        private fun isRegionalIndicator(c: Int) = c in 0x1F1E6..0x1F1FF
        private fun isEmojiModifier(c: Int) = c in 0x1F3FB..0x1F3FF

        /**
         * Width and join of [codepoint] after a character whose join state is [preceding]
         * (0 = nothing to join): bit 0 joins the preceding cell, bits 1-2 the cell width the
         * cluster then takes, bits 3-4 [JOIN_AFTER_ZWJ] / [JOIN_LONE_RI].
         *
         * Grapheme clusters are sized as tmux sizes them, since tmux places every character
         * after one by cursor position: a regional indicator is 2 cells and a pair of them one
         * flag; VS16 (emoji presentation) makes the cluster 2 cells; an emoji modifier joins a
         * 2-cell emoji (after anything else it stands alone); a zero-width joiner joins the next
         * character. Other zero-width characters join the preceding one, as in xterm.js.
         */
        internal fun joinProperties(codepoint: Int, preceding: Int): Int {
            val oldWidth = extractWidth(preceding)
            val canJoin = preceding != 0 && oldWidth != 0
            fun joined(width: Int, flags: Int = 0) = ((width and 3) shl 1) or 1 or flags
            if (canJoin) {
                when {
                    preceding and JOIN_AFTER_ZWJ != 0 -> return joined(maxOf(oldWidth, wcwidth(codepoint)))
                    codepoint == ZWJ -> return joined(oldWidth, JOIN_AFTER_ZWJ)
                    codepoint == VS16 -> return joined(2)
                    isEmojiModifier(codepoint) && oldWidth == 2 && preceding and JOIN_LONE_RI == 0 -> return joined(2)
                    isRegionalIndicator(codepoint) && preceding and JOIN_LONE_RI != 0 -> return joined(2)
                }
            }
            if (isRegionalIndicator(codepoint)) return (2 shl 1) or JOIN_LONE_RI
            val width = wcwidth(codepoint)
            if (width == 0 && canJoin) return joined(oldWidth)
            return (width and 3) shl 1
        }

        /** Cells the character takes: 0 (combining), 1 or 2 (wide). Unicode 11 tables, as xterm.js. */
        fun wcwidth(num: Int): Int {
            if (num < 32) return 0
            if (num < 127) return 1
            if (num < 0xA0) return 0
            val r = UnicodeTables.RANGES
            var lo = 0
            var hi = r.size / 3 - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (num > r[mid * 3 + 1]) lo = mid + 1
                else if (num < r[mid * 3]) hi = mid - 1
                else return r[mid * 3 + 2]
            }
            return 1
        }

        /** xterm.js's Unicode 11 join: a zero-width character joins the preceding one, nothing else does. */
        internal fun xtermJoinProperties(codepoint: Int, preceding: Int): Int {
            var width = wcwidth(codepoint)
            var shouldJoin = width == 0 && preceding != 0
            if (shouldJoin) {
                val oldWidth = extractWidth(preceding)
                if (oldWidth == 0) shouldJoin = false
                else if (oldWidth > width) width = oldWidth
            }
            return ((width and 3) shl 1) or (if (shouldJoin) 1 else 0)
        }

        /** Width of a string in cells, clusters sized as the terminal sizes them ([joinProperties]). */
        fun stringWidth(s: String): Int {
            var result = 0
            var preceding = 0
            var i = 0
            while (i < s.length) {
                val code = s.codePointAt(i)
                i += Character.charCount(code)
                val info = joinProperties(code, preceding)
                var w = extractWidth(info)
                if (extractShouldJoin(info)) w -= extractWidth(preceding)
                result += w
                preceding = info
            }
            return result
        }

        /** XParseColor: "rgb:r/g/b" (1-4 hex digits each) or "#rgb" .. "#rrrrggggbbbb". 0xRRGGBB or null. */
        fun parseColor(data: String): Int? {
            if (data.isEmpty()) return null
            var low = data.lowercase()
            if (low.startsWith("rgb:")) {
                low = low.substring(4)
                val parts = low.split('/')
                if (parts.size != 3) return null
                val n = parts[0].length
                if (n !in 1..4 || parts.any { it.length != n || !it.all { c -> c in '0'..'9' || c in 'a'..'f' } }) return null
                val base = when (n) { 1 -> 15.0; 2 -> 255.0; 3 -> 4095.0; else -> 65535.0 }
                val c = parts.map { Math.round(it.toInt(16) / base * 255).toInt() }
                return (c[0] shl 16) or (c[1] shl 8) or c[2]
            } else if (low.startsWith("#")) {
                low = low.substring(1)
                if (low.isNotEmpty() && low.all { it in '0'..'9' || it in 'a'..'f' } && low.length in listOf(3, 6, 9, 12)) {
                    val adv = low.length / 3
                    val result = IntArray(3)
                    for (i in 0 until 3) {
                        val c = low.substring(adv * i, adv * i + adv).toInt(16)
                        result[i] = when (adv) { 1 -> c shl 4; 2 -> c; 3 -> c shr 4; else -> c shr 8 }
                    }
                    return (result[0] shl 16) or (result[1] shl 8) or result[2]
                }
            }
            return null
        }

        /** "rgb:rrrr/gggg/bbbb" as xterm.js replies to color queries. */
        fun toRgbString(rgb: Int): String {
            fun pad(n: Int): String { val s = n.toString(16); val s2 = if (s.length < 2) "0$s" else s; return s2 + s2 }
            return "rgb:${pad(rgb shr 16 and 255)}/${pad(rgb shr 8 and 255)}/${pad(rgb and 255)}"
        }
    }
}

/** A color scheme's defaults: what the terminal starts with and programs' color changes reset to. */
internal class ColorScheme(val foreground: Int, val background: Int, val cursor: Int, val ansi: IntArray, val selection: Int)

/** The colors programs can query and change (xterm.js ThemeService with PanoTerm's theme). */
internal class Theme {
    var scheme = DARK
        private set
    // Start with the DARK scheme's values: [scheme] says DARK, so setLightTheme(false) is a no-op
    // and must find the dark colors already in place.
    var foreground = DARK.foreground
    var background = DARK.background
    var cursor = DARK.cursor
    val ansi = DARK.ansi.copyOf()

    /** Switches to [s]: every color, including ones a program changed, goes to its defaults. */
    fun use(s: ColorScheme) {
        scheme = s
        foreground = s.foreground; background = s.background; cursor = s.cursor
        s.ansi.copyInto(ansi)
    }

    fun restore(slot: Int?) {
        when (slot) {
            null -> scheme.ansi.copyInto(ansi)
            FOREGROUND -> foreground = scheme.foreground
            BACKGROUND -> background = scheme.background
            CURSOR -> cursor = scheme.cursor
            else -> ansi[slot] = scheme.ansi[slot]
        }
    }

    companion object {
        const val FOREGROUND = 256
        const val BACKGROUND = 257
        const val CURSOR = 258
        const val DEFAULT_FOREGROUND = 0xFFFFFF
        const val DEFAULT_BACKGROUND = 0x000000
        const val DEFAULT_CURSOR = 0xFFFFFF

        /** xterm.js DEFAULT_ANSI_COLORS: 16 Tango-like colors, the 6×6×6 cube, 24 greys. */
        val DEFAULT_ANSI: IntArray = IntArray(256).also { c ->
            val base = intArrayOf(
                0x2e3436, 0xcc0000, 0x4e9a06, 0xc4a000, 0x3465a4, 0x75507b, 0x06989a, 0xd3d7cf,
                0x555753, 0xef2929, 0x8ae234, 0xfce94f, 0x729fcf, 0xad7fa8, 0x34e2e2, 0xeeeeec,
            )
            base.copyInto(c)
            val v = intArrayOf(0x00, 0x5f, 0x87, 0xaf, 0xd7, 0xff)
            for (i in 0 until 216) c[16 + i] = (v[(i / 36) % 6] shl 16) or (v[(i / 6) % 6] shl 8) or v[i % 6]
            for (i in 0 until 24) { val g = 8 + i * 10; c[232 + i] = (g shl 16) or (g shl 8) or g }
        }

        /** xterm.js's own defaults: the differential tests compare the emulation against xterm.js with these. */
        val XTERM = ColorScheme(DEFAULT_FOREGROUND, DEFAULT_BACKGROUND, DEFAULT_CURSOR, DEFAULT_ANSI, 0x4D4D4D)

        /**
         * Dark: the app's ink-navy background (the bars around the terminal use the same family),
         * GitHub Dark's terminal colors for the 16 (the pair of LIGHT, readable on navy), the same
         * 256-color cube and greys, the brand teal cursor and VS Code Dark+'s selection.
         */
        val DARK = ColorScheme(
            0xE6EAF0, 0x0B0F15, 0x2DD4BF,
            DEFAULT_ANSI.copyOf().also {
                intArrayOf(
                    0x484F58, 0xFF7B72, 0x3FB950, 0xD29922, 0x58A6FF, 0xBC8CFF, 0x39C5CF, 0xB1BAC4,
                    0x6E7681, 0xFFA198, 0x56D364, 0xE3B341, 0x79C0FF, 0xD2A8FF, 0x56D4DD, 0xFFFFFF,
                ).copyInto(it)
            },
            0x264F78,
        )

        /**
         * Light: GitHub Light's terminal colors for the 16 (readable on white: yellow is dark
         * amber, "white" is grey), the same 256-color cube and greys, VS Code Light+'s selection.
         */
        val LIGHT = ColorScheme(
            0x1F2328, 0xFFFFFF, 0x1F2328,
            DEFAULT_ANSI.copyOf().also {
                intArrayOf(
                    0x24292F, 0xCF222E, 0x116329, 0x4D2D00, 0x0969DA, 0x8250DF, 0x1B7C83, 0x6E7781,
                    0x57606A, 0xA40E26, 0x1A7F37, 0x633C01, 0x218BFF, 0xA475F9, 0x3192AA, 0x8C959F,
                ).copyInto(it)
            },
            0xADD6FF,
        )
    }
}
