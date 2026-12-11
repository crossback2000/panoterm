package dev.panoterm.ui

import androidx.compose.ui.res.stringResource
import dev.panoterm.R
import android.content.ClipboardManager
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationSource
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.panoterm.App
import dev.panoterm.MainActivity
import dev.panoterm.term.ApprovalPrompt
import dev.panoterm.term.TermSession
import dev.panoterm.term.TerminalInputView
import dev.panoterm.term.TerminalView
import dev.panoterm.term.SessionTerminal
import androidx.core.net.toUri

/** Column presets for the wide viewport (0 = fit to screen). */


@Composable
fun TerminalScreen(
    app: App,
    session: TermSession,
    activity: MainActivity,
    onBack: () -> Unit,
    onSwitch: (TermSession) -> Unit,
) {
    val ctx = LocalContext.current
    val res = androidx.compose.ui.platform.LocalResources.current
    val view = LocalView.current
    val state by session.state.collectAsState()
    val message by session.message.collectAsState()
    val reconnectIn by session.reconnectIn.collectAsState()
    val noTmux by session.noTmux.collectAsState()
    var noTmuxDismissed by remember(session.id) { mutableStateOf(false) }
    var installTmuxAsk by remember { mutableStateOf(false) }
    val sessions by app.sessions.sessions.collectAsState()
    val settings by app.settings.values.collectAsState()

    var fontSize by remember(session.id) { mutableIntStateOf(app.hosts.get(session.host.id)?.fontSize ?: session.host.fontSize) }
    var ctrlOn by remember { mutableStateOf(false) }
    var altOn by remember { mutableStateOf(false) }
    /** In-app Hangul mode for hardware keys (Settings.appHangul). */
    var hangulOn by remember { mutableStateOf(false) }
    var showTmux by remember(session.id) { mutableStateOf(session.host.tmux) }
    var prompt by remember { mutableStateOf<ApprovalPrompt?>(null) }
    var portsOpen by remember { mutableStateOf(false) }
    var confirmUrl by remember { mutableStateOf<String?>(null) }
    var pendingPaste by remember { mutableStateOf<String?>(null) }
    var sessionMenu by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var paletteOpen by remember { mutableStateOf(false) }
    var composerOpen by remember { mutableStateOf(false) }
    var filesOpen by remember { mutableStateOf(false) }
    var searchOpen by remember(session.id) { mutableStateOf(false) }
    var hasSelection by remember { mutableStateOf(false) }
    val snippets by app.snippets.items.collectAsState()

    @Composable
    fun MenuItem(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, action: () -> Unit) =
        DropdownMenuItem(
            text = { Text(label) },
            leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp)) },
            onClick = { menuOpen = false; action() },
        )

    // The terminal belongs to the session and outlives this screen (see SessionTerminal).
    val terminal = remember(session.id) { app.sessions.terminal(session) }
    val termView = terminal.view
    val lightTheme = !pano.dark
    LaunchedEffect(termView, lightTheme) { termView.setLightTheme(lightTheme) }
    val toolbar = remember { TermToolbar() }
    val input = remember(session.id) { TerminalInputView(ctx) }
    val main = remember { Handler(Looper.getMainLooper()) }
    val completer = remember(session.id) {
        dev.panoterm.term.Completer(session) { cb -> terminal.view.inputContext(cb) }.apply {
            enabled = { app.settings.current.autocomplete }
        }
    }
    val suggestions by completer.suggestions.collectAsState()
    val search = remember(session.id) { ScrollbackSearch(session) { terminal.view } }

    fun closeSearch() {
        search.close()
        searchOpen = false
    }
    val suggestAnchor by completer.anchor.collectAsState()

    fun persist(f: (dev.panoterm.data.Host) -> dev.panoterm.data.Host) {
        app.hosts.get(session.host.id)?.let { app.hosts.upsert(f(it)) }
    }

    fun changeFont(delta: Int) {
        fontSize = (fontSize + delta).coerceIn(TerminalView.FONT_MIN, TerminalView.FONT_MAX)
        termView.setFontSize(fontSize)
        persist { it.copy(fontSize = fontSize) }
    }


    /**
     * Pastes [text], but asks first when it has several lines and the program isn't in bracketed
     * paste mode: then every line runs as a command the moment it arrives, which a copied
     * snippet (or a clipboard another app or a server filled) may not be meant to do.
     */
    fun guardedPaste(text: String) {
        if (TermSession.runsLines(text, session.bracketedPaste)) pendingPaste = text
        else { input.settle(); session.paste(text) }
    }

    fun paste() {
        val cm = ctx.getSystemService(ClipboardManager::class.java)
        val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString()
        if (!text.isNullOrEmpty()) guardedPaste(text)
    }

    fun copySelection() {
        termView.selectionText { t ->
            if (t.isNotBlank()) {
                ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(TermSession.sensitiveClip("terminal", t.trimEnd()))
                Toast.makeText(ctx, res.getString(R.string.copied), Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Types the selected text at the prompt (no clipboard involved). */
    fun typeSelection() {
        termView.selectionText { t ->
            if (t.isNotBlank()) { input.settle(); session.paste(t.trimEnd()) }
            termView.clearSelectionText()
        }
    }

    /** Checks the clipboard's description only: reading the content would show Android's "pasted" notice. */
    fun clipboardHasText(): Boolean {
        val d = ctx.getSystemService(ClipboardManager::class.java).primaryClipDescription ?: return false
        return d.hasMimeType("text/*")
    }

    var topBarEdit by remember { mutableStateOf(false) }

    fun openUrl(url: String) {
        if (!dev.panoterm.term.TerminalView.isWebUrl(url)) return
        runCatching {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
        }
    }

    /** Uploads the picked files one after another, typing each path in as it lands. */
    fun uploadUris(uris: List<android.net.Uri>, done: Int = 0, fallbackName: (String?) -> String) {
        val uri = uris.firstOrNull() ?: return
        val (name, size) = displayNameAndSize(ctx, uri)
        session.upload(name ?: fallbackName(ctx.contentResolver.getType(uri)), size, { ctx.contentResolver.openInputStream(uri) }) { r ->
            r.onSuccess { path ->
                input.settle()
                session.send("$path ")
                if (uris.size == 1) {
                    val msg = if (done == 0) res.getString(R.string.upload_done)
                    else res.getQuantityString(R.plurals.upload_done_many, done + 1, done + 1)
                    Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                }
            }.onFailure {
                val msg = if (it is TermSession.TransferCancelled) res.getString(R.string.transfer_cancelled)
                else res.getString(R.string.upload_failed, it.message ?: it.toString())
                Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
            }
            // A cancel or failure stops the rest of the batch too.
            if (r.isSuccess) uploadUris(uris.drop(1), done + 1, fallbackName)
        }
    }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        uploadUris(uris) { mime ->
            "image." + (mime ?: "image/png").substringAfter('/').substringBefore(';').replace("jpeg", "jpg").ifBlank { "png" }
        }
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uploadUris(uris) { mime ->
            val ext = mime?.let { android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
            if (ext != null) "file.$ext" else "file"
        }
    }

    // Shared from another app: upload / paste once the session is connected.
    val incoming by session.incoming.collectAsState()
    LaunchedEffect(incoming, state) {
        val inc = incoming ?: return@LaunchedEffect
        if (state != TermSession.State.CONNECTED) return@LaunchedEffect
        session.incoming.value = null
        if (inc.uris.isNotEmpty()) {
            uploadUris(inc.uris) { mime ->
                val ext = mime?.let { android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
                if (ext != null) "file.$ext" else "file"
            }
        } else if (!inc.text.isNullOrEmpty()) {
            guardedPaste(inc.text)
        }
    }

    fun imagePickerLaunch() = imagePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))

    fun runTopAction(id: String) {
        when (id) {
            "palette" -> paletteOpen = true
            "compose" -> composerOpen = true
            "image" -> imagePickerLaunch()
            "attach" -> filePicker.launch(arrayOf("*/*"))
            "ports" -> portsOpen = true
            "files" -> filesOpen = true
            "search" -> if (searchOpen) closeSearch() else searchOpen = true
            "paste" -> paste()
            "tmux" -> showTmux = !showTmux
            "keyboard" -> input.showKeyboard()
            "close" -> { app.sessions.close(session); onBack() }
        }
    }

    /** App shortcuts on the K380. Ctrl+Shift+- is left alone (Ctrl+_ = undo in Claude Code). */
    fun shortcut(e: KeyEvent): Boolean {
        val cs = e.isCtrlPressed && e.isShiftPressed && !e.isAltPressed
        val ca = e.isCtrlPressed && e.isAltPressed
        return when {
            cs && e.keyCode == KeyEvent.KEYCODE_V -> { paste(); true }
            cs && e.keyCode == KeyEvent.KEYCODE_C -> { copySelection(); true }
            cs && e.keyCode == KeyEvent.KEYCODE_P -> { paletteOpen = true; true }
            cs && e.keyCode == KeyEvent.KEYCODE_K -> { composerOpen = true; true }
            cs && e.keyCode == KeyEvent.KEYCODE_E -> { filesOpen = true; true }
            cs && e.keyCode == KeyEvent.KEYCODE_S -> { searchOpen = true; true }
            ca && (e.keyCode == KeyEvent.KEYCODE_EQUALS || e.keyCode == KeyEvent.KEYCODE_PLUS || e.keyCode == KeyEvent.KEYCODE_NUMPAD_ADD) -> { changeFont(+1); true }
            ca && (e.keyCode == KeyEvent.KEYCODE_MINUS || e.keyCode == KeyEvent.KEYCODE_NUMPAD_SUBTRACT) -> { changeFont(-1); true }
            ca && e.keyCode == KeyEvent.KEYCODE_T -> { showTmux = !showTmux; true }
            e.isCtrlPressed && e.keyCode == KeyEvent.KEYCODE_TAB -> {
                app.sessions.next(session, if (e.isShiftPressed) -1 else 1)?.let(onSwitch); true
            }
            else -> false
        }
    }

    DisposableEffect(session.id) {
        input.onBytes = { b ->
            session.send(b)
            completer.onUserInput(b)
        }
        input.appCursor = { session.appCursor }
        input.onShortcut = ::shortcut
        // Drawn at the cursor by the page itself: no bar, nothing moves while typing Korean.
        input.onComposing = { terminal.view.setComposition(it) }
        input.onPaste = { guardedPaste(it) }
        input.onPasteRequest = { paste() }
        input.onStickyChanged = { c, a -> ctrlOn = c; altOn = a }
        input.onHangulChanged = { hangulOn = it }
        hangulOn = input.hangulMode
        input.settings = { app.settings.current }

        terminal.ui = object : SessionTerminal.Ui {
            override fun onTap() { toolbar.hide(); input.showKeyboard() }
            override fun onFontSize(size: Int) {
                fontSize = size
                persist { it.copy(fontSize = size) }
            }
            override fun onOpenUrl(url: String, confirm: Boolean) { if (confirm) confirmUrl = url else openUrl(url) }
            override fun onPrompt(p: ApprovalPrompt?) { prompt = p }
            override fun onSelectStart() {
                toolbar.hide()
                view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            }
            override fun onSelection(active: Boolean, dragging: Boolean, rect: android.graphics.Rect?, kind: String, next: String) {
                hasSelection = active
                if (!active || dragging || rect == null) { toolbar.hide(); return }
                val items = mutableListOf<Pair<String, () -> Unit>>(
                    res.getString(R.string.copy) to { copySelection(); terminal.view.clearSelectionText() },
                )
                if (clipboardHasText()) items += res.getString(R.string.key_paste) to { terminal.view.clearSelectionText(); paste() }
                // Typing back what is already in the input box makes no sense.
                if (kind != "input") items += res.getString(R.string.sel_type) to { typeSelection() }
                // The next, larger selection, named after what it selects.
                val nextLabel = when (next) {
                    "sentence" -> R.string.sel_sentence
                    "paragraph" -> R.string.sel_paragraph
                    "block" -> R.string.sel_block
                    "all" -> R.string.select_all
                    else -> null
                }
                if (nextLabel != null) items += res.getString(nextLabel) to { terminal.view.expandSelection() }
                toolbar.show(terminal.view, rect, items)
            }
            override fun onPasteMenu(x: Int, y: Int) {
                view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                if (clipboardHasText()) toolbar.show(terminal.view, android.graphics.Rect(x, y - 8, x + 1, y + 8), listOf(res.getString(R.string.key_paste) to { paste() }))
                else Toast.makeText(ctx, res.getString(R.string.clipboard_empty), Toast.LENGTH_SHORT).show()
            }
            override fun onGesture(name: String) {
                // Two-finger swipe left = Esc (interrupt Claude).
                if (name == "swipe-left" && app.settings.current.twoFingerEsc) {
                    input.settle()
                    session.send("\u001b")
                    view.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                    Toast.makeText(ctx, "Esc", Toast.LENGTH_SHORT).show()
                }
            }
        }
        activity.keyTarget = input
        app.visibleSessionId = session.id
        input.requestFocus()

        onDispose {
            search.close() // tmux would stay in copy mode and take the next keys as commands
            completer.dispose()
            terminal.view.setComposition("")
            toolbar.hide()
            terminal.ui = null
            // Only take the view off this screen: the terminal lives on with the session.
            terminal.view.let { v -> (v.parent as? android.view.ViewGroup)?.removeView(v) }
            if (activity.keyTarget === input) activity.keyTarget = null
            if (app.visibleSessionId == session.id) app.visibleSessionId = null
        }
    }

    // While the file browser, the search row or the top bar editor is open, hardware keys go
    // there, not to the terminal.
    val textFieldOpen = filesOpen || searchOpen || topBarEdit
    DisposableEffect(textFieldOpen) {
        if (textFieldOpen) {
            if (activity.keyTarget === input) activity.keyTarget = null
        }
        onDispose {
            if (textFieldOpen) {
                activity.keyTarget = input
                input.requestFocus()
            }
        }
    }

    // The terminal counts as focused (solid blinking cursor, focus reports to programs that ask)
    // while this screen is shown and the app is in front.
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, session.id) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            when (e) {
                androidx.lifecycle.Lifecycle.Event.ON_START -> termView.setTermFocused(true)
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> termView.setTermFocused(false)
                else -> {}
            }
        }
        lifecycle.addObserver(obs)
        onDispose { lifecycle.removeObserver(obs) }
    }

    DisposableEffect(settings.keepScreenOn) {
        view.keepScreenOn = settings.keepScreenOn
        onDispose { view.keepScreenOn = false }
    }

    Box(Modifier.fillMaxSize().background(pano.screen)) {
        Column(Modifier.fillMaxSize()) {
            // ---------------- top bar
            // The user picks which actions are icons here (상단 아이콘 편집); the rest live in ⋮.
            val pinned = topActionsFor(settings.topBar)
            TerminalTopBar(
                title = session.host.title + (session.label?.let { " · $it" } ?: ""),
                subtitle = when (state) {
                    TermSession.State.CONNECTED -> session.host.user + "@" + session.host.address
                    TermSession.State.CLOSED -> stringResource(R.string.state_closed)
                    else -> stringResource(R.string.state_connecting)
                },
                state = state,
                hangulOn = hangulOn,
                switchable = sessions.size > 1,
                pinned = pinned,
                tmuxShown = showTmux,
                onBack = onBack,
                onTitle = { sessionMenu = true },
                onAction = ::runTopAction,
                onMore = { menuOpen = true },
                titleMenu = {
                    DropdownMenu(expanded = sessionMenu, onDismissRequest = { sessionMenu = false }) {
                        sessions.forEach { s ->
                            DropdownMenuItem(
                                text = { Text(s.host.title + (s.label?.let { " · $it" } ?: "")) },
                                leadingIcon = {
                                    val ag by s.agent.collectAsState()
                                    StateDot(ag, if (s.id == session.id) 10 else 8)
                                },
                                onClick = { sessionMenu = false; if (s.id != session.id) onSwitch(s) },
                            )
                        }
                    }
                },
                moreMenu = {
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        ALL_TOP_ACTIONS.filter { a -> pinned.none { it.id == a.id } }.forEach { a ->
                            val label = when (a.id) {
                                "tmux" -> stringResource(if (showTmux) R.string.tmux_row_hide else R.string.tmux_row_show)
                                else -> a.label
                            }
                            MenuItem(label, a.icon) { runTopAction(a.id) }
                        }
                        androidx.compose.material3.HorizontalDivider()
                        MenuItem(stringResource(R.string.topbar_edit), Icons.Rounded.Tune) { topBarEdit = true }
                    }
                },
            )

            if (settings.agentTabs) AgentTabs(sessions, session, onSwitch)

            if (noTmux && !noTmuxDismissed) {
                androidx.compose.runtime.LaunchedEffect(Unit) { showTmux = false } // tmux keys would just type letters
                Banner(pano.warnBg, pano.onWarn, Icons.Rounded.WarningAmber, stringResource(R.string.no_tmux_banner)) {
                    TextButton(onClick = { installTmuxAsk = true }) { Text(stringResource(R.string.tmux_install_short)) }
                    TextButton(onClick = { noTmuxDismissed = true }) { Text(stringResource(R.string.close)) }
                }
            }

            androidx.compose.animation.AnimatedVisibility(
                visible = state == TermSession.State.CONNECTING || state == TermSession.State.IDLE,
                enter = bannerEnter, exit = bannerExit,
            ) {
                Row(
                    Modifier.fillMaxWidth().background(pano.panel).padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    StateDot(dev.panoterm.term.AgentState.WORKING, 8)
                    Text(
                        stringResource(R.string.connecting_to, session.host.user + "@" + session.host.address),
                        color = pano.fgMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 10.dp),
                    )
                }
            }
            androidx.compose.animation.AnimatedVisibility(visible = state == TermSession.State.CLOSED, enter = bannerEnter, exit = bannerExit) {
                Banner(
                    pano.dangerBg, pano.onDanger, Icons.Rounded.CloudOff,
                    (message ?: stringResource(R.string.disconnected)) + (reconnectIn?.let { stringResource(R.string.reconnect_in, it) } ?: ""),
                ) {
                    TextButton(onClick = { session.connect() }) { Text(stringResource(R.string.connect_now)) }
                }
            }

            // Terminal + key bar follow the soft keyboard: moved with its animation every
            // frame, resized once (see followKeyboard). Clipped so rows moved up go under the
            // top bar instead of over it.
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
            Column(Modifier.fillMaxSize().followKeyboard()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                // The session's terminal view is moved into this screen while it is open.
                AndroidView(
                    factory = { c -> android.widget.FrameLayout(c) },
                    update = { box ->
                        if (termView.parent !== box) {
                            (termView.parent as? android.view.ViewGroup)?.removeView(termView)
                            box.removeAllViews()
                            box.addView(termView)
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
                // Invisible focus holder for keyboard input.
                AndroidView(factory = { input }, modifier = Modifier.size(1.dp))
                // The approval bar is drawn over the terminal instead of taking layout height:
                // resizing the terminal makes Claude Code repaint its whole screen. The page
                // shifts its rows up by this height so the input line stays visible.
                Column(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .onSizeChanged { termView.setBottomInset(it.height) },
                ) {
                    if (searchOpen) SearchBar(search, onClose = ::closeSearch)
                    // Springs up from the key bar; keeps the last prompt on screen while it leaves.
                    var shown by remember { mutableStateOf<ApprovalPrompt?>(null) }
                    prompt?.let { shown = it }
                    androidx.compose.animation.AnimatedVisibility(
                        visible = prompt != null && settings.approvalOverlay,
                        enter = androidx.compose.animation.slideInVertically(motionSpring()) { it } + androidx.compose.animation.fadeIn(),
                        exit = androidx.compose.animation.slideOutVertically(androidx.compose.animation.core.tween(160)) { it } +
                            androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(160)),
                    ) {
                        val p = shown ?: return@AnimatedVisibility
                        ApprovalBar(
                            p,
                            onChoose = { n -> input.settle(); session.send(n) },
                            onEsc = { input.settle(); session.send("\u001b") },
                            onNext = { input.settle(); session.send("\u001b[C") },
                        )
                    }
                }

                // Autocomplete floats right next to the line being typed (above it, or below
                // when there is no room) and never moves the screen.
                if (settings.autocomplete && suggestions.isNotEmpty()) {
                    NextToCursor(suggestAnchor) {
                        SuggestionBar(suggestions) { s ->
                            input.settle()
                            session.send(s.insert)
                            completer.onUserInput(s.insert.toByteArray()) // look again (e.g. inside the chosen folder)
                        }
                    }
                }
            }

            KeyBar(keys = keysFor(settings.keyBar), showTmux = showTmux, ctrlOn = ctrlOn, altOn = altOn) { k ->
                when (k) {
                    is BarKey.Text -> input.sendText(k.text)
                    is BarKey.Raw -> input.sendRaw(k.bytes)
                    is BarKey.Code -> input.sendKeyCode(k.keyCode, k.shift)
                    is BarKey.Toggle -> if (k.ctrl) input.toggleCtrl() else input.toggleAlt()
                    is BarKey.Palette -> paletteOpen = true
                    is BarKey.Pad -> {}
                }
            }
            }
            }
        }

        if (filesOpen) {
            FileBrowser(
                session = session,
                fontSize = fontSize,
                onInsertPath = { p -> input.settle(); session.paste(p) },
                onClose = { filesOpen = false },
            )
        }

        if (topBarEdit) {
            androidx.activity.compose.BackHandler { topBarEdit = false }
            TopBarEditorScreen(app) { topBarEdit = false }
        }

        // Over both the terminal's and the file browser's top bars.
        TransferBar(session, Modifier.align(Alignment.TopCenter).padding(top = 44.dp))
    }

    if (portsOpen) PortsDialog(session) { portsOpen = false }
    pendingPaste?.let { text ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pendingPaste = null },
            title = { Text(stringResource(R.string.paste_multi_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.paste_multi_text), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        text.trimEnd(),
                        color = MaterialTheme.colorScheme.onSurface,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        fontSize = 12.sp,
                        maxLines = 8,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            },
            confirmButton = { TextButton(onClick = { pendingPaste = null; input.settle(); session.paste(text) }) { Text(stringResource(R.string.key_paste)) } },
            dismissButton = { TextButton(onClick = { pendingPaste = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    confirmUrl?.let { url ->
        val uri = url.toUri()
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmUrl = null },
            title = { Text(stringResource(R.string.open_link)) },
            text = {
                Column {
                    // The host is what decides where this goes; the link's on-screen text may say otherwise.
                    Text(uri.host ?: url, color = MaterialTheme.colorScheme.onSurface, fontSize = 18.sp)
                    Text(url, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, maxLines = 6, overflow = TextOverflow.Ellipsis)
                }
            },
            confirmButton = { TextButton(onClick = { confirmUrl = null; openUrl(url) }) { Text(stringResource(R.string.open)) } },
            dismissButton = { TextButton(onClick = { confirmUrl = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (installTmuxAsk) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { installTmuxAsk = false },
            title = { Text(stringResource(R.string.tmux_install_title)) },
            text = {
                Text(
                    stringResource(R.string.tmux_install_text),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    installTmuxAsk = false
                    noTmuxDismissed = true
                    val name = session.host.tmuxSession.ifBlank { "main" }.replace(Regex("[^A-Za-z0-9_.-]"), "_")
                    val s = app.sessions.openExtra(session.host, TermSession.installTmuxCommand(name), res.getString(R.string.tmux_install_short))
                    onSwitch(s)
                }) { Text(stringResource(R.string.install_now_btn)) }
            },
            dismissButton = { TextButton(onClick = { installTmuxAsk = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (paletteOpen) {
        CommandPalette(snippets, onDismiss = { paletteOpen = false }) { s ->
            paletteOpen = false
            input.settle()
            if (s.submit) session.submit(s.text) else session.paste(s.text)
        }
    }
    if (composerOpen) {
        ComposerDialog(app.drafts, session.host.id, onDismiss = { composerOpen = false }) { text, enter ->
            composerOpen = false
            input.settle()
            // A long paste takes the program a moment to take in before Enter means "submit".
            if (enter) session.submit(text, delayMs = 150) else session.paste(text)
        }
    }
}

/**
 * Keeps the bottom of this content on top of the soft keyboard the way chat apps do
 * (developer.android.com, "Synchronize animation with the software keyboard"):
 *  - layout height changes once per keyboard animation, never per frame: it uses the smaller
 *    of the animation's start and end keyboard heights. Opening resizes when the animation
 *    ends, closing resizes when it starts, so the content is never shorter than the space
 *    above the keyboard and no gap shows.
 *  - every frame, the content is moved up by the rest of the current keyboard height
 *    (draw-only translation, no layout and no terminal resize).
 * One resize per animation means one SIGWINCH and one repaint for the program on the server.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Modifier.followKeyboard(): Modifier {
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    // The root already pads for the navigation bar, which the IME insets include.
    val nav = WindowInsets.navigationBars.getBottom(density)
    val settled = (minOf(WindowInsets.imeAnimationSource.getBottom(density), WindowInsets.imeAnimationTarget.getBottom(density)) - nav)
        .coerceAtLeast(0)
    return this
        .graphicsLayer { translationY = -((ime.getBottom(density) - nav).coerceAtLeast(0) - settled).coerceAtLeast(0).toFloat() }
        .padding(bottom = with(density) { settled.toDp() })
}

/**
 * Places [content] (full width) just above the cursor row [anchor] (view pixels), or just
 * below it when there is no room above. Unknown anchor: at the bottom.
 */
@Composable
private fun NextToCursor(anchor: IntRange?, content: @Composable () -> Unit) {
    androidx.compose.ui.layout.Layout(content = content, modifier = Modifier.fillMaxSize()) { measurables, c ->
        val p = measurables.first().measure(c.copy(minWidth = c.maxWidth, minHeight = 0))
        val y = when {
            anchor == null -> c.maxHeight - p.height
            anchor.first - p.height >= 0 -> anchor.first - p.height
            else -> (anchor.last).coerceAtMost(c.maxHeight - p.height)
        }.coerceAtLeast(0)
        layout(c.maxWidth, c.maxHeight) { p.place(0, y) }
    }
}

/**
 * The terminal's top bar: back, connection light, title (tap to switch sessions when there are
 * several), the pinned action icons and ⋮. [titleMenu] and [moreMenu] are the dropdowns
 * anchored to the title and to ⋮.
 */
@Composable
fun TerminalTopBar(
    title: String,
    subtitle: String = "",
    state: TermSession.State,
    hangulOn: Boolean,
    switchable: Boolean,
    pinned: List<TopAction>,
    tmuxShown: Boolean,
    onBack: () -> Unit,
    onTitle: () -> Unit,
    onAction: (String) -> Unit,
    onMore: () -> Unit,
    titleMenu: @Composable () -> Unit = {},
    moreMenu: @Composable () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().background(pano.bar).height(44.dp).padding(end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ToolIcon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back), onClick = onBack)
        // Title takes whatever is left; the action buttons always stay visible. The session
        // name leads; the connection (state light, user@host) sits under it.
        Box(Modifier.weight(1f)) {
            Column(
                Modifier.padding(start = 4.dp, end = 4.dp).then(if (switchable) Modifier.clickableNoFocus(onTitle) else Modifier),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        title, color = pano.fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, lineHeight = 18.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                    )
                    if (switchable) Icon(Icons.Rounded.ArrowDropDown, contentDescription = null, tint = pano.dim, modifier = Modifier.size(18.dp))
                    if (hangulOn) {
                        Text(
                            stringResource(R.string.hangul_indicator), color = pano.onPrimarySoft, fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
                            lineHeight = 12.sp,
                            modifier = Modifier.padding(start = 6.dp).clip(RoundedCornerShape(50)).background(pano.primarySoft)
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                    }
                }
                if (subtitle.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val dot by androidx.compose.animation.animateColorAsState(
                            when (state) {
                                TermSession.State.CONNECTED -> Brand.Ok
                                TermSession.State.CLOSED -> Brand.Danger
                                else -> Brand.Waiting
                            },
                            label = "state",
                        )
                        StatusDot(dot, size = 6.dp)
                        Text(
                            subtitle, color = pano.fgMuted, fontSize = 11.sp, lineHeight = 14.sp,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 5.dp),
                        )
                    }
                }
            }
            titleMenu()
        }
        pinned.forEach { a ->
            val on = a.id == "tmux" && tmuxShown
            // Secondary to the title: the dimmer tint, the accent only for a toggle that is on.
            ToolIcon(a.icon, a.label, tint = if (on) pano.accent else pano.dim) { onAction(a.id) }
        }
        Box {
            ToolIcon(Icons.Rounded.MoreVert, stringResource(R.string.more), onClick = onMore)
            moreMenu()
        }
    }
}

/** A full-width notice under the top bar: icon, message, actions. */
@Composable
private fun Banner(bg: Color, fg: Color, icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, actions: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(bg).padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
        Text(text, color = fg, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(start = 10.dp))
        actions()
    }
}

/** Tap handler that never takes focus (keeps the soft keyboard attached to the terminal). */
private fun Modifier.clickableNoFocus(onClick: () -> Unit): Modifier =
    this.then(Modifier.pointerInput(Unit) { detectTapGestures { onClick() } })

/**
 * Android's floating text toolbar (the one text fields show for a selection) for the terminal's
 * selection and for paste. Shown over [rect] (view pixels of the anchor view).
 */
private class TermToolbar {
    private var mode: android.view.ActionMode? = null
    private val rect = android.graphics.Rect()
    private var titles: List<String> = emptyList()

    fun show(anchor: android.view.View, r: android.graphics.Rect, items: List<Pair<String, () -> Unit>>) {
        rect.set(r)
        val m = mode
        if (m != null && titles == items.map { it.first }) { m.invalidateContentRect(); return }
        hide()
        titles = items.map { it.first }
        mode = anchor.startActionMode(object : android.view.ActionMode.Callback2() {
            override fun onCreateActionMode(m: android.view.ActionMode, menu: android.view.Menu): Boolean {
                items.forEachIndexed { i, (title, _) -> menu.add(0, i, i, title) }
                return true
            }
            override fun onPrepareActionMode(m: android.view.ActionMode, menu: android.view.Menu) = false
            override fun onActionItemClicked(m: android.view.ActionMode, item: android.view.MenuItem): Boolean {
                val action = items.getOrNull(item.itemId)?.second
                m.finish()
                action?.invoke()
                return true
            }
            override fun onDestroyActionMode(m: android.view.ActionMode) { if (mode === m) mode = null }
            override fun onGetContentRect(m: android.view.ActionMode, view: android.view.View, outRect: android.graphics.Rect) {
                outRect.set(rect)
            }
        }, android.view.ActionMode.TYPE_FLOATING)
    }

    fun hide() { mode?.let { mode = null; it.finish() } }
}

/** The app's motion spring: quick, settles with a hint of overshoot (Material 3 expressive "spatial" spec). */
internal fun <T> motionSpring() = androidx.compose.animation.core.spring<T>(dampingRatio = 0.8f, stiffness = 380f)

private val bannerEnter = androidx.compose.animation.expandVertically(motionSpring()) + androidx.compose.animation.fadeIn()
private val bannerExit = androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.tween(160)) + androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(160))
