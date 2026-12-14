package dev.panoterm.term

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Magnifier
import androidx.core.graphics.withScale
import androidx.core.net.toUri
import dev.panoterm.term.vt.Attr
import dev.panoterm.term.vt.Bg
import dev.panoterm.term.vt.CellData
import dev.panoterm.term.vt.Content
import dev.panoterm.term.vt.Fg
import dev.panoterm.term.vt.Marker
import dev.panoterm.term.vt.Terminal
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Scrollback search result: [count] matches, the shown one is [index] (oldest = 0, -1 = none). */
data class SearchHit(val count: Int, val index: Int)

/** A Claude Code choice prompt (permission, question) detected on screen. */
data class ApprovalPrompt(
    val question: String,
    val options: List<Pair<String, String>>,
    /** Checkbox menu: a number toggles an option; → moves on to submitting. */
    val multi: Boolean = false,
) {
    /** Identifies this prompt: an answer from a notification is sent only while it is still on screen. */
    val key: String get() = (question + "\u0000" + options.joinToString("\u0000") { "${it.first}.${it.second}" }).hashCode().toString(16)
}

/**
 * The terminal: a native emulator ([Terminal], an exact port of xterm.js 6) drawn with Canvas.
 * Kinetic scrolling with sub-line offset, pinch zoom (font size), two-finger swipe, long-press
 * selection that grows word → sentence → paragraph → Claude message → all, selection handles
 * with a loupe, links, approval prompt analysis and scrollback search.
 *
 * Never takes focus: keyboard input goes through [TerminalInputView] / MainActivity. Main thread only.
 */
@SuppressLint("ViewConstructor")
class TerminalView(ctx: Context) : View(ctx) {
    interface Callbacks {
        fun onReady(cols: Int, rows: Int)
        fun onResize(cols: Int, rows: Int)
        fun onTermData(bytes: ByteArray)
        fun onModes(appCursor: Boolean, bracketedPaste: Boolean)
        fun onTap()
        fun onFontSize(size: Int)
        /** [confirm]: the visible text may not be the address (OSC 8 link): ask before opening. */
        fun onOpenUrl(url: String, confirm: Boolean)
        fun onPrompt(prompt: ApprovalPrompt?)
        /** Claude Code started or stopped working ([PanoText.agentBusy]). */
        fun onBusy(busy: Boolean) {}
        fun onGesture(name: String)
        /** Long-press started a text selection (for haptic feedback). */
        fun onSelectStart()
        /**
         * Selection changed. [dragging]: the finger is still extending it. [rect]: the selected
         * area in view pixels (visible part), for placing the copy/paste toolbar. [kind]: "input"
         * (Claude Code's input box), "block" (a Claude message) or "". [next]: the larger
         * selection the toolbar can offer ("sentence", "paragraph", "block", "all") or "".
         */
        fun onSelection(active: Boolean, dragging: Boolean, rect: Rect?, kind: String, next: String)
        /** Long-press on blank space at ([x], [y]) view pixels: offer paste. */
        fun onPasteMenu(x: Int, y: Int)
        /** tmux copy mode appeared on or left the screen ([tmuxCopyModeShown]). */
        fun onTmuxCopyMode(shown: Boolean) {}
        /** The tmux session on screen, or null: without tmux there is no history view and no hand-over. */
        fun tmuxSession(): String? = null
        /** Runs [command] on the server over the side channel; [done] gets its output (null on failure) on the main thread. */
        fun runQuiet(command: String, timeoutMs: Int, done: (String?) -> Unit) { done(null) }
        /** A program the drag was handed to copied [text] (read from its tmux buffer). */
        fun onCopied(text: String) {}
        /** A drag was handed over but no copy came back. */
        fun onCopyFailed() {}
    }

    private val main = Handler(Looper.getMainLooper())
    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    /** The emulator fed with the program's output. Scrollback as the WebView terminal had it. */
    internal val live = Terminal(80, 24, SCROLLBACK)
    private val liveText = TermText(live)
    /** The tmux pane's history while it is shown instead of [live] ([TmuxHistory]), else null. */
    private var hist: History? = null
    /** What is on screen, the history or [live]: drawing, scrolling and selection use it. */
    internal val term: Terminal get() = hist?.term ?: live
    private val text: TermText get() = hist?.text ?: liveText
    private var cb: Callbacks? = null
    private var ready = false
    private var destroyed = false

    // ---------- fonts and metrics ----------
    private var fontSize = 14
    private val regular: Typeface = runCatching { Typeface.createFromAsset(ctx.assets, "fonts/D2Coding-Regular.ttf") }.getOrDefault(Typeface.MONOSPACE)
    private val bold: Typeface = runCatching { Typeface.createFromAsset(ctx.assets, "fonts/D2Coding-Bold.ttf") }.getOrDefault(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD))
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { typeface = regular }
    /** For measuring glyphs only (keeps [textPaint]'s style while a run is being drawn). */
    private val measurePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { typeface = regular }
    private val fillPaint = Paint()
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var cellW = 8f
    private var cellH = 16f
    private var baseline = 12f
    private val padX get() = dp(4f)
    private val padY get() = dp(2f)
    /**
     * Glyphs the font draws exactly one / two cells wide (fallback fonts often don't), by
     * (codepoint shl 2 or width): 0 = not measured yet, [FITS_NO], [FITS_YES]. Primitive keys and
     * values: this is looked up for every non-ASCII cell of every frame.
     */
    private val glyphFits = android.util.SparseIntArray()

    // ---------- view state ----------
    private var bottomInset = 0
    /** Sub-line scroll offset in px (+ = moved towards newer output). */
    private var offsetPx = 0f
    private var focusedTerm = false
    private var composing = ""

    // Cursor blink (xterm: 600 ms, restarted on output / input).
    private var blinkOn = true
    private val blink = object : Runnable {
        override fun run() {
            blinkOn = !blinkOn
            invalidateCursor()
            main.postDelayed(this, BLINK_MS)
        }
    }

    init {
        isFocusable = false
        isFocusableInTouchMode = false
        isSoundEffectsEnabled = false // performClick on a tap must not click
        isHapticFeedbackEnabled = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        setBackgroundColor(0xFF000000.toInt() or live.theme.background)
        layoutParams = android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
        live.listener = object : Terminal.Listener {
            override fun onData(data: String) { cb?.onTermData(data.toByteArray(Charsets.UTF_8)) }
            override fun onBinary(data: String) { cb?.onTermData(data.toByteArray(Charsets.ISO_8859_1)) }
            override fun onResize(cols: Int, rows: Int) {}
            override fun onScroll(ydisp: Int) { scrolled = true }
            override fun onColors() { setBackgroundColor(0xFF000000.toInt() or live.theme.background) }
        }
        applyFont()
    }

    fun bind(fontSize: Int, cb: Callbacks) {
        this.cb = cb
        this.fontSize = fontSize
        applyFont()
        // Not laid out yet (no screen open): start at the default size; laying out resizes.
        main.postDelayed({ if (!ready && !destroyed) becomeReady() }, READY_FALLBACK_MS)
    }

    private fun becomeReady() {
        if (ready) return
        ready = true
        cb?.onReady(live.cols, live.rows)
        if (pending.isNotEmpty()) scheduleProcess()
    }

    // =====================================================================================
    // Output
    // =====================================================================================

    private val pending = ArrayDeque<ByteArray>()
    private var pendingOffset = 0
    private var scheduled = false
    private var scrolled = false
    private var lastModes = -1

    /**
     * Program output. Parsed in time slices (a few ms per frame) so a flood of output never
     * blocks the UI thread; while the view is off screen it is parsed on a short timer.
     */
    fun write(b: ByteArray) {
        if (b.isEmpty() || destroyed) return
        pending.add(b)
        if (ready && !scheduled) scheduleProcess()
    }

    private fun scheduleProcess() {
        scheduled = true
        if (isAttachedToWindow) postOnAnimation(processRunnable) else main.postDelayed(processRunnable, 16)
    }

    private val processRunnable = Runnable { process() }

    /**
     * Parse time per frame: half the display's frame time (8 ms at 60 Hz, 4 ms at 120 Hz), so the
     * frame still has time to draw. A fixed 8 ms took a whole 120 Hz frame and dropped frames
     * while output streamed in; the total throughput stays the same with more, shorter frames.
     */
    private fun frameBudgetMs(): Long {
        val hz = display?.refreshRate?.takeIf { it >= 30f } ?: 60f
        return (500f / hz).toLong().coerceIn(MIN_FRAME_BUDGET_MS, FRAME_BUDGET_MS)
    }

    private fun process() {
        scheduled = false
        if (destroyed) return
        val deadline = SystemClock.uptimeMillis() + if (isAttachedToWindow) frameBudgetMs() else OFFSCREEN_BUDGET_MS
        val ydispBefore = live.buffer.ydisp
        val altBefore = live.isAltBuffer
        var wrote = false
        while (pending.isNotEmpty()) {
            val chunk = pending.peekFirst()!!
            val n = min(PARSE_CHUNK, chunk.size - pendingOffset)
            try {
                live.write(chunk, pendingOffset, n)
            } catch (e: Throwable) {
                // Never let a parser bug take the app down: skip the chunk and carry on with the next bytes.
            }
            wrote = true
            pendingOffset += n
            if (pendingOffset >= chunk.size) { pending.pollFirst(); pendingOffset = 0 }
            if (SystemClock.uptimeMillis() >= deadline) break
        }
        if (wrote) afterWrite(ydispBefore, altBefore)
        if (pending.isNotEmpty()) scheduleProcess()
    }

    private fun afterWrite(ydispBefore: Int, altBefore: Boolean) {
        val modes = (if (live.applicationCursorKeys) 1 else 0) or (if (live.bracketedPasteMode) 2 else 0)
        if (modes != lastModes) {
            lastModes = modes
            cb?.onModes(live.applicationCursorKeys, live.bracketedPasteMode)
        }
        if (live.isAltBuffer != altBefore) { if (hist != null) leaveHistory() else clearSelectionInternal(report = true) }
        val copyMode = tmuxCopyModeShown()
        if (copyMode != lastCopyMode) { lastCopyMode = copyMode; cb?.onTmuxCopyMode(copyMode) }
        if (copyMode && hist != null) leaveHistory() // tmux's own copy mode (search) is on screen
        if (hist != null) {
            // The history view stays as it was fetched: new output shows when it is left.
            scrolled = false
            restartBlink()
            scheduleAnalyze()
            return
        }
        if (live.buffer.ydisp != ydispBefore || scrolled) {
            scrolled = false
            if (selection != null) checkSelectionMarkers()
            if (hasSelection()) reportSelection()
        }
        restartBlink()
        scheduleAnalyze()
        requestFrame()
    }

    private var lastCopyMode = false

    /**
     * tmux copy mode is on screen: tmux draws on the alternate screen and puts its scroll position
     * ("[12/345]", maybe followed by search results) at the right end of the pane's first row,
     * in its mode-style colors. Requiring the color keeps program output that happens to end
     * in "[3/10]" from counting.
     */
    internal fun tmuxCopyModeShown(): Boolean {
        if (!live.isAltBuffer) return false
        val line = live.buffer.lines[live.buffer.ydisp] ?: return false
        val cols = ArrayList<Int>()
        val m = TMUX_POSITION.find(line.translateToString(true, outColumns = cols)) ?: return false
        val col = cols[m.range.first]
        return line.getBg(col) and Attr.CM_MASK != Attr.CM_DEFAULT ||
            line.getFg(col) and Fg.INVERSE != 0
    }

    // Synchronized output (DECSET 2026): hold the frame until the program ends it, at most 1 s.
    private var syncTimeoutPosted = false
    private val syncTimeout = Runnable {
        syncTimeoutPosted = false
        if (live.synchronizedOutput) { live.synchronizedOutput = false; invalidate() }
    }

    private fun requestFrame() {
        if (live.synchronizedOutput && hist == null) {
            if (!syncTimeoutPosted) { syncTimeoutPosted = true; main.postDelayed(syncTimeout, SYNC_TIMEOUT_MS) }
            return
        }
        if (syncTimeoutPosted) { main.removeCallbacks(syncTimeout); syncTimeoutPosted = false }
        invalidate()
    }

    // ---------- analysis after output: approval prompt + table count ----------

    private var lastPrompt: ApprovalPrompt? = null
    private var promptReported = false
    private var lastBusy = false
    private var analyzePending = false
    private val analyzeRunnable = Runnable { analyze() }

    /**
     * Looks at the screen [ANALYZE_DELAY_MS] after the first output since the last look. Output
     * that keeps coming (a spinner redrawing every few dozen ms) doesn't push the look back, so
     * the prompt bar and busy state follow the screen while a program is working.
     */
    private fun scheduleAnalyze() {
        if (analyzePending) return
        analyzePending = true
        main.postDelayed(analyzeRunnable, ANALYZE_DELAY_MS)
    }

    private fun analyze() {
        analyzePending = false
        if (destroyed) return
        val buf = live.buffer
        val bottom = buf.ybase + live.rows
        val view = liveText.logicalLines(bottom - live.rows, bottom)
        val p = PanoText.findPrompt(view)?.let { ApprovalPrompt(it.q, it.opts, it.multi) }
        if (!promptReported || p != lastPrompt) {
            promptReported = true
            lastPrompt = p
            cb?.onPrompt(p)
        }
        val busy = PanoText.agentBusy(view)
        if (busy != lastBusy) { lastBusy = busy; cb?.onBusy(busy) }
    }

    // =====================================================================================
    // Size, font
    // =====================================================================================

    private fun applyFont() {
        textPaint.textSize = fontSize * density
        textPaint.typeface = regular
        measurePaint.textSize = textPaint.textSize
        cellW = textPaint.measureText("W")
        val fm = textPaint.fontMetrics
        cellH = ceil(fm.descent - fm.ascent)
        baseline = -fm.ascent + (cellH - (fm.descent - fm.ascent)) / 2
        glyphFits.clear()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        doFit()
    }

    private fun doFit() {
        if (width <= 0 || height <= 0) return
        val cols = max(10, floor((width - padX * 2) / cellW).toInt())
        val rows = max(4, floor((height - padY * 2) / cellH).toInt())
        if (cols != live.cols || rows != live.rows) {
            leaveHistory()
            clearSelectionInternal(report = true)
            live.resize(cols, rows)
            stopFling(); setOffset(0f)
            if (ready) cb?.onResize(live.cols, live.rows)
        }
        if (!ready) becomeReady()
        scheduleAnalyze()
        invalidate()
    }

    /** Dark or light colors (Settings → Theme); resets colors a program set. */
    fun setLightTheme(light: Boolean) {
        val s = if (light) dev.panoterm.term.vt.Theme.LIGHT else dev.panoterm.term.vt.Theme.DARK
        if (live.theme.scheme === s) return
        live.theme.use(s)
        hist?.term?.theme?.use(s)
        setBackgroundColor(0xFF000000.toInt() or live.theme.background)
        invalidate()
    }

    fun setFontSize(n: Int) {
        if (n == fontSize) return
        fontSize = n
        applyFont()
        doFit()
    }

    /** Height (px) of native bars drawn over the bottom of the terminal: the rows shift up above them. */
    fun setBottomInset(px: Int) {
        if (px == bottomInset) return
        bottomInset = px
        invalidate()
        if (hasSelection()) reportSelection()
    }

    /** Vertical shift (px) so the bottom rows stay visible above [bottomInset]. */
    private fun shiftY(): Float {
        val used = padY + term.rows * cellH + dp(2f)
        return max(0f, used - (height - bottomInset))
    }

    // Screen geometry (view px).
    private fun screenLeft() = padX
    private fun screenTop() = padY - shiftY()
    private fun cellLeft(col: Int) = screenLeft() + col * cellW

    // =====================================================================================
    // Drawing
    // =====================================================================================

    private val cell = CellData()
    private val runChars = CharArray(4096)
    private val path = Path()
    private val tmpRect = RectF()

    /**
     * The rows as last drawn. Recorded again only after [invalidate] (new output, scroll,
     * selection, size...); a cursor blink redraws just the cursor on top of it instead of every
     * cell of the screen twice a second.
     */
    private val rowsNode = android.graphics.RenderNode("terminal-rows")
    private var rowsDirty = true

    /** Everything that changes what the rows look like goes through here. */
    override fun invalidate() {
        rowsDirty = true
        super.invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val pinchScale = pinch?.let { if (abs(it.s - 1) > 0.08f) it.s else 1f } ?: 1f
        val top = screenTop() - offsetPx
        val left = screenLeft()
        if (canvas.isHardwareAccelerated && width > 0 && height > 0) {
            val node = rowsNode
            if (rowsDirty || !node.hasDisplayList() || node.width != width || node.height != height) {
                node.setPosition(0, 0, width, height)
                val rc = node.beginRecording(width, height)
                try { drawRows(rc, pinchScale, top, left) } finally { node.endRecording() }
                rowsDirty = false
            }
            canvas.drawRenderNode(node)
        } else {
            // Software canvas (tests, screenshots): draw everything each time.
            drawRows(canvas, pinchScale, top, left)
        }
        if (pinchScale != 1f) { canvas.save(); canvas.scale(pinchScale, pinchScale, 0f, 0f) }
        drawCursor(canvas, top, left)
        drawComposition(canvas, top, left)
        if (pinchScale != 1f) canvas.restore()
        drawHandles(canvas)
        if (caretVisible) {
            fillPaint.color = HANDLE_COLOR
            canvas.drawRect(caretX - dp(1f), caretY, caretX + dp(1f), caretY + cellH, fillPaint)
        }
    }

    /** Background and every visible row. */
    private fun drawRows(canvas: Canvas, pinchScale: Float, top: Float, left: Float) {
        val theme = term.theme
        canvas.drawColor(0xFF000000.toInt() or theme.background)
        if (pinchScale != 1f) { canvas.save(); canvas.scale(pinchScale, pinchScale, 0f, 0f) }
        val buf = term.buffer
        val firstVisibleCol = 0
        val lastVisibleCol = min(term.cols - 1, ceil((width / pinchScale - padX) / cellW).toInt())
        val extra = if (offsetPx != 0f) 1 else 0
        val startVr = if (offsetPx < 0) -1 else 0
        for (vr in startVr until term.rows + extra) {
            val y = buf.ydisp + vr
            val line = text.line(y) ?: continue
            val rowTop = top + vr * cellH
            if (rowTop > height || rowTop + cellH < 0) continue
            drawRow(canvas, line, y, rowTop, left, firstVisibleCol, lastVisibleCol)
        }
        if (pinchScale != 1f) canvas.restore()
    }

    private class CellColors { var fg = 0; var bg = 0; var drawBg = false }
    private val colors = CellColors()

    /**
     * Colors of a cell as xterm.js's WebGL renderer computes them (TextureAtlas,
     * RectangleRenderer, CellColorResolver): inverse swaps, bold uses the bright palette,
     * dim halves the opacity, selection blends #4D4D4D, search highlight is amber on black.
     */
    private fun resolveColors(fg: Int, bg: Int, selected: Boolean, highlighted: Boolean, out: CellColors) {
        val theme = term.theme
        val inverse = fg and Fg.INVERSE != 0
        val bold = fg and Fg.BOLD != 0
        var dim = bg and Bg.DIM != 0
        fun palette(v: Int, mode: Int, isFg: Boolean): Int = when (mode) {
            Attr.CM_P16, Attr.CM_P256 -> {
                var idx = v and 0xFF
                if (isFg && bold && idx < 8) idx += 8
                theme.ansi[idx]
            }
            Attr.CM_RGB -> v and 0xFFFFFF
            else -> -1
        }
        val fgMode = fg and Attr.CM_MASK
        val bgMode = bg and Attr.CM_MASK
        var fgC: Int
        var bgC: Int
        var drawBg: Boolean
        if (!inverse) {
            fgC = palette(fg, fgMode, true).let { if (it < 0) theme.foreground else it }
            bgC = palette(bg, bgMode, false).let { if (it < 0) theme.background else it }
            drawBg = bgMode != 0
        } else {
            // Swapped: the text takes the background color (bold brightens the palette index), the cell the foreground's.
            fgC = palette(bg, bgMode, true).let { if (it < 0) theme.background else it }
            bgC = palette(fg, fgMode, false).let { if (it < 0) theme.foreground else it }
            drawBg = true
        }
        // Palette colors only (a program's own RGB is left alone): text the palette leaves too
        // close to its cell, like tmux's black-on-green status line in the light theme, takes
        // the theme's foreground or background, whichever stands out more.
        if (drawBg && fgMode != Attr.CM_RGB && bgMode != Attr.CM_RGB) {
            fgC = readableOn(bgC, fgC, theme.foreground, theme.background)
        }
        if (selected) {
            val selC = theme.scheme.selection
            bgC = if (inverse || bgMode != 0) blend(bgC, selC, 0x80 / 255f) else selC
            drawBg = true
            dim = false
        }
        if (highlighted) {
            bgC = 0xFFB300; fgC = 0x000000; drawBg = true
        }
        out.fg = (if (dim) 0x80000000.toInt() else 0xFF000000.toInt()) or fgC
        out.bg = 0xFF000000.toInt() or bgC
        out.drawBg = drawBg
    }

    private fun blend(base: Int, over: Int, a: Float): Int {
        fun ch(s: Int) = (((base shr s) and 255) * (1 - a) + ((over shr s) and 255) * a).roundToInt() and 255
        return (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private fun drawRow(c: Canvas, line: dev.panoterm.term.vt.BufferLine, y: Int, rowTop: Float, left: Float, firstCol: Int, lastCol: Int) {
        val cols = min(term.cols, line.length)
        val light = max(1f, density.roundToInt().toFloat())
        // 1) backgrounds, merged into runs of one color
        var runStart = -1
        var runColor = 0
        fun flushBg(end: Int) {
            if (runStart >= 0) {
                fillPaint.color = runColor
                c.drawRect(floor(left + runStart * cellW), rowTop, ceil(left + end * cellW), rowTop + cellH, fillPaint)
            }
            runStart = -1
        }
        for (x in max(0, firstCol - 1)..min(cols - 1, lastCol + 1)) {
            line.loadCell(x, cell)
            resolveColors(cell.fg, cell.bg, isSelected(x, y), isHighlighted(x, y), colors)
            if (!colors.drawBg) { flushBg(x); continue }
            if (runStart >= 0 && colors.bg == runColor) continue
            flushBg(x)
            runStart = x; runColor = colors.bg
        }
        flushBg(min(cols, lastCol + 2))

        // 2) text and decorations
        var x = max(0, firstCol - 1)
        val end = min(cols - 1, lastCol + 1)
        val baseY = rowTop + baseline
        while (x <= end) {
            line.loadCell(x, cell)
            val w = cell.getWidth()
            if (w == 0) { x++; continue }
            val cp = if (cell.isCombined()) -1 else cell.content and Content.CODEPOINT_MASK
            resolveColors(cell.fg, cell.bg, isSelected(x, y), isHighlighted(x, y), colors)
            val fg = colors.fg
            val attrsFg = cell.fg
            val attrsBg = cell.bg
            val cx = left + x * cellW
            val invisible = attrsFg and Fg.INVISIBLE != 0
            if (!invisible && (cp > 0x20 || cp == -1)) {
                if (cp != -1 && BoxDrawing.handles(cp)) {
                    fillPaint.color = fg
                    BoxDrawing.draw(c, cp, cx, rowTop, cellW * w, cellH, light, fillPaint)
                } else {
                    // A run of simple glyphs with the same style is drawn in one call.
                    textPaint.color = fg
                    textPaint.typeface = if (attrsFg and Fg.BOLD != 0) bold else regular
                    textPaint.textSkewX = if (attrsBg and Bg.ITALIC != 0) -0.25f else 0f
                    val s = if (cp == -1) cell.combinedData else null
                    if (s == null && fits(cp, w)) {
                        var n = 0
                        var k = x
                        val style = attrsFg and STYLE_MASK_FG
                        val styleBg = attrsBg and STYLE_MASK_BG
                        while (k <= end && n < runChars.size - 2) {
                            line.loadCell(k, cell)
                            val kw = cell.getWidth()
                            if (kw == 0) { k++; continue }
                            if (cell.isCombined()) break
                            val kcp = cell.content and Content.CODEPOINT_MASK
                            if (k != x) {
                                if (kcp <= 0x20 || BoxDrawing.handles(kcp) || !fits(kcp, kw)) break
                                if (cell.fg and STYLE_MASK_FG != style || cell.bg and STYLE_MASK_BG != styleBg) break
                                resolveColors(cell.fg, cell.bg, isSelected(k, y), isHighlighted(k, y), colors)
                                if (colors.fg != fg) break
                            }
                            n += Character.toChars(kcp, runChars, n)
                            k += kw
                        }
                        c.drawText(runChars, 0, n, cx, baseY, textPaint)
                        drawDecorations(c, attrsFg, attrsBg, cell, line, x, k - x, cx, rowTop, fg)
                        x = k
                        continue
                    } else {
                        drawGlyph(c, s ?: String(Character.toChars(cp)), cx, baseY, w)
                    }
                }
            }
            line.loadCell(x, cell)
            drawDecorations(c, attrsFg, attrsBg, cell, line, x, w, cx, rowTop, fg)
            x += w
        }
    }

    /** Whether the font draws [cp] exactly [w] cells wide (else it is drawn on its own, scaled to fit). */
    private fun fits(cp: Int, w: Int): Boolean {
        if (cp in 0x21..0x7E) return true
        val key = (cp shl 2) or w
        val known = glyphFits.get(key)
        if (known != 0) return known == FITS_YES
        val s = String(Character.toChars(cp))
        val fit = measurePaint.hasGlyph(s) && abs(measurePaint.measureText(s) - w * cellW) < 0.5f
        glyphFits.put(key, if (fit) FITS_YES else FITS_NO)
        return fit
    }

    private fun drawGlyph(c: Canvas, s: String, x: Float, baseY: Float, w: Int) {
        val target = w * cellW
        val m = textPaint.measureText(s)
        if (m <= target + 0.5f || m <= 0f) {
            c.drawText(s, x + (target - m) / 2, baseY, textPaint)
        } else {
            c.withScale(target / m, 1f, x, baseY) { drawText(s, x, baseY, textPaint) }
        }
    }

    private fun drawDecorations(c: Canvas, fg: Int, bg: Int, cellData: CellData, line: dev.panoterm.term.vt.BufferLine, x: Int, cells: Int, cx: Float, rowTop: Float, color: Int) {
        val underline = run {
            val ext = if (bg and Bg.HAS_EXTENDED != 0) line.getExtended(x) else null
            if (ext != null && ext.underlineStyle != dev.panoterm.term.vt.Underline.NONE) ext.underlineStyle
            else if (fg and Fg.UNDERLINE != 0) dev.panoterm.term.vt.Underline.SINGLE else 0
        }
        val strike = fg and Fg.STRIKETHROUGH != 0
        val over = bg and Bg.OVERLINE != 0
        if (underline == 0 && !strike && !over) return
        val t = max(1f, density.roundToInt().toFloat())
        val w = cells * cellW
        linePaint.color = color
        linePaint.strokeWidth = t
        if (underline != 0) {
            val ext = if (bg and Bg.HAS_EXTENDED != 0) line.getExtended(x) else null
            val uc = ext?.underlineColor ?: 0
            if (uc and Attr.CM_MASK != 0) {
                linePaint.color = (color and 0xFF000000.toInt()) or when (uc and Attr.CM_MASK) {
                    Attr.CM_RGB -> uc and 0xFFFFFF
                    else -> term.theme.ansi[uc and 0xFF]
                }
            }
            val uy = rowTop + cellH - t * 1.5f
            when (underline) {
                dev.panoterm.term.vt.Underline.DOUBLE -> { c.drawLine(cx, uy, cx + w, uy, linePaint); c.drawLine(cx, uy - t * 2, cx + w, uy - t * 2, linePaint) }
                dev.panoterm.term.vt.Underline.CURLY -> {
                    path.reset()
                    val amp = t * 1.2f
                    var px = cx
                    path.moveTo(px, uy)
                    val step = max(2f, cellW / 2)
                    var up = true
                    while (px < cx + w) {
                        path.quadTo(px + step / 2, uy + if (up) -amp else amp, px + step, uy)
                        px += step; up = !up
                    }
                    linePaint.style = Paint.Style.STROKE
                    c.drawPath(path, linePaint)
                }
                dev.panoterm.term.vt.Underline.DOTTED -> { var px = cx; while (px < cx + w) { c.drawRect(px, uy - t / 2, px + t, uy + t / 2, linePaint); px += t * 2 } }
                dev.panoterm.term.vt.Underline.DASHED -> { var px = cx; val d = max(2f, cellW / 2); while (px < cx + w) { c.drawLine(px, uy, min(px + d * 0.6f, cx + w), uy, linePaint); px += d } }
                else -> c.drawLine(cx, uy, cx + w, uy, linePaint)
            }
            linePaint.color = color
        }
        if (strike) { val sy = rowTop + cellH / 2; c.drawLine(cx, sy, cx + w, sy, linePaint) }
        if (over) c.drawLine(cx, rowTop + t / 2, cx + w, rowTop + t / 2, linePaint)
    }

    private fun drawCursor(c: Canvas, top: Float, left: Float) {
        if (hist != null) return
        val buf = term.buffer
        if (term.isCursorHidden || composing.isNotEmpty()) return
        val vr = buf.ybase + buf.y - buf.ydisp
        if (vr < 0 || vr >= term.rows) return
        val style = term.cursorStyle ?: "block"
        val blinking = term.cursorBlink ?: term.cursorBlinkOption
        if (focusedTerm && blinking && !blinkOn) return
        val line = text.line(buf.ybase + buf.y) ?: return
        val x = min(buf.x, term.cols - 1)
        line.loadCell(x, cell)
        val w = max(1, cell.getWidth())
        val cx = left + x * cellW
        val cy = top + vr * cellH
        val color = 0xFF000000.toInt() or term.theme.cursor
        fillPaint.color = color
        val t = max(1f, density.roundToInt().toFloat())
        if (!focusedTerm) {
            linePaint.color = color; linePaint.style = Paint.Style.STROKE; linePaint.strokeWidth = t
            c.drawRect(cx + t / 2, cy + t / 2, cx + w * cellW - t / 2, cy + cellH - t / 2, linePaint)
            linePaint.style = Paint.Style.FILL_AND_STROKE
            return
        }
        when (style) {
            "underline" -> c.drawRect(cx, cy + cellH - t * 2, cx + w * cellW, cy + cellH, fillPaint)
            "bar" -> c.drawRect(cx, cy, cx + t * 2, cy + cellH, fillPaint)
            else -> {
                c.drawRect(cx, cy, cx + w * cellW, cy + cellH, fillPaint)
                val cp = cell.content and Content.CODEPOINT_MASK
                if (cell.isCombined() || cp > 0x20) {
                    textPaint.color = 0xFF000000.toInt() or term.theme.background
                    textPaint.typeface = if (cell.fg and Fg.BOLD != 0) bold else regular
                    textPaint.textSkewX = 0f
                    if (!cell.isCombined() && BoxDrawing.handles(cp)) {
                        fillPaint.color = textPaint.color
                        BoxDrawing.draw(c, cp, cx, cy, w * cellW, cellH, t, fillPaint)
                    } else drawGlyph(c, cell.getChars(), cx, cy + baseline, w)
                }
            }
        }
    }

    /** Only the cursor changed: the recorded rows stay as they are. */
    private fun invalidateCursor() = super.invalidate()

    private fun restartBlink() {
        main.removeCallbacks(blink)
        blinkOn = true
        if (focusedTerm && isAttachedToWindow) main.postDelayed(blink, BLINK_MS)
    }

    /** Whether the terminal is the one the user is looking at: cursor style and focus reports. */
    fun setTermFocused(f: Boolean) {
        if (focusedTerm == f) return
        focusedTerm = f
        live.setFocus(f)
        restartBlink()
        invalidate()
    }

    // ---------- IME composition shown at the cursor ----------

    /** Text being composed by the keyboard, drawn at the cursor ("" hides it). */
    fun setComposition(t: String) {
        if (t == composing) return
        composing = t
        invalidate()
    }

    private fun drawComposition(c: Canvas, top: Float, left: Float) {
        if (composing.isEmpty() || hist != null) return
        val buf = term.buffer
        val vr = buf.ybase + buf.y - buf.ydisp
        if (vr < 0 || vr >= term.rows) return
        val cx = left + buf.x * cellW
        val cy = top + vr * cellH
        val w = Terminal.stringWidth(composing).coerceAtLeast(1) * cellW
        fillPaint.color = 0xFF000000.toInt() or term.theme.background
        c.drawRect(cx, cy, cx + w, cy + cellH, fillPaint)
        textPaint.color = 0xFF000000.toInt() or term.theme.foreground; textPaint.typeface = regular; textPaint.textSkewX = 0f
        c.drawText(composing, cx, cy + baseline, textPaint)
        linePaint.color = 0xFF80CBC4.toInt(); linePaint.strokeWidth = max(1f, density)
        c.drawLine(cx, cy + cellH - density, cx + w, cy + cellH - density, linePaint)
    }

    // =====================================================================================
    // Scrolling
    // =====================================================================================

    private fun setOffset(px0: Float) {
        var px = px0
        val buf = term.buffer
        if (term.isAltBuffer) px = 0f
        else if ((px < 0 && buf.ydisp <= 0) || (px > 0 && buf.ydisp >= buf.ybase)) px = 0f
        if (px == offsetPx) return
        offsetPx = px
        invalidate()
        if (hasSelection()) placeHandlesAndExclusion()
    }

    private var wheelCol = 0
    private var wheelRow = 0

    /**
     * Scroll by [n] lines (+ = towards newer output): the scrollback, or the program's own (mouse wheel).
     * A finger ([touch]) sends a wheel event a line. In tmux copy mode a plain wheel event moves
     * 5 lines, so there the finger sends Alt+wheel instead, which the tmux session binds to one
     * line ([TermSession.tmuxCommand]): the history follows the finger line by line. A hardware
     * wheel keeps plain events, one a notch, as desktop terminals send them.
     */
    internal fun scrollBy(n: Int, touch: Boolean = true) {
        if (n == 0) return
        if (!term.isAltBuffer) {
            term.scrollLines(n)
            afterViewScroll()
            return
        }
        if (touch && historyTakes(n)) return
        wheel(n, touch)
    }

    /** The program's own scrolling: wheel events (see [scrollBy]). */
    private fun wheel(n: Int, touch: Boolean) {
        if (!term.mouseEventsActive) return
        val alt = touch && tmuxCopyModeShown()
        repeat(min(abs(n), if (alt) 30 else 10)) {
            term.mouse(Terminal.MouseEvent(wheelCol, wheelRow, 0, 0, Terminal.MOUSE_WHEEL, if (n > 0) Terminal.MOUSE_DOWN else Terminal.MOUSE_UP, alt = alt))
        }
    }

    private var wheelAcc = 0f

    /**
     * Mouse wheel and touchpad scroll (hardware mouse), as desktop terminals do it:
     * - normal screen: the scrollback moves [WHEEL_LINES] lines a notch;
     * - alternate screen, mouse mode on (tmux "mouse on", vim): one wheel event a notch;
     * - alternate screen, no mouse mode (less, man, git log): [WHEEL_LINES] ↑/↓ keys a notch, as
     *   xterm's alternateScroll, VTE and WezTerm send, since that screen has no scrollback.
     * No momentum: a notch moves a set amount (touchpad momentum comes from the system).
     */
    override fun onGenericMotionEvent(e: MotionEvent): Boolean {
        if (e.actionMasked != MotionEvent.ACTION_SCROLL || !e.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) return super.onGenericMotionEvent(e)
        val v = e.getAxisValue(MotionEvent.AXIS_VSCROLL)
        if (v != 0f) {
            stopFling(); setOffset(0f)
            val (col, _, vr) = cellAt(e.x, e.y)
            wheelCol = col; wheelRow = vr
            val mouse = term.isAltBuffer && term.mouseEventsActive
            val d = -v * (if (mouse) 1 else WHEEL_LINES)
            if (wheelAcc * d < 0) wheelAcc = 0f // turned around: drop the other way's leftover
            wheelAcc += d
            val n = wheelAcc.toInt()
            if (n != 0) {
                wheelAcc -= n
                if (term.isAltBuffer && !mouse) {
                    val key = "\u001b" + (if (term.applicationCursorKeys) "O" else "[") + (if (n > 0) "B" else "A")
                    cb?.onTermData(key.repeat(abs(n)).toByteArray())
                } else scrollBy(n, touch = false)
            }
        }
        return true
    }

    private fun afterViewScroll() {
        scrolled = false
        if (hasSelection()) reportSelection()
        scheduleAnalyze()
        invalidate()
        if (hist != null) { leaveHistoryAtBottom(); fetchOlder() }
    }

    private var flingV = 0f
    private var flingAcc = 0f
    private var flingLast = 0L
    private var flinging = false
    private val flingStep = object : Runnable {
        override fun run() {
            if (!flinging) return
            val now = SystemClock.uptimeMillis()
            val dt = min(32f, (now - flingLast).toFloat())
            flingLast = now
            flingAcc += flingV * dt
            val lines = (flingAcc / cellH).toInt()
            if (lines != 0) { scrollBy(lines); flingAcc -= lines * cellH }
            flingV *= 0.95f.pow(dt / 16f)
            if (abs(flingV) > dp(0.03f)) { setOffset(flingAcc); postOnAnimation(this) }
            else { setOffset(0f); flinging = false; leaveHistoryAtBottom() }
        }
    }

    private fun startFling(v: Float, acc0: Float) {
        stopFling()
        flingV = v; flingAcc = acc0; flingLast = SystemClock.uptimeMillis(); flinging = true
        postOnAnimation(flingStep)
    }

    private fun stopFling() { flinging = false; removeCallbacks(flingStep) }

    // =====================================================================================
    // Selection
    // =====================================================================================

    /**
     * A selection: from ([sCol], start row) to ([eCol] exclusive, end row), rows held by markers
     * so they follow the text when old output is trimmed. [all]: everything (select all).
     */
    private class Selection(var sCol: Int, var sRow: Marker?, var eCol: Int, var eRow: Marker?, var all: Boolean = false, var sAbs: Int = 0, var eAbs: Int = 0)

    private var selection: Selection? = null
    // While a long-press drag extends the selection: a, b = anchor word cells (inclusive), p = pressed.
    private class Drag(var a: PanoText.Cell, var b: PanoText.Cell, var p: PanoText.Cell, val input: Boolean)
    private var sel: Drag? = null
    private class Smart(val p: PanoText.Cell?, val kind: String, val level: String, val text: String?)
    private var smart: Smart? = null

    private fun hasSelection() = selection != null

    private fun selRows(): IntArray? {
        val s = selection ?: return null
        if (s.all) return intArrayOf(0, term.buffer.ybase + term.rows - 1)
        val a = s.sRow?.line ?: s.sAbs
        val b = s.eRow?.line ?: s.eAbs
        return intArrayOf(a, b)
    }

    /** Final start / end (end exclusive) as xterm's SelectionModel gives them. */
    private fun selPos(): IntArray? {
        val s = selection ?: return null
        if (s.all) return intArrayOf(0, 0, term.cols, term.buffer.ybase + term.rows - 1)
        val r = selRows() ?: return null
        if (r[0] < 0 || r[1] < 0) return null
        return intArrayOf(s.sCol, r[0], s.eCol, r[1])
    }

    private fun isSelected(x: Int, y: Int): Boolean {
        val p = selPos() ?: return false
        val (sc, sr, ec, er) = p.toList()
        if (y < sr || y > er) return false
        if (sr == er) return x in sc until ec
        if (y == sr) return x >= sc
        if (y == er) return x < ec
        return true
    }

    private fun newMarker(row: Int): Marker? = if (row in 0 until term.buffer.lines.length) term.buffer.addMarker(row) else null

    /** xterm's select(col, row, length) with the selection ending [length] cells later (wrapping rows). */
    private fun selectRange(s: PanoText.Cell, e: PanoText.Cell) {
        val length = (e.row - s.row) * term.cols + (e.col - s.col) + 1
        val startPlusLength = s.col + length
        val (ec, er) = if (startPlusLength > term.cols) {
            if (startPlusLength % term.cols == 0) term.cols to s.row + startPlusLength / term.cols - 1
            else startPlusLength % term.cols to s.row + startPlusLength / term.cols
        } else startPlusLength to s.row
        setSelection(s.col, s.row, ec, er)
    }

    private fun setSelection(sc: Int, sr: Int, ec: Int, er: Int) {
        disposeSelectionMarkers()
        selection = Selection(sc, newMarker(sr), ec, newMarker(er), sAbs = sr, eAbs = er)
        reportSelection()
        invalidate()
    }

    private fun selectLines(start0: Int, end0: Int) {
        val start = max(start0, 0)
        val end = min(end0, term.buffer.lines.length - 1)
        setSelection(0, start, term.cols, end)
    }

    private fun disposeSelectionMarkers() {
        selection?.let { it.sRow?.dispose(); it.eRow?.dispose() }
    }

    private fun checkSelectionMarkers() {
        val s = selection ?: return
        if (s.all) return
        if (s.sRow?.isDisposed == true || s.eRow?.isDisposed == true) clearSelectionInternal(report = true)
    }

    private fun clearSelectionInternal(report: Boolean) {
        if (selection == null && smart == null) return
        disposeSelectionMarkers()
        selection = null
        smart = null
        if (report) reportSelection()
        invalidate()
        leaveHistoryAtBottom()
    }

    /** The selection's first and last cell (inclusive), or null. */
    private fun selEnds(): Pair<PanoText.Cell, PanoText.Cell>? {
        val p = selPos() ?: return null
        var ex = p[2] - 1
        var ey = p[3]
        if (ex < 0) { ey--; ex = term.cols - 1 }
        if (ey < p[1]) return null
        return PanoText.Cell(p[1], p[0]) to PanoText.Cell(ey, min(ex, term.cols - 1))
    }

    private fun rawSelectionText(): String {
        val p = selPos() ?: return ""
        return text.selectionText(p[0], p[1], p[2], p[3])
    }

    fun selectionText(cb: (String) -> Unit) {
        val sm = smart
        if (sm?.text != null && hasSelection()) return cb(sm.text)
        val t = rawSelectionText()
        cb(if (sm != null && sm.level == "all") t.trimEnd { PanoText.isJsSpace(it) } else t)
    }

    fun selectAllText() {
        smart = Smart(smart?.p, "", "all", null)
        disposeSelectionMarkers()
        selection = Selection(0, null, term.cols, null, all = true)
        reportSelection()
        invalidate()
    }

    fun clearSelectionText() { clearSelectionInternal(report = true) }

    private fun before(a: PanoText.Cell, b: PanoText.Cell) = a.row < b.row || (a.row == b.row && a.col < b.col)

    private fun wordAt(p: PanoText.Cell): Pair<PanoText.Cell, PanoText.Cell> {
        val line = text.line(p.row)
        if (line == null || !text.isWordCell(line, p.col)) return p to p
        var s = p.col
        var e = p.col
        while (s > 0 && text.isWordCell(line, s - 1)) s--
        while (e < term.cols - 1 && text.isWordCell(line, e + 1)) e++
        return PanoText.Cell(p.row, s) to PanoText.Cell(p.row, e)
    }

    private fun rowsWindow(row: Int, above: Int, below: Int): Pair<Int, List<String>> {
        val from = max(0, row - above)
        val to = min(text.length, row + below + 1)
        return from to (from until to).map { text.rowText(it) }
    }

    /** Claude Code's input box around [row] with something typed in it (the dim hint doesn't count). */
    private fun inputBoxAt(row: Int): PanoText.RowRange? {
        val (from, rows) = rowsWindow(row, 64, 64)
        val r = PanoText.claudeInput(rows, row - from, term.cols) ?: return null
        val line = text.line(from + r.start)
        if (line != null) {
            var seenMark = false
            for (x in 0 until term.cols) {
                line.loadCell(x, cell)
                val ch = cell.getChars()
                if (!seenMark) { if (ch == "❯" || ch == ">") seenMark = true; continue }
                if (PanoText.jsTrim(ch).isNotEmpty()) { if (cell.bg and Bg.DIM != 0) return null; break }
            }
        }
        return PanoText.RowRange(from + r.start, from + r.end, r.text)
    }

    private fun blockAt(row: Int): PanoText.RowRange? {
        val (from, rows) = rowsWindow(row, 1500, 500)
        val r = PanoText.claudeBlock(rows, row - from, term.cols) ?: return null
        return PanoText.RowRange(from + r.start, from + r.end, r.text)
    }

    private fun flowAt(paragraph: Boolean, p: PanoText.Cell): PanoText.Span? {
        val (from, rows) = rowsWindow(p.row, 400, 400)
        val wrapped = rows.indices.map { text.isWrapped(from + it) }
        val r = if (paragraph) PanoText.paragraphAt(rows, p.row - from, term.cols, wrapped)
        else PanoText.sentenceAt(rows, p.row - from, p.col, term.cols, wrapped)
        return r?.let { PanoText.Span(PanoText.Cell(it.s.row + from, it.s.col), PanoText.Cell(it.e.row + from, it.e.col), it.text) }
    }

    private class Next(val level: String, val s: PanoText.Cell?, val e: PanoText.Cell?, val text: String?)
    private var nextCacheKey = ""
    private var nextCacheVal: Next? = null

    private fun nextSelection(): Next? {
        val sm = smart ?: return null
        if (!hasSelection() || sm.kind == "input" || sm.level == "all") return null
        val pos = selPos() ?: return null
        val key = listOf(pos[0], pos[1], pos[2], pos[3], sm.level, text.length).joinToString(",")
        if (nextCacheKey != key) { nextCacheKey = key; nextCacheVal = computeNext() }
        return nextCacheVal
    }

    private fun squash(s: String) = s.filterNot { PanoText.isJsSpace(it) }

    private fun computeNext(): Next {
        val sm = smart!!
        val ends = selEnds()
        val cur = squash(sm.text ?: rawSelectionText())
        val from = LEVELS.indexOf(sm.level) // custom → -1: every step is a candidate
        val p = sm.p
        if (p != null && ends != null) {
            val cands = ArrayList<Pair<String, () -> PanoText.Span?>>()
            if (from < 1) cands.add("sentence" to { flowAt(false, p) })
            if (from < 2) cands.add("paragraph" to { flowAt(true, p) })
            if (from < 3) cands.add("block" to {
                blockAt(p.row)?.let { b -> PanoText.Span(PanoText.Cell(b.start, 0), PanoText.Cell(b.end, term.cols - 1), b.text) }
            })
            for ((level, f) in cands) {
                val r = f() ?: continue
                if (!before(ends.first, r.s) && !before(r.e, ends.second) && squash(r.text) != cur) return Next(level, r.s, r.e, r.text)
            }
        }
        return Next("all", null, null, null)
    }

    fun expandSelection() {
        val n = nextSelection() ?: return
        if (n.level == "all") { selectAllText(); return }
        smart = Smart(smart?.p, if (n.level == "block") "block" else "", n.level, n.text)
        if (n.level == "block") selectLines(n.s!!.row, n.e!!.row) else selectRange(n.s!!, n.e!!)
    }

    /** Selection state for the native copy/paste toolbar. */
    private fun reportSelection() {
        val p = selPos()
        if (p == null) {
            smart = null
            placeHandlesAndExclusion()
            cb?.onSelection(false, false, null, "", "")
            return
        }
        val vy = term.buffer.ydisp
        fun clamp(y: Int) = max(0, min(term.rows - 1, y - vy))
        val top = clamp(p[1]); val bottom = clamp(p[3])
        val oneLine = p[1] == p[3]
        val dragging = sel != null || handleDrag != null
        val next = if (dragging) null else nextSelection()
        placeHandlesAndExclusion()
        val l = screenLeft() + (if (oneLine) p[0] else 0) * cellW
        val r = screenLeft() + (if (oneLine) p[2] else term.cols) * cellW
        val t = screenTop() + top * cellH
        val b = screenTop() + (bottom + 1) * cellH + dp(22f)
        cb?.onSelection(true, dragging, Rect(l.toInt(), t.toInt(), r.toInt(), b.toInt()), smart?.kind ?: "", next?.level ?: "")
    }

    // ---------- handles (Android text-field style teardrops) and the loupe ----------

    private val handleRects = ArrayList<Rect>()
    private class HandleSpot(val x: Float, val y: Float, val flip: Boolean, val start: Boolean)
    private val handles = ArrayList<HandleSpot>()
    private var caretVisible = false
    private var caretX = 0f
    private var caretY = 0f
    private var magnifier: Magnifier? = null

    private fun placeHandlesAndExclusion() {
        handles.clear()
        val rects = ArrayList<Rect>()
        val ends = if (sel != null || pinch != null) null else selEnds()
        if (ends != null) {
            val vy = term.buffer.ydisp
            val xs = cellLeft(ends.first.col)
            val xe = cellLeft(ends.second.col + 1)
            fun put(row: Int, x: Float, flip: Boolean, start: Boolean) {
                val vr = row - vy
                if (vr < 0 || vr >= term.rows || x < -1 || x > width + 1) return
                val y = screenTop() - offsetPx + (vr + 1) * cellH
                handles.add(HandleSpot(x, y, flip, start))
                rects.add(Rect((x - dp(26f)).roundToInt(), (y - dp(4f)).roundToInt(), (x + dp(26f)).roundToInt(), (y + dp(48f)).roundToInt()))
            }
            put(ends.first.row, xs, xs - dp(24f) < 0, true)
            put(ends.second.row, xe, xe + dp(24f) > width, false)
        }
        if (rects != handleRects) {
            handleRects.clear(); handleRects.addAll(rects)
            if (!destroyed) systemGestureExclusionRects = rects
        }
        invalidate()
    }

    private fun drawHandles(c: Canvas) {
        fillPaint.color = HANDLE_COLOR
        val r = dp(10f)
        for (h in handles) {
            // Teardrop: a circle below the point with the corner next to the point squared off.
            val pointsLeft = h.start != h.flip
            val cx = if (pointsLeft) h.x - r else h.x + r
            c.drawCircle(cx, h.y + r, r, fillPaint)
            if (pointsLeft) c.drawRect(cx, h.y, cx + r, h.y + r, fillPaint) else c.drawRect(cx - r, h.y, cx, h.y + r, fillPaint)
        }
    }

    private fun showMagnifier(x: Float, y: Float) {
        if (destroyed || !isAttachedToWindow) return
        val m = magnifier ?: Magnifier.Builder(this)
            .setSize(dp(240f).toInt(), dp(64f).toInt())
            .setInitialZoom(2f)
            .setCornerRadius(dp(12f))
            .setDefaultSourceToMagnifierOffset(0, -dp(56f).toInt())
            .build().also { magnifier = it }
        m.show(x, y)
    }

    /** The moved end is cell [p]'s left edge, or its right edge ([right]): caret there, loupe on it. */
    private fun magnifyAt(p: PanoText.Cell, right: Boolean) {
        val x = cellLeft(p.col + if (right) 1 else 0)
        val y = screenTop() - offsetPx + (p.row - term.buffer.ydisp) * cellH
        caretX = x; caretY = y; caretVisible = true
        invalidate()
        showMagnifier(x, y + cellH / 2)
    }

    private fun endMagnify() {
        caretVisible = false
        magnifier?.dismiss()
        invalidate()
    }

    // =====================================================================================
    // Beyond one screen in tmux: the pane's history, or the drag handed to the program
    // =====================================================================================

    /**
     * The tmux pane's history shown in place of the live screen ([TmuxHistory]). [lines] are the
     * captured lines (oldest first), reaching [depth] rows into tmux's history; [pad] blank rows
     * stand for what is below the pane (the status line), so the bottom rows line up with the screen.
     */
    private class History(
        val lines: List<String>, val depth: Int, val pad: Int, val exhausted: Boolean,
        val term: Terminal, val text: TermText, var fetching: Boolean = false,
    )

    /** Pane state from the last query, and when it came ([SystemClock.uptimeMillis]). */
    private var pane: TmuxHistory.Pane? = null
    private var paneAt = 0L
    private var paneQuery = false
    private var histQuery = false
    /** Lines the finger scrolled while the history was on its way (negative = older). */
    private var pendingScroll = 0
    /** The history was asked for by a selection reaching the top: it carries over. */
    private var carrySelection = false

    private fun paneFresh() = pane != null && SystemClock.uptimeMillis() - paneAt < PANE_FRESH_MS

    private fun tmuxOnScreen(): String? =
        if (live.isAltBuffer && !tmuxCopyModeShown()) cb?.tmuxSession() else null

    /** Asks the pane's state ahead of a drag that may reach the edge. */
    private fun probePane() {
        if (hist != null || paneQuery || paneFresh()) return
        val name = tmuxOnScreen() ?: return
        paneQuery = true
        cb?.runQuiet(TmuxHistory.command(name), QUERY_MS) { out ->
            paneQuery = false
            TmuxHistory.parse(out, captured = false)?.let { pane = it.pane; paneAt = SystemClock.uptimeMillis() }
        }
    }

    /** A finger scroll of [n] lines on tmux's screen: true when it goes to the history view. */
    private fun historyTakes(n: Int): Boolean {
        if (hist != null) return false
        if (histQuery) { pendingScroll += n; return true }
        if (n > 0) return false
        val p = pane
        if (p != null && paneFresh() && !p.historyView) return false
        if (tmuxOnScreen() == null) return false
        pendingScroll = n
        fetchHistory(carry = false)
        return true
    }

    private fun fetchHistory(carry: Boolean) {
        val name = tmuxOnScreen() ?: return
        histQuery = true
        carrySelection = carry
        cb?.runQuiet(TmuxHistory.command(name, -TmuxHistory.PAGE), HISTORY_MS) { out -> historyCame(TmuxHistory.parse(out, captured = true)) }
    }

    private fun historyCame(cap: TmuxHistory.Capture?) {
        histQuery = false
        val scroll = pendingScroll; pendingScroll = 0
        val carry = carrySelection; carrySelection = false
        if (destroyed) return
        if (cap != null) { pane = cap.pane; paneAt = SystemClock.uptimeMillis() }
        val dragging = sel != null || handleDrag != null
        val lines = cap?.lines
        if (cap != null && lines != null && cap.pane.historyView && hist == null && live.isAltBuffer &&
            (scroll < 0 || (carry && dragging))) {
            enterHistory(cap.pane, lines, scroll, carry)
        } else if (carry && dragging && cap != null && cap.pane.handsOver) {
            startHandoff()
        } else if (scroll != 0 && hist == null) {
            wheel(scroll, touch = true)
        }
    }

    private fun buildHistory(lines: List<String>, pad: Int): Terminal {
        val t = Terminal(live.cols, live.rows, HISTORY_SCROLLBACK)
        t.theme.use(live.theme.scheme)
        val sb = StringBuilder()
        for ((i, l) in lines.withIndex()) { if (i > 0) sb.append("\r\n"); sb.append(l) }
        repeat(pad) { sb.append("\r\n") }
        t.write(sb.toString())
        return t
    }

    private fun enterHistory(p: TmuxHistory.Pane, lines: List<String>, scroll: Int, carry: Boolean) {
        val pad = max(0, live.rows - p.top - p.height)
        val t = buildHistory(lines, pad)
        val h = History(lines, min(TmuxHistory.PAGE, p.historySize), pad, p.historySize <= TmuxHistory.PAGE, t, TermText(t))
        stopFling(); offsetPx = 0f
        // The screen's rows are the history's last rows: a selection on them carries over
        // when the pane spans the whole width (a split pane is re-wrapped to the full width).
        switchTo(h, if (carry && p.width == live.cols && p.left == 0) t.buffer.ybase else null)
        if (scroll != 0) t.scrollLines(scroll)
        if (carry) t.scrollLines(-1)
        afterViewScroll()
    }

    /**
     * Shows [h] (null: the live screen), moving the selection and a drag in progress [delta]
     * rows down, or dropping them when [delta] is null.
     */
    private fun switchTo(h: History?, delta: Int?) {
        val pos = selPos()
        val all = selection?.all == true
        disposeSelectionMarkers()
        selection = null
        hist = h
        nextCacheKey = ""
        if (pos != null && delta != null) {
            fun mv(c: PanoText.Cell) = PanoText.Cell(c.row + delta, c.col)
            selection = if (all) Selection(0, null, term.cols, null, all = true)
            else Selection(pos[0], newMarker(pos[1] + delta), pos[2], newMarker(pos[3] + delta), sAbs = pos[1] + delta, eAbs = pos[3] + delta)
            sel?.let { it.a = mv(it.a); it.b = mv(it.b); it.p = mv(it.p) }
            handleDrag?.let { it.fixed = mv(it.fixed) }
            smart = smart?.let { Smart(it.p?.let(::mv), it.kind, it.level, it.text) }
        } else {
            smart = null
            if (sel != null || handleDrag != null) {
                sel = null; handleDrag = null
                main.removeCallbacks(edgeTimer)
                endMagnify()
            }
        }
        reportSelection()
        invalidate()
    }

    /** Back to the live screen (typing, a resize, tmux leaving the screen). */
    fun leaveHistory() {
        if (hist == null) return
        stopFling()
        offsetPx = 0f
        switchTo(null, null)
        afterViewScroll()
    }

    /** Leaves the history once it is scrolled back to the bottom with nothing selected. */
    private fun leaveHistoryAtBottom() {
        val h = hist ?: return
        val b = h.term.buffer
        if (b.ydisp < b.ybase || offsetPx < 0f || selection != null || sel != null || handleDrag != null) return
        if (pan != null || flinging) return
        leaveHistory()
    }

    /** Fetches the next older page once the view nears the top of what it has. */
    private fun fetchOlder() {
        val h = hist ?: return
        if (h.exhausted || h.fetching || h.term.buffer.ydisp > term.rows * 2) return
        val name = cb?.tmuxSession() ?: return
        h.fetching = true
        val start = -(h.depth + TmuxHistory.PAGE)
        val end = -h.depth + TmuxHistory.OVERLAP - 1
        cb?.runQuiet(TmuxHistory.command(name, start, end), HISTORY_MS) { out -> olderCame(h, TmuxHistory.parse(out, captured = true)) }
    }

    private fun olderCame(h: History, cap: TmuxHistory.Capture?) {
        h.fetching = false
        if (hist !== h || destroyed) return
        val page = cap?.lines ?: return // failed: the next scroll near the top asks again
        val merged = TmuxHistory.mergeOlder(h.lines, page)
        if (merged == null) {
            hist = History(h.lines, h.depth, h.pad, true, h.term, h.text)
            return
        }
        val depth = h.depth + TmuxHistory.PAGE
        val t = buildHistory(merged, h.pad)
        val nh = History(merged, depth, h.pad, depth >= cap.pane.historySize || merged.size >= TmuxHistory.MAX_LINES, t, TermText(t))
        // Rows keep their distance from the bottom: everything moves down by the rows added on top.
        val fromBottom = h.term.buffer.ybase - h.term.buffer.ydisp
        val delta = t.buffer.ybase - h.term.buffer.ybase
        switchTo(nh, delta)
        t.scrollToLine(max(0, t.buffer.ybase - fromBottom))
        afterViewScroll()
    }

    /**
     * A drag reached the top ([dir] -1) or bottom (1) of tmux's screen: the history view takes
     * over for a pane that has one, a program that takes the mouse gets the drag.
     */
    private fun liveEdge(dir: Int) {
        if (hist != null || handoff != null || tmuxOnScreen() == null) return
        val p = pane
        if (p != null && paneFresh()) {
            if (p.handsOver) { startHandoff(); return }
            if (dir < 0 && p.historyView && !histQuery) fetchHistory(carry = true)
            return
        }
        if (dir < 0) { if (!histQuery) fetchHistory(carry = true) } else probePane()
    }

    // ---------- the drag handed to the program (Claude Code fullscreen) ----------

    /** [before]: the newest tmux buffer when the drag was handed over. */
    private class Handoff(val before: String, var col: Int, var vr: Int)
    private var handoff: Handoff? = null

    /** The cell under the finger of the drag in progress, and the selection's other end. */
    private fun dragEnds(): Pair<PanoText.Cell, PanoText.Cell>? {
        handleDrag?.let { d ->
            val (col, row, _) = cellAt(d.x - d.dx, d.y - d.dy)
            return PanoText.Cell(row, col) to d.fixed
        }
        val d = sel ?: return null
        val (col, row, _) = cellAt(lastX, lastY)
        val f = PanoText.Cell(row, col)
        return f to (if (before(f, d.a)) d.b else d.a)
    }

    /**
     * The program draws its own screen and keeps the rest of the text: it gets a press at the
     * selection's fixed end and the finger's moves, scrolls and selects by itself, and copies
     * on release (Claude Code: into a tmux buffer). Its selection includes both end cells, as
     * the native one does.
     */
    private fun startHandoff() {
        val p = pane ?: return
        val (finger, fixed) = dragEnds() ?: return
        val vy = live.buffer.ydisp
        val fr = (finger.row - vy).coerceIn(0, live.rows - 1)
        val xr = (fixed.row - vy).coerceIn(0, live.rows - 1)
        if (!live.mouse(Terminal.MouseEvent(fixed.col, xr, 0, 0, Terminal.MOUSE_LEFT, Terminal.MOUSE_DOWN))) return
        live.mouse(Terminal.MouseEvent(finger.col, fr, 0, 0, Terminal.MOUSE_LEFT, Terminal.MOUSE_MOVE))
        handoff = Handoff(p.topBuffer, finger.col, fr)
        // The program shows its own selection from here on.
        sel = null; handleDrag = null; pan = null
        main.removeCallbacks(edgeTimer)
        disposeSelectionMarkers()
        selection = null; smart = null
        reportSelection()
        caretVisible = false
        invalidate()
        cb?.onSelectStart()
    }

    private fun moveHandoff(x: Float, y: Float) {
        val h = handoff ?: return
        val (col, _, vr) = cellAt(x, y)
        showMagnifier(x, y)
        if (col == h.col && vr == h.vr) return
        h.col = col; h.vr = vr
        live.mouse(Terminal.MouseEvent(col, vr, 0, 0, Terminal.MOUSE_LEFT, Terminal.MOUSE_MOVE))
    }

    private fun finishHandoff() {
        val h = handoff ?: return
        handoff = null
        live.mouse(Terminal.MouseEvent(h.col, h.vr, 0, 0, Terminal.MOUSE_LEFT, Terminal.MOUSE_UP))
        endMagnify()
        cb?.runQuiet(TmuxHistory.newBufferCommand(h.before), COPY_WAIT_MS) { out ->
            val t = TmuxHistory.parseNewBuffer(out)
            if (t != null) cb?.onCopied(t) else cb?.onCopyFailed()
        }
    }

    // =====================================================================================
    // Touch: kinetic scroll, pinch zoom, long-press selection, handles, taps
    // =====================================================================================

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private class Pan(val x: Float, val y: Float, var dir: Char = ' ', var lastY: Float, var acc: Float, val samples: ArrayList<Pair<Long, Float>> = ArrayList())
    private var pan: Pan? = null
    private class Pinch(val d: Float, val fs: Int, var s: Float, val cx0: Float, var cx: Float)
    private var pinch: Pinch? = null
    private class HandleDrag(var fixed: PanoText.Cell, val dx: Float, val dy: Float, var x: Float, var y: Float, val x0: Float, var timerOn: Boolean = false, var t0: Long = 0)
    private var handleDrag: HandleDrag? = null
    private var pressX = 0f
    private var pressY = 0f
    private var downT = 0L
    private var downX = 0f
    private var downY = 0f
    private var multiTouch = false
    /** Where the finger last was (for handing a drag over). */
    private var lastX = 0f
    private var lastY = 0f
    private var pressPending = false
    private val longPress = Runnable { pressPending = false; beginSelect() }

    /** View coordinates of the middle of cell ([col], screen row [vr]) (tests). */
    internal fun cellCenter(col: Int, vr: Int): Pair<Float, Float> =
        screenLeft() + (col + 0.5f) * cellW to screenTop() - offsetPx + (vr + 0.5f) * cellH

    /** The history view is on screen (tests). */
    internal val historyShown get() = hist != null

    private fun cellAt(x: Float, y: Float): Triple<Int, Int, Int> {
        val col = max(0, min(term.cols - 1, floor((x - screenLeft()) / cellW).toInt()))
        val vr = max(0, min(term.rows - 1, floor((y - screenTop() + offsetPx) / cellH).toInt()))
        return Triple(col, term.buffer.ydisp + vr, vr)
    }

    private fun beginSelect() {
        if (pan?.dir?.let { it != ' ' } == true) return
        stopFling(); setOffset(0f)
        probePane()
        val (col, row, _) = cellAt(pressX, pressY)
        val p = PanoText.Cell(row, col)
        val box = inputBoxAt(row)
        if (box != null) {
            sel = Drag(p, p, p, true)
            smart = Smart(p, "input", "input", box.text)
            selectLines(box.start, box.end)
            pan = null
            cb?.onSelectStart()
            return
        }
        val line = text.line(row)
        if (line == null || !text.isWordCell(line, col)) {
            pan = null
            cb?.onPasteMenu(pressX.roundToInt(), pressY.roundToInt())
            return
        }
        val (s, e) = wordAt(p)
        sel = Drag(s, e, p, false)
        smart = Smart(p, "", "word", null)
        selectRange(s, e)
        pan = null
        cb?.onSelectStart()
    }

    private fun extendSelect(x: Float, y: Float) {
        val (col, row, vr) = cellAt(x, y)
        val p = PanoText.Cell(row, col)
        var d = sel ?: return
        if (d.input) {
            if (p == d.p) return
            val (s, e) = wordAt(d.p)
            d = Drag(s, e, d.p, false)
            sel = d
        }
        smart = Smart(smart?.p ?: p, "", "custom", null)
        val edge = if (vr == 0) -1 else if (vr == term.rows - 1) 1 else 0
        if (edge != 0) {
            if (hist == null && live.isAltBuffer) {
                liveEdge(edge)
                if (sel == null) return // handed over
            } else { term.scrollLines(edge); afterViewScroll() }
        }
        when {
            before(p, d.a) -> selectRange(p, d.b)
            before(d.b, p) -> selectRange(d.a, p)
            else -> selectRange(d.a, d.b)
        }
        magnifyAt(p, !before(p, d.a))
    }

    private fun nearEdge(d: HandleDrag): Int {
        val edge = dp(EDGE_DP)
        return if (d.x < edge && d.x < d.x0) -1 else if (d.x > width - edge && d.x > d.x0) 1 else 0
    }

    private fun dragHandle() {
        val d = handleDrag ?: return
        val edge = nearEdge(d)
        var x = d.x - d.dx
        if (edge < 0) x = min(x, 0f) else if (edge > 0) x = max(x, width - 1f)
        val (col, row, _) = cellAt(x, d.y - d.dy)
        val p = PanoText.Cell(row, col)
        if (before(p, d.fixed)) { selectRange(p, d.fixed); magnifyAt(p, false) }
        else { selectRange(d.fixed, p); magnifyAt(p, true) }
    }

    /** -1 / 1 while a handle is dragged against the top / bottom edge (scrolls the scrollback), else 0. */
    private fun edgeDir(d: HandleDrag): Int {
        val bottom = min(screenTop() + term.rows * cellH, (height - bottomInset).toFloat())
        return if (d.y - d.dy < screenTop() + cellH / 2) -1 else if (d.y > bottom - max(cellH, dp(28f))) 1 else 0
    }

    private val edgeTimer = object : Runnable {
        override fun run() {
            val d = handleDrag ?: return
            val v = edgeDir(d)
            if (v == 0 || term.isAltBuffer) { d.timerOn = false; return }
            val n = if (SystemClock.uptimeMillis() - d.t0 > 1500) 3 else 1
            term.scrollLines(v * n); afterViewScroll()
            dragHandle()
            main.postDelayed(this, 60)
        }
    }

    private fun handleEdgeScroll() {
        val d = handleDrag ?: return
        if (term.isAltBuffer) {
            val dir = edgeDir(d)
            if (dir != 0 && hist == null) liveEdge(dir)
            return
        }
        if (edgeDir(d) == 0) { main.removeCallbacks(edgeTimer); d.timerOn = false; return }
        if (d.timerOn) return
        d.timerOn = true
        d.t0 = SystemClock.uptimeMillis()
        main.postDelayed(edgeTimer, 60)
    }

    private fun handleAt(x: Float, y: Float): HandleSpot? {
        for ((i, r) in handleRects.withIndex()) if (r.contains(x.toInt(), y.toInt())) return handles.getOrNull(i)
        return null
    }

    @SuppressLint("ClickableViewAccessibility") // taps call performClick (sound effects are off)
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val x = e.x
        val y = e.y
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = x; downY = y; downT = e.eventTime; multiTouch = false
                lastX = x; lastY = y
                // A selection handle?
                val h = if (hasSelection() && sel == null) handleAt(x, y) else null
                if (h != null) {
                    val ends = selEnds()
                    if (ends != null) {
                        stopFling(); setOffset(0f)
                        val m = if (h.start) ends.first else ends.second
                        val vy = term.buffer.ydisp
                        handleDrag = HandleDrag(
                            fixed = if (h.start) ends.second else ends.first,
                            dx = x - (cellLeft(m.col) + cellW / 2), dy = y - (screenTop() + (m.row - vy + 0.5f) * cellH),
                            x = x, y = y, x0 = x,
                        )
                        smart = Smart(smart?.p ?: m, "", "custom", null)
                        reportSelection()
                        magnifyAt(m, !h.start)
                        probePane()
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                }
                stopFling()
                pan = Pan(x, y, lastY = y, acc = offsetPx)
                val (col, _, vr) = cellAt(x, y)
                wheelCol = col; wheelRow = vr
                pressX = x; pressY = y
                main.removeCallbacks(longPress)
                pressPending = true
                main.postDelayed(longPress, LONG_PRESS_MS)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                multiTouch = true
                main.removeCallbacks(longPress); pressPending = false
                if (e.pointerCount == 2 && handleDrag == null && sel == null) {
                    val d = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
                    val cx = (e.getX(0) + e.getX(1)) / 2
                    pinch = Pinch(d, fontSize, 1f, cx, cx)
                    pan = null
                    placeHandlesAndExclusion()
                }
            }
            MotionEvent.ACTION_MOVE -> {
                lastX = x; lastY = y
                if (handoff != null) { moveHandoff(x, y); return true }
                handleDrag?.let { d ->
                    d.x = x; d.y = y
                    dragHandle()
                    handleEdgeScroll()
                    return true
                }
                pinch?.let { p ->
                    if (e.pointerCount >= 2) {
                        p.s = max(0.4f, min(3f, hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1)) / p.d))
                        p.cx = (e.getX(0) + e.getX(1)) / 2
                        invalidate()
                    }
                    return true
                }
                if (sel != null && e.pointerCount == 1) { extendSelect(x, y); return true }
                val pn = pan ?: return true
                val dx = x - pn.x
                val dy = y - pn.y
                if (pn.dir == ' ' && (abs(dx) > dp(10f) || abs(dy) > dp(10f))) {
                    pn.dir = if (abs(dx) > abs(dy)) 'h' else 'v'
                    main.removeCallbacks(longPress); pressPending = false
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (pn.dir == 'v') {
                    val d = pn.lastY - y
                    pn.lastY = y
                    pn.acc += d
                    val lines = (pn.acc / cellH).toInt()
                    if (lines != 0) { scrollBy(lines); pn.acc -= lines * cellH }
                    setOffset(pn.acc)
                    if (offsetPx == 0f && pn.acc != 0f && !term.isAltBuffer) pn.acc = 0f // hit an end
                    val now = e.eventTime
                    pn.samples.add(now to y)
                    while (pn.samples.size > 2 && now - pn.samples[0].first > 100) pn.samples.removeAt(0)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                pinch?.let { p ->
                    if (e.pointerCount <= 2) {
                        pinch = null
                        val dx = p.cx - p.cx0
                        if (abs(p.s - 1) <= 0.08f && abs(dx) > dp(70f)) {
                            cb?.onGesture(if (dx < 0) "swipe-left" else "swipe-right")
                        } else {
                            val n = ((p.fs * p.s).roundToInt()).coerceIn(FONT_MIN, FONT_MAX)
                            if (n != fontSize) { setFontSize(n); cb?.onFontSize(n) }
                        }
                        placeHandlesAndExclusion()
                        invalidate()
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                main.removeCallbacks(longPress)
                val cancel = e.actionMasked == MotionEvent.ACTION_CANCEL
                if (handoff != null) { finishHandoff(); return true }
                handleDrag?.let {
                    main.removeCallbacks(edgeTimer)
                    handleDrag = null
                    endMagnify()
                    reportSelection()
                    leaveHistoryAtBottom()
                    return true
                }
                if (sel != null) {
                    sel = null; pan = null
                    endMagnify()
                    reportSelection()
                    leaveHistoryAtBottom()
                    return true
                }
                if (pinch != null) { pinch = null; invalidate(); return true }
                val pn = pan
                pan = null
                if (pn != null && pn.dir == 'v') {
                    var flung = false
                    if (!cancel && pn.samples.size >= 2) {
                        val a = pn.samples.first(); val b = pn.samples.last()
                        val dt = (b.first - a.first).toFloat()
                        if (dt > 0 && e.eventTime - b.first < 80) {
                            val v = (a.second - b.second) / dt
                            if (abs(v) > dp(0.3f)) { startFling(v, pn.acc); flung = true }
                        }
                    }
                    if (!flung) { setOffset(0f); leaveHistoryAtBottom() }
                }
                if (!cancel && !multiTouch && abs(x - downX) < slop && abs(y - downY) < slop && e.eventTime - downT < 300) {
                    onTapAt(x, y)
                }
            }
        }
        return true
    }

    override fun performClick(): Boolean { super.performClick(); return true }

    private fun onTapAt(x: Float, y: Float) {
        performClick()
        if (hasSelection()) clearSelectionInternal(report = true)
        val (col, row, vr) = cellAt(x, y)
        // Programs with mouse mode on (tmux "mouse on", vim) get the click, as xterm.js sent it.
        if (term.mouseEventsActive) {
            term.mouse(Terminal.MouseEvent(col, vr, 0, 0, Terminal.MOUSE_LEFT, Terminal.MOUSE_DOWN))
            term.mouse(Terminal.MouseEvent(col, vr, 0, 0, Terminal.MOUSE_LEFT, Terminal.MOUSE_UP))
        }
        val link = text.linkAt(row, col)
        if (link != null && isWebUrl(link.uri)) {
            cb?.onOpenUrl(link.uri, link.osc8)
            return
        }
        cb?.onTap()
    }

    // =====================================================================================
    // Queries from the screen
    // =====================================================================================

    /** Current input line up to the cursor (for autocomplete). */
    fun inputLine(cb: (String) -> Unit) = cb(text.inputLine().text)

    /** Input line, Claude Code box/menu and cursor position in one call (for autocomplete). */
    fun inputContext(cb: (InputContext) -> Unit) {
        val (line, claude, menu) = text.inputContext()
        val buf = term.buffer
        val vr = buf.ybase + buf.y - buf.ydisp
        val top = if (vr in 0 until term.rows) (screenTop() - offsetPx + vr * cellH).roundToInt() else -1
        cb(InputContext(line, claude, menu, top, if (top >= 0) (top + cellH).roundToInt() else -1))
    }

    // ---------- scrollback search (tmux sessions use tmux's own copy-mode search) ----------

    private class Search(val q: String, var marker: Marker? = null, var col: Int = 0, var w: Int = 0, var row: Int = -1)
    private var search: Search? = null

    private fun isHighlighted(x: Int, y: Int): Boolean {
        val s = search ?: return false
        val m = s.marker ?: return false
        if (m.isDisposed || m.line != y) return false
        return x >= s.col && x < s.col + max(1, s.w)
    }

    private fun searchShow(m: TermText.Match) {
        val s = search!!
        s.marker?.dispose()
        s.col = m.col
        s.w = m.w
        // As xterm's registerMarker: only on the normal screen.
        s.marker = if (!term.isAltBuffer) term.buffer.addMarker(m.row) else null
        stopFling(); setOffset(0f)
        term.scrollToLine(max(0, m.row - term.rows / 3))
        afterViewScroll()
        invalidate()
    }

    private fun searchGo(dir: Int): SearchHit {
        val s = search!!
        val ms = text.searchMatches(s.q)
        if (ms.isEmpty()) {
            s.marker?.dispose(); s.marker = null
            invalidate()
            return SearchHit(0, -1)
        }
        val m0 = s.marker
        val cur = if (m0 != null && !m0.isDisposed && m0.line >= 0) PanoText.Cell(m0.line, s.col) else null
        var i = ms.size - 1
        if (cur != null && dir != 0) {
            val at = ms.indexOfFirst { it.row == cur.row && it.col == cur.col }
            if (at >= 0) i = (at + dir + ms.size) % ms.size
            else if (dir < 0) {
                i = ms.indexOfLast { before(PanoText.Cell(it.row, it.col), cur) }
                if (i < 0) i = ms.size - 1
            } else {
                i = ms.indexOfFirst { before(cur, PanoText.Cell(it.row, it.col)) }
                if (i < 0) i = 0
            }
        }
        searchShow(ms[i])
        return SearchHit(ms.size, i)
    }

    /** Scrollback search: jumps to the newest match of [query]. */
    fun searchFind(query: String, cb: (SearchHit) -> Unit) {
        searchClearInternal(keepPosition = true)
        if (query.isEmpty()) return cb(SearchHit(0, -1))
        search = Search(query)
        cb(searchGo(0))
    }

    /** Next match: [older] = further back in the output. Wraps around. */
    fun searchStep(older: Boolean, cb: (SearchHit) -> Unit) {
        if (search == null) return cb(SearchHit(0, -1))
        cb(searchGo(if (older) -1 else 1))
    }

    /** Removes the highlight and scrolls back to the bottom. */
    fun searchClear() = searchClearInternal(keepPosition = false)

    private fun searchClearInternal(keepPosition: Boolean) {
        val s = search ?: return
        s.marker?.dispose()
        search = null
        if (!keepPosition) { term.scrollToBottom(); afterViewScroll() }
        invalidate()
    }

    // =====================================================================================
    // Lifecycle, accessibility
    // =====================================================================================

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (pending.isNotEmpty() && ready) { main.removeCallbacks(processRunnable); scheduleProcess() }
        restartBlink()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        rowsNode.discardDisplayList()
        rowsDirty = true
        magnifier?.dismiss(); magnifier = null
        main.removeCallbacks(blink)
        stopFling()
        // A frame-scheduled parse would wait until the view is shown again.
        if (scheduled) { removeCallbacks(processRunnable); main.removeCallbacks(processRunnable); scheduled = false; scheduleProcess() }
    }

    fun destroy() {
        destroyed = true
        main.removeCallbacksAndMessages(null)
        removeCallbacks(processRunnable)
        stopFling()
        pending.clear()
        cb = null
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        val buf = term.buffer
        info.text = (0 until term.rows).joinToString("\n") { text.rowText(buf.ydisp + it) }.trimEnd()
        info.className = "android.widget.TextView"
    }

    companion object {
        /** Font size range (pinch zoom, Ctrl+Alt+= / −, host setting). */
        const val FONT_MIN = 5
        const val FONT_MAX = 32

        /** sRGB channel (0..255) to linear light, for WCAG relative luminance. */
        private val LINEAR = FloatArray(256) { i ->
            val c = i / 255f
            if (c <= 0.04045f) c / 12.92f else Math.pow((c + 0.055) / 1.055, 2.4).toFloat()
        }

        internal fun luminance(rgb: Int): Float =
            0.2126f * LINEAR[(rgb shr 16) and 255] + 0.7152f * LINEAR[(rgb shr 8) and 255] + 0.0722f * LINEAR[rgb and 255]

        /** WCAG contrast ratio of two colors (1 = same, 21 = black on white). */
        internal fun contrast(a: Int, b: Int): Float {
            val la = luminance(a); val lb = luminance(b)
            return (max(la, lb) + 0.05f) / (min(la, lb) + 0.05f)
        }

        /** Below this the palette's text on a palette cell is swapped for the theme's (WCAG large text). */
        internal const val MIN_CONTRAST = 3f

        /** [fg] on [bg] if it reads well enough, else whichever of [a] and [b] stands out more on [bg]. */
        internal fun readableOn(bg: Int, fg: Int, a: Int, b: Int): Int {
            if (contrast(fg, bg) >= MIN_CONTRAST) return fg
            return if (contrast(a, bg) >= contrast(b, bg)) a else b
        }

        const val SCROLLBACK = 10000
        /** tmux copy-mode position indicator at the end of the first row (3.5+ may put a time before it). */
        private val TMUX_POSITION = Regex("""\[\d+/\d+]( \(.*\))?$""")
        private const val WHEEL_LINES = 3 // lines a wheel notch moves the scrollback
        private const val LONG_PRESS_MS = 380L // a bit under Android's 400 ms long-press, so hold-then-drag selects
        private const val BLINK_MS = 600L
        private const val ANALYZE_DELAY_MS = 300L
        private const val SYNC_TIMEOUT_MS = 1000L
        private const val READY_FALLBACK_MS = 500L
        private const val FRAME_BUDGET_MS = 8L
        private const val MIN_FRAME_BUDGET_MS = 4L
        private const val FITS_NO = 1
        private const val FITS_YES = 2
        private const val OFFSCREEN_BUDGET_MS = 12L
        private const val PARSE_CHUNK = 16384
        private const val EDGE_DP = 28f
        /** A pane state this recent decides without asking again. */
        private const val PANE_FRESH_MS = 5000L
        private const val QUERY_MS = 4000
        private const val HISTORY_MS = 10000
        /** Waiting for the copy of a handed-over drag (the program copies on release). */
        private const val COPY_WAIT_MS = 5000
        /** Rows the history view keeps (each about 12 bytes a column). */
        private const val HISTORY_SCROLLBACK = 20000
        private const val HANDLE_COLOR = 0xFFD0BCFF.toInt()
        private val LEVELS = listOf("word", "sentence", "paragraph", "block", "all")
        /** Attributes a run of text drawn in one call must share (font, decorations). */
        private const val STYLE_MASK_FG = Fg.BOLD or Fg.INVISIBLE or Fg.UNDERLINE or Fg.STRIKETHROUGH
        private const val STYLE_MASK_BG = Bg.ITALIC or Bg.OVERLINE or Bg.HAS_EXTENDED

        /** Only http(s) links leave the terminal (no intent:, file:, javascript:, …). */
        fun isWebUrl(url: String): Boolean {
            val scheme = runCatching { url.toUri().scheme }.getOrNull()?.lowercase()
            return scheme == "http" || scheme == "https"
        }
    }
}
