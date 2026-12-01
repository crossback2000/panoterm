package dev.panoterm.term.vt

/**
 * VT500-series escape sequence parser (Paul Williams' state machine). A port of xterm.js
 * 6.0.0 `EscapeSequenceParser`, `OscParser` and `DcsParser` (common/parser/), MIT, with the
 * same transition table, so every sequence is split up exactly as before.
 *
 * Input is code points (already UTF-8 decoded). Handlers are fixed: the terminal implements
 * [Handler]; there are no pluggable / async handlers like in xterm.js.
 */
internal class Parser(private val h: Handler) {
    interface Handler {
        /** Printable code points data[start until end]. */
        fun print(data: IntArray, start: Int, end: Int)
        fun execute(code: Int)
        /** [ident]: prefix / intermediates << 8 | final. */
        fun csi(ident: Int, params: Params)
        fun esc(ident: Int)
        /** OSC [id] finished (BEL / ST) with its payload; only called for ids [oscWanted] accepts. */
        fun osc(id: Int, data: String)
        fun oscWanted(id: Int): Boolean
        /** DCS with [ident] finished; only for idents [dcsWanted] accepts. */
        fun dcs(ident: Int, params: Params, data: String)
        fun dcsWanted(ident: Int): Boolean
    }

    var currentState = GROUND
        private set
    /** Width / join state of the last printed character (REP, combining marks). */
    var precedingJoinState = 0
    private val params = Params().also { it.addParam(0) }
    private var collect = 0

    // OSC
    private var oscState = OSC_START
    private var oscId = -1
    private var oscActive = false
    private val oscData = StringBuilder()
    private var oscHitLimit = false

    // DCS
    private var dcsIdent = 0
    private var dcsActive = false
    private var dcsParams: Params = EMPTY_PARAMS
    private val dcsData = StringBuilder()
    private var dcsHitLimit = false

    fun reset() {
        currentState = GROUND
        oscReset()
        dcsReset()
        params.reset(); params.addParam(0)
        collect = 0
        precedingJoinState = 0
    }

    fun parse(data: IntArray, length: Int) {
        var code: Int
        var transition: Int
        var i = 0
        while (i < length) {
            code = data[i]
            transition = TABLE[(currentState shl INDEX_STATE_SHIFT) or (if (code < 0xA0) code else NON_ASCII_PRINTABLE)].toInt() and 0xFF
            when (transition shr TRANSITION_ACTION_SHIFT) {
                PRINT -> {
                    var j = i + 1
                    while (true) {
                        if (j >= length || data[j].let { code = it; it < 0x20 || (it in 0x7F until NON_ASCII_PRINTABLE) }) {
                            h.print(data, i, j)
                            i = j - 1
                            break
                        }
                        j++
                    }
                }
                EXECUTE -> {
                    h.execute(code)
                    precedingJoinState = 0
                }
                IGNORE, ERROR -> {}
                CSI_DISPATCH -> {
                    h.csi((collect shl 8) or code, params)
                    precedingJoinState = 0
                }
                PARAM -> {
                    do {
                        when (code) {
                            0x3b -> params.addParam(0)
                            0x3a -> params.addSubParam(-1)
                            else -> params.addDigit(code - 48)
                        }
                    } while (++i < length && data[i].also { code = it } > 0x2f && code < 0x3c)
                    i--
                }
                COLLECT -> {
                    collect = (collect shl 8) or code
                }
                ESC_DISPATCH -> {
                    h.esc((collect shl 8) or code)
                    precedingJoinState = 0
                }
                CLEAR -> {
                    params.reset(); params.addParam(0)
                    collect = 0
                }
                DCS_HOOK -> dcsHook((collect shl 8) or code)
                DCS_PUT -> {
                    var j = i + 1
                    while (true) {
                        if (j >= length || data[j].let { code = it; it == 0x18 || it == 0x1a || it == 0x1b || (it in 0x80 until NON_ASCII_PRINTABLE) }) {
                            dcsPut(data, i, j)
                            i = j - 1
                            break
                        }
                        j++
                    }
                }
                DCS_UNHOOK -> {
                    dcsUnhook(code != 0x18 && code != 0x1a)
                    if (code == 0x1b) transition = transition or ESCAPE
                    params.reset(); params.addParam(0)
                    collect = 0
                    precedingJoinState = 0
                }
                OSC_START_ACTION -> oscStart()
                OSC_PUT -> {
                    var j = i + 1
                    while (true) {
                        if (j >= length || data[j].let { code = it; it < 0x20 || (it in 0x80 until NON_ASCII_PRINTABLE) }) {
                            oscPut(data, i, j)
                            i = j - 1
                            break
                        }
                        j++
                    }
                }
                OSC_END -> {
                    oscEnd(code != 0x18 && code != 0x1a)
                    if (code == 0x1b) transition = transition or ESCAPE
                    params.reset(); params.addParam(0)
                    collect = 0
                    precedingJoinState = 0
                }
            }
            currentState = transition and TRANSITION_STATE_MASK
            i++
        }
    }

    // ---------- OSC (OscParser + OscHandler) ----------

    private fun oscReset() {
        if (oscState == OSC_PAYLOAD && oscActive) { oscData.setLength(0); oscHitLimit = false }
        oscActive = false
        oscId = -1
        oscState = OSC_START
    }

    private fun oscStart() {
        oscReset()
        oscState = OSC_ID
    }

    private fun oscBegin() {
        oscActive = h.oscWanted(oscId)
        if (oscActive) { oscData.setLength(0); oscHitLimit = false }
    }

    private fun oscPut(data: IntArray, from: Int, end: Int) {
        var start = from
        if (oscState == OSC_ABORT) return
        if (oscState == OSC_ID) {
            while (start < end) {
                val code = data[start++]
                if (code == 0x3b) {
                    oscState = OSC_PAYLOAD
                    oscBegin()
                    break
                }
                if (code < 0x30 || 0x39 < code) {
                    oscState = OSC_ABORT
                    return
                }
                if (oscId == -1) oscId = 0
                // xterm.js keeps growing a float here; capping keeps an absurd id from wrapping around to a real one
                if (oscId < 100_000_000) oscId = oscId * 10 + code - 48
            }
        }
        if (oscState == OSC_PAYLOAD && end - start > 0 && oscActive && !oscHitLimit) {
            appendCodePoints(oscData, data, start, end)
            if (oscData.length > PAYLOAD_LIMIT) { oscData.setLength(0); oscHitLimit = true }
        }
    }

    private fun oscEnd(success: Boolean) {
        if (oscState == OSC_START) return
        if (oscState != OSC_ABORT) {
            if (oscState == OSC_ID) oscBegin()
            if (oscActive && success && !oscHitLimit) h.osc(oscId, oscData.toString())
            oscData.setLength(0); oscHitLimit = false
        }
        oscActive = false
        oscId = -1
        oscState = OSC_START
    }

    // ---------- DCS (DcsParser + DcsHandler) ----------

    private fun dcsReset() {
        if (dcsActive) { dcsData.setLength(0); dcsHitLimit = false; dcsParams = EMPTY_PARAMS }
        dcsActive = false
        dcsIdent = 0
    }

    private fun dcsHook(ident: Int) {
        dcsReset()
        dcsIdent = ident
        dcsActive = h.dcsWanted(ident)
        if (dcsActive) {
            dcsParams = if (params.length > 1 || params.params[0] != 0) params.clone() else EMPTY_PARAMS
            dcsData.setLength(0)
            dcsHitLimit = false
        }
    }

    private fun dcsPut(data: IntArray, start: Int, end: Int) {
        if (!dcsActive || dcsHitLimit) return
        appendCodePoints(dcsData, data, start, end)
        if (dcsData.length > PAYLOAD_LIMIT) { dcsData.setLength(0); dcsHitLimit = true }
    }

    private fun dcsUnhook(success: Boolean) {
        if (dcsActive && success && !dcsHitLimit) h.dcs(dcsIdent, dcsParams, dcsData.toString())
        dcsData.setLength(0); dcsHitLimit = false; dcsParams = EMPTY_PARAMS
        dcsActive = false
        dcsIdent = 0
    }

    companion object {
        // States
        const val GROUND = 0
        const val ESCAPE = 1
        const val ESCAPE_INTERMEDIATE = 2
        const val CSI_ENTRY = 3
        const val CSI_PARAM = 4
        const val CSI_INTERMEDIATE = 5
        const val CSI_IGNORE = 6
        const val SOS_PM_APC_STRING = 7
        const val OSC_STRING = 8
        const val DCS_ENTRY = 9
        const val DCS_PARAM = 10
        const val DCS_IGNORE = 11
        const val DCS_INTERMEDIATE = 12
        const val DCS_PASSTHROUGH = 13

        // Actions
        private const val IGNORE = 0
        private const val ERROR = 1
        private const val PRINT = 2
        private const val EXECUTE = 3
        private const val OSC_START_ACTION = 4
        private const val OSC_PUT = 5
        private const val OSC_END = 6
        private const val CSI_DISPATCH = 7
        private const val PARAM = 8
        private const val COLLECT = 9
        private const val ESC_DISPATCH = 10
        private const val CLEAR = 11
        private const val DCS_HOOK = 12
        private const val DCS_PUT = 13
        private const val DCS_UNHOOK = 14

        private const val OSC_START = 0
        private const val OSC_ID = 1
        private const val OSC_PAYLOAD = 2
        private const val OSC_ABORT = 3

        const val PAYLOAD_LIMIT = 10_000_000

        private const val TRANSITION_ACTION_SHIFT = 4
        private const val TRANSITION_STATE_MASK = 15
        private const val INDEX_STATE_SHIFT = 8
        private const val NON_ASCII_PRINTABLE = 0xA0

        private val EMPTY_PARAMS = Params().also { it.addParam(0) }

        private val TABLE: ByteArray = buildTable()

        private fun buildTable(): ByteArray {
            val t = ByteArray(4095)
            fun v(action: Int, next: Int) = ((action shl TRANSITION_ACTION_SHIFT) or next).toByte()
            fun add(code: Int, state: Int, action: Int, next: Int) { t[(state shl INDEX_STATE_SHIFT) or code] = v(action, next) }
            fun addMany(codes: Iterable<Int>, state: Int, action: Int, next: Int) { for (c in codes) add(c, state, action, next) }
            fun r(start: Int, end: Int) = start until end
            val printables = r(0x20, 0x7f)
            val executables = (r(0x00, 0x18) + listOf(0x19) + r(0x1c, 0x20))
            t.fill(v(ERROR, GROUND))
            addMany(printables, GROUND, PRINT, GROUND)
            for (state in GROUND..DCS_PASSTHROUGH) {
                addMany(listOf(0x18, 0x1a, 0x99, 0x9a), state, EXECUTE, GROUND)
                addMany(r(0x80, 0x90), state, EXECUTE, GROUND)
                addMany(r(0x90, 0x98), state, EXECUTE, GROUND)
                add(0x9c, state, IGNORE, GROUND)
                add(0x1b, state, CLEAR, ESCAPE)
                add(0x9d, state, OSC_START_ACTION, OSC_STRING)
                addMany(listOf(0x98, 0x9e, 0x9f), state, IGNORE, SOS_PM_APC_STRING)
                add(0x9b, state, CLEAR, CSI_ENTRY)
                add(0x90, state, CLEAR, DCS_ENTRY)
            }
            addMany(executables, GROUND, EXECUTE, GROUND)
            addMany(executables, ESCAPE, EXECUTE, ESCAPE)
            add(0x7f, ESCAPE, IGNORE, ESCAPE)
            addMany(executables, OSC_STRING, IGNORE, OSC_STRING)
            addMany(executables, CSI_ENTRY, EXECUTE, CSI_ENTRY)
            add(0x7f, CSI_ENTRY, IGNORE, CSI_ENTRY)
            addMany(executables, CSI_PARAM, EXECUTE, CSI_PARAM)
            add(0x7f, CSI_PARAM, IGNORE, CSI_PARAM)
            addMany(executables, CSI_IGNORE, EXECUTE, CSI_IGNORE)
            addMany(executables, CSI_INTERMEDIATE, EXECUTE, CSI_INTERMEDIATE)
            add(0x7f, CSI_INTERMEDIATE, IGNORE, CSI_INTERMEDIATE)
            addMany(executables, ESCAPE_INTERMEDIATE, EXECUTE, ESCAPE_INTERMEDIATE)
            add(0x7f, ESCAPE_INTERMEDIATE, IGNORE, ESCAPE_INTERMEDIATE)
            add(0x5d, ESCAPE, OSC_START_ACTION, OSC_STRING)
            addMany(printables, OSC_STRING, OSC_PUT, OSC_STRING)
            add(0x7f, OSC_STRING, OSC_PUT, OSC_STRING)
            addMany(listOf(0x9c, 0x1b, 0x18, 0x1a, 0x07), OSC_STRING, OSC_END, GROUND)
            addMany(r(0x1c, 0x20), OSC_STRING, IGNORE, OSC_STRING)
            addMany(listOf(0x58, 0x5e, 0x5f), ESCAPE, IGNORE, SOS_PM_APC_STRING)
            addMany(printables, SOS_PM_APC_STRING, IGNORE, SOS_PM_APC_STRING)
            addMany(executables, SOS_PM_APC_STRING, IGNORE, SOS_PM_APC_STRING)
            add(0x9c, SOS_PM_APC_STRING, IGNORE, GROUND)
            add(0x7f, SOS_PM_APC_STRING, IGNORE, SOS_PM_APC_STRING)
            add(0x5b, ESCAPE, CLEAR, CSI_ENTRY)
            addMany(r(0x40, 0x7f), CSI_ENTRY, CSI_DISPATCH, GROUND)
            addMany(r(0x30, 0x3c), CSI_ENTRY, PARAM, CSI_PARAM)
            addMany(listOf(0x3c, 0x3d, 0x3e, 0x3f), CSI_ENTRY, COLLECT, CSI_PARAM)
            addMany(r(0x30, 0x3c), CSI_PARAM, PARAM, CSI_PARAM)
            addMany(r(0x40, 0x7f), CSI_PARAM, CSI_DISPATCH, GROUND)
            addMany(listOf(0x3c, 0x3d, 0x3e, 0x3f), CSI_PARAM, IGNORE, CSI_IGNORE)
            addMany(r(0x20, 0x40), CSI_IGNORE, IGNORE, CSI_IGNORE)
            add(0x7f, CSI_IGNORE, IGNORE, CSI_IGNORE)
            addMany(r(0x40, 0x7f), CSI_IGNORE, IGNORE, GROUND)
            addMany(r(0x20, 0x30), CSI_ENTRY, COLLECT, CSI_INTERMEDIATE)
            addMany(r(0x20, 0x30), CSI_INTERMEDIATE, COLLECT, CSI_INTERMEDIATE)
            addMany(r(0x30, 0x40), CSI_INTERMEDIATE, IGNORE, CSI_IGNORE)
            addMany(r(0x40, 0x7f), CSI_INTERMEDIATE, CSI_DISPATCH, GROUND)
            addMany(r(0x20, 0x30), CSI_PARAM, COLLECT, CSI_INTERMEDIATE)
            addMany(r(0x20, 0x30), ESCAPE, COLLECT, ESCAPE_INTERMEDIATE)
            addMany(r(0x20, 0x30), ESCAPE_INTERMEDIATE, COLLECT, ESCAPE_INTERMEDIATE)
            addMany(r(0x30, 0x7f), ESCAPE_INTERMEDIATE, ESC_DISPATCH, GROUND)
            addMany(r(0x30, 0x50), ESCAPE, ESC_DISPATCH, GROUND)
            addMany(r(0x51, 0x58), ESCAPE, ESC_DISPATCH, GROUND)
            addMany(listOf(0x59, 0x5a, 0x5c), ESCAPE, ESC_DISPATCH, GROUND)
            addMany(r(0x60, 0x7f), ESCAPE, ESC_DISPATCH, GROUND)
            add(0x50, ESCAPE, CLEAR, DCS_ENTRY)
            addMany(executables, DCS_ENTRY, IGNORE, DCS_ENTRY)
            add(0x7f, DCS_ENTRY, IGNORE, DCS_ENTRY)
            addMany(r(0x1c, 0x20), DCS_ENTRY, IGNORE, DCS_ENTRY)
            addMany(r(0x20, 0x30), DCS_ENTRY, COLLECT, DCS_INTERMEDIATE)
            addMany(r(0x30, 0x3c), DCS_ENTRY, PARAM, DCS_PARAM)
            addMany(listOf(0x3c, 0x3d, 0x3e, 0x3f), DCS_ENTRY, COLLECT, DCS_PARAM)
            addMany(executables, DCS_IGNORE, IGNORE, DCS_IGNORE)
            addMany(r(0x20, 0x80), DCS_IGNORE, IGNORE, DCS_IGNORE)
            addMany(r(0x1c, 0x20), DCS_IGNORE, IGNORE, DCS_IGNORE)
            addMany(executables, DCS_PARAM, IGNORE, DCS_PARAM)
            add(0x7f, DCS_PARAM, IGNORE, DCS_PARAM)
            addMany(r(0x1c, 0x20), DCS_PARAM, IGNORE, DCS_PARAM)
            addMany(r(0x30, 0x3c), DCS_PARAM, PARAM, DCS_PARAM)
            addMany(listOf(0x3c, 0x3d, 0x3e, 0x3f), DCS_PARAM, IGNORE, DCS_IGNORE)
            addMany(r(0x20, 0x30), DCS_PARAM, COLLECT, DCS_INTERMEDIATE)
            addMany(executables, DCS_INTERMEDIATE, IGNORE, DCS_INTERMEDIATE)
            add(0x7f, DCS_INTERMEDIATE, IGNORE, DCS_INTERMEDIATE)
            addMany(r(0x1c, 0x20), DCS_INTERMEDIATE, IGNORE, DCS_INTERMEDIATE)
            addMany(r(0x20, 0x30), DCS_INTERMEDIATE, COLLECT, DCS_INTERMEDIATE)
            addMany(r(0x30, 0x40), DCS_INTERMEDIATE, IGNORE, DCS_IGNORE)
            addMany(r(0x40, 0x7f), DCS_INTERMEDIATE, DCS_HOOK, DCS_PASSTHROUGH)
            addMany(r(0x40, 0x7f), DCS_PARAM, DCS_HOOK, DCS_PASSTHROUGH)
            addMany(r(0x40, 0x7f), DCS_ENTRY, DCS_HOOK, DCS_PASSTHROUGH)
            addMany(executables, DCS_PASSTHROUGH, DCS_PUT, DCS_PASSTHROUGH)
            addMany(printables, DCS_PASSTHROUGH, DCS_PUT, DCS_PASSTHROUGH)
            add(0x7f, DCS_PASSTHROUGH, IGNORE, DCS_PASSTHROUGH)
            addMany(listOf(0x1b, 0x9c, 0x18, 0x1a), DCS_PASSTHROUGH, DCS_UNHOOK, GROUND)
            add(NON_ASCII_PRINTABLE, GROUND, PRINT, GROUND)
            add(NON_ASCII_PRINTABLE, OSC_STRING, OSC_PUT, OSC_STRING)
            add(NON_ASCII_PRINTABLE, CSI_IGNORE, IGNORE, CSI_IGNORE)
            add(NON_ASCII_PRINTABLE, DCS_IGNORE, IGNORE, DCS_IGNORE)
            add(NON_ASCII_PRINTABLE, DCS_PASSTHROUGH, DCS_PUT, DCS_PASSTHROUGH)
            return t
        }

        fun appendCodePoints(sb: StringBuilder, data: IntArray, start: Int, end: Int) {
            for (k in start until end) sb.appendCodePoint(data[k])
        }
    }
}
