package dev.panoterm.term

import android.graphics.Rect
import dev.panoterm.App

/**
 * The terminal of one session: the native emulator and its view.
 *
 * It lives exactly as long as the session, not as long as the screen showing it. The terminal
 * screen only attaches the view while it is open, so leaving and re-entering keeps everything
 * as it was (screen contents, scrollback, alternate screen, mouse and paste modes) instead of
 * rebuilding it from replayed output. Output keeps flowing in while no screen is open.
 *
 * Main thread only.
 */
class SessionTerminal(private val app: App, private val session: TermSession) {
    /** Events for the terminal screen while it shows this session. */
    interface Ui {
        fun onTap()
        fun onFontSize(size: Int)
        fun onOpenUrl(url: String, confirm: Boolean)
        fun onPrompt(prompt: ApprovalPrompt?)
        fun onTables(count: Int)
        fun onGesture(name: String)
        fun onSelectStart()
        fun onSelection(active: Boolean, dragging: Boolean, rect: Rect?, kind: String, next: String)
        fun onPasteMenu(x: Int, y: Int)
    }

    private var prompt: ApprovalPrompt? = null
    private var tables = 0
    private var selected = false

    private val callbacks = object : TerminalView.Callbacks {
        // Session-level: must work whether or not a screen is open.
        override fun onReady(cols: Int, rows: Int) = session.onTerminalSize(cols, rows)
        override fun onResize(cols: Int, rows: Int) = session.onTerminalSize(cols, rows)
        override fun onTermData(bytes: ByteArray) = session.send(bytes)
        override fun onModes(appCursor: Boolean, bracketedPaste: Boolean) {
            session.appCursor = appCursor
            session.bracketedPaste = bracketedPaste
        }
        override fun onPrompt(prompt: ApprovalPrompt?) {
            this@SessionTerminal.prompt = prompt
            session.activity.promptOnScreen = prompt != null
            session.onPrompt(prompt)
            ui?.onPrompt(prompt)
        }
        override fun onTables(count: Int) { tables = count; ui?.onTables(count) }
        override fun onBusy(busy: Boolean) { session.agentBusy = busy }
        override fun onSelection(active: Boolean, dragging: Boolean, rect: Rect?, kind: String, next: String) {
            selected = active
            ui?.onSelection(active, dragging, rect, kind, next)
        }

        // Screen-level: only meaningful while the terminal is on screen.
        override fun onTap() { ui?.onTap() }
        override fun onFontSize(size: Int) { ui?.onFontSize(size) }
        override fun onOpenUrl(url: String, confirm: Boolean) { ui?.onOpenUrl(url, confirm) }
        override fun onGesture(name: String) { ui?.onGesture(name) }
        override fun onSelectStart() { ui?.onSelectStart() }
        override fun onPasteMenu(x: Int, y: Int) { ui?.onPasteMenu(x, y) }
    }

    /** The view; it outlives any one terminal screen. */
    val view: TerminalView = create()

    /** What the terminal screen needs to know; null while no screen shows this session. */
    var ui: Ui? = null
        set(value) {
            field = value
            // A screen that (re)opens starts from the current state.
            value?.onPrompt(prompt)
            value?.onTables(tables)
            if (selected) view.clearSelectionText()
            view.setTermFocused(value != null)
        }

    init {
        session.attach { bytes -> app.mainExecutor.execute { view.write(bytes) } }
    }

    private fun create(): TerminalView {
        val host = app.hosts.get(session.host.id) ?: session.host
        // Application context: the view outlives any one Activity.
        return TerminalView(app).apply {
            bind(host.fontSize, host.fixedCols, callbacks)
            setLightTheme(dev.panoterm.ui.isLightTheme(app.settings.current.theme, app))
        }
    }

    fun destroy() {
        ui = null
        session.detach()
        view.destroy()
    }
}
