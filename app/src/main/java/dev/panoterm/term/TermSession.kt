package dev.panoterm.term

import dev.panoterm.str
import dev.panoterm.R
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Handler
import android.os.Looper
import core.ConnectOptions
import core.Core
import core.HostKeyVerifier
import core.Session
import core.SessionListener
import dev.panoterm.App
import dev.panoterm.Notifier
import dev.panoterm.data.Host
import dev.panoterm.data.KnownHosts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Host-key confirmation shown by the UI while the SSH handshake waits. */
data class HostKeyPrompt(
    val hostPort: String,
    val keyType: String,
    val fingerprint: String,
    val changed: Boolean,
    /** Fingerprint of the key saved before, shown next to the new one when [changed]. */
    val oldFingerprint: String? = null,
    val result: CompletableFuture<Boolean> = CompletableFuture(),
)

/** A user-auth-bound hardware key waits for this check before it signs [signature]. */
class KeyAuthPrompt(
    val keyName: String,
    val signature: java.security.Signature,
    val result: CompletableFuture<Boolean> = CompletableFuture(),
)

object Prompts {
    val hostKey = MutableStateFlow<HostKeyPrompt?>(null)
    val keyAuth = MutableStateFlow<KeyAuthPrompt?>(null)
}

/** Fixed-size ring buffer: output that arrives before the session's terminal exists. */
/** What another app shared to PanoTerm ("Share" menu): files to upload, or text to paste. */
class Incoming(val uris: List<android.net.Uri>, val text: String?)

class ByteRing(private val cap: Int) {
    private val data = ByteArray(cap)
    private var start = 0
    private var size = 0

    fun write(src0: ByteArray) {
        var src = src0
        if (src.size >= cap) {
            src = src.copyOfRange(src.size - cap, src.size)
            start = 0; size = 0
        }
        val overflow = size + src.size - cap
        if (overflow > 0) {
            start = (start + overflow) % cap
            size -= overflow
        }
        val pos = (start + size) % cap
        val first = minOf(src.size, cap - pos)
        System.arraycopy(src, 0, data, pos, first)
        if (src.size > first) System.arraycopy(src, first, data, 0, src.size - first)
        size += src.size
    }

    fun snapshot(): ByteArray {
        val out = ByteArray(size)
        val first = minOf(size, cap - start)
        System.arraycopy(data, start, out, 0, first)
        if (size > first) System.arraycopy(data, 0, out, first, size - first)
        return out
    }
}

data class PortForward(val remoteHost: String, val remotePort: Int, val localPort: Int)

class TermSession(
    host0: Host,
    private val app: App,
    /** Command for the first connect only (e.g. the tmux installer); reconnects use the normal one. */
    private var oneShotCommand: String? = null,
    /** Shown after the host title in tabs, e.g. "tmux 설치". */
    val label: String? = null,
) {
    enum class State { IDLE, CONNECTING, CONNECTED, CLOSED }

    val id: String = UUID.randomUUID().toString()

    @Volatile var host: Host = host0
        private set

    private val _state = MutableStateFlow(State.IDLE)
    val state: StateFlow<State> = _state
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message
    private val _forwards = MutableStateFlow<List<PortForward>>(emptyList())
    val forwards: StateFlow<List<PortForward>> = _forwards
    /** Seconds until the next automatic reconnect, or null. */
    private val _reconnectIn = MutableStateFlow<Int?>(null)
    val reconnectIn: StateFlow<Int?> = _reconnectIn
    /** Host is set to use tmux but the server had no tmux: work will not survive a disconnect. */
    private val _noTmux = MutableStateFlow(false)
    val noTmux: StateFlow<Boolean> = _noTmux

    /** Output-based activity of this session (see [ActivityTracker]). */
    val activity = ActivityTracker()
    private val _agent = MutableStateFlow(AgentState.OFFLINE)
    /** What the agent(s) in this session are doing, for the status tabs (updated every second). */
    val agent: StateFlow<AgentState> = _agent
    private val _windows = MutableStateFlow<List<TmuxWindow>>(emptyList())
    /** The tmux windows of this session with their state (empty without tmux or before the first poll). */
    val windows: StateFlow<List<TmuxWindow>> = _windows
    private val poller = Executors.newSingleThreadExecutor()
    @Volatile private var polling = false
    private var lastPoll = 0L
    private var pollFailures = 0

    @Volatile var appCursor = false
    @Volatile var bracketedPaste = false

    @Volatile private var go: Session? = null
    @Volatile private var generation = 0
    private val lock = Any()
    /** Output until the terminal is attached (normally just the first "connecting" lines). */
    private var early: ByteRing? = ByteRing(256 shl 10)
    private var sink: ((ByteArray) -> Unit)? = null
    private val writer = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var cols = 80
    private var rows = 24

    /** True once the user has connected successfully and hasn't disconnected: drives auto-reconnect. */
    @Volatile private var wantConnected = false
    private var attempt = 0
    private var reconnectTask: Runnable? = null
    private var lastNotify = 0L
    private val done = DoneDetector()
    /** Claude Code's spinner is on screen (set by the session's terminal). */
    @Volatile var agentBusy = false

    private val scanner = OutputScanner(
        onBell = {
            activity.onAttention()
            if (app.settings.current.notifyOnBell) notifyUser(host.title, str(R.string.notify_bell))
        },
        onNotify = { title, body ->
            activity.onAttention()
            notifyUser(title.ifBlank { host.title }, body.ifBlank { str(R.string.notify_default) })
        },
        onClipboard = { text ->
            if (app.settings.current.remoteClipboard) main.post {
                app.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(sensitiveClip("remote", text))
                // Android 13+ shows its own "copied" confirmation; earlier versions show nothing.
                if (android.os.Build.VERSION.SDK_INT < 33) {
                    android.widget.Toast.makeText(app, str(R.string.clipboard_from_server), android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        },
        onNoTmux = { _noTmux.value = true },
    )

    fun updateHost(h: Host) {
        if (h.id == host.id) host = h
    }

    // ---- output ----

    private fun emit(b: ByteArray) = synchronized(lock) {
        val s = sink
        if (s != null) s(b) else early?.write(b)
    }

    private fun note(text: String) = emit("\r\n\u001b[33m[PanoTerm] $text\u001b[0m\r\n".toByteArray())

    /**
     * Connects the session's terminal (once, for the session's lifetime): hands over output that
     * arrived before it, then streams all new output to [s].
     */
    fun attach(s: (ByteArray) -> Unit) = synchronized(lock) {
        early?.snapshot()?.takeIf { it.isNotEmpty() }?.let(s)
        early = null
        sink = s
    }

    /** The terminal is gone (session closed): drop further output. */
    fun detach() = synchronized(lock) { sink = null }

    /** The approval prompt on this session's screen (set by its terminal), or null. */
    @Volatile var prompt: ApprovalPrompt? = null
        private set
    /** Title and text of the last notification, kept so buttons can be added to it later. */
    @Volatile private var lastNote: Pair<String, String>? = null

    private fun looking() = app.isForeground && app.visibleSessionId == id

    private fun notifyUser(title: String, body: String) {
        val now = System.currentTimeMillis()
        if (now - lastNotify < 4000) return
        // Only when the user is not already looking at this session.
        if (looking()) return
        lastNotify = now
        lastNote = title to body
        Notifier.agent(app, id, title, body, prompt, actions = app.settings.current.notifyActions)
    }

    /**
     * The terminal found an approval prompt on screen (or it went away). With notification
     * actions on, the user gets its choices as buttons: added silently to a notification that is
     * already showing (Claude Code's hook usually fires first), else as a new notification.
     */
    fun onPrompt(p: ApprovalPrompt?) {
        val old = prompt
        prompt = p
        if (p?.key == old?.key || !app.settings.current.notifyActions || looking()) return
        val showing = Notifier.isShowing(app, id)
        when {
            showing -> {
                val (t, b) = lastNote ?: (host.title to (p?.question ?: str(R.string.notify_default)))
                Notifier.agent(app, id, t, b, p, actions = true, silent = true)
            }
            p != null -> notifyUser(host.title, p.question.ifBlank { str(R.string.notify_prompt) })
        }
    }

    // ---- input ----

    /**
     * Typed input (keys, paste, buttons). A swipe scrolls tmux history in tmux copy mode, which
     * would swallow keys as its own commands: so while copy mode shows, `q` leaves it first and
     * the input reaches the program. Esc alone only leaves copy mode.
     */
    fun send(b: ByteArray) {
        if (b.isEmpty()) return
        onTyped?.invoke()
        if (tmuxCopyMode && !copyModeExitSent && tmuxName() != null) {
            copyModeExitSent = true
            reply(if (b.size == 1 && b[0] == 0x1b.toByte()) byteArrayOf('q'.code.toByte()) else byteArrayOf('q'.code.toByte()) + b)
            return
        }
        reply(b)
    }

    /** Bytes for the program as they are: replies and mouse reports from the terminal, and [send]. */
    fun reply(b: ByteArray) {
        if (b.isEmpty()) return
        activity.onInput()
        writer.execute { runCatching { go?.write(b) } }
    }

    /** Called on typed input (any thread): the terminal view leaves its history view. */
    @Volatile var onTyped: (() -> Unit)? = null

    /** tmux copy mode is on screen (reported by the terminal view). Main thread. */
    var tmuxCopyMode = false
        set(value) { field = value; if (!value) copyModeExitSent = false }

    /** `q` already went out for the copy mode on screen: no second one until it has gone. */
    private var copyModeExitSent = false

    fun send(s: String) = send(s.toByteArray())

    fun paste(text: String) {
        val t = sanitizePaste(text)
        if (t.isEmpty()) return
        send(if (bracketedPaste) "\u001b[200~$t\u001b[201~" else t)
    }

    /**
     * Types [text] as one paste and presses Enter. The Enter goes separately, a moment later, so
     * a program that reads the paste as a whole (Claude Code) sees it as the submit key.
     */
    fun submit(text: String, delayMs: Long = 60) {
        if (sanitizePaste(text).isEmpty()) return
        paste(text)
        main.postDelayed({ send("\r") }, delayMs)
    }

    /** Called whenever the terminal view reports its size. The first call starts the connection. */
    fun onTerminalSize(c: Int, r: Int) {
        if (c <= 0 || r <= 0) return
        val changed = c != cols || r != rows
        cols = c; rows = r
        when (_state.value) {
            State.IDLE -> connect()
            State.CONNECTED -> if (changed) writer.execute { runCatching { go?.resize(c.toLong(), r.toLong()) } }
            else -> {}
        }
    }

    // ---- connection ----

    fun connect() {
        if (_state.value == State.CONNECTING || _state.value == State.CONNECTED) return
        cancelReconnect()
        _state.value = State.CONNECTING
        _message.value = null
        val gen = ++generation
        val h = host
        note(str(R.string.note_connecting, "${h.user}@${h.address}:${h.port}"))
        thread(name = "ssh-connect") {
            var pem: ByteArray? = null
            var pw: ByteArray? = null
            try {
                val keyId = if (h.usePassword) null else h.keyId ?: throw IllegalStateException(str(R.string.err_no_key))
                val node = if (h.useTailnet) {
                    waitForTailscale()
                    app.tailscale.nodeOrNull() ?: throw IllegalStateException(str(R.string.err_ts_not_started))
                } else null
                val key = keyId?.let { app.keys.get(it) ?: throw IllegalStateException(str(R.string.err_key_missing)) }
                if (key == null) {
                    pw = app.hosts.password(h.id) ?: throw IllegalStateException(str(R.string.err_no_password))
                } else if (!key.hardware) {
                    pem = app.keys.privateKey(key.id)
                }
                val address = h.address.trim()
                val known = app.knownHosts.entry(KnownHosts.hostPort(address, h.port))?.first
                // Direct connections: Android resolves the name, so its DNS settings (Private DNS)
                // apply. If it can't, the Go core still tries on its own, as before.
                val dialAddrs = if (h.useTailnet || isIpLiteral(address)) "" else runCatching {
                    java.net.InetAddress.getAllByName(address).joinToString(",") { it.hostAddress ?: "" }
                }.getOrDefault("")
                val opts = ConnectOptions().apply {
                    setHost(address)
                    setKnownKeyType(known ?: "")
                    setDialAddrs(dialAddrs)
                    setLegacyAlgorithms(h.legacyAlgorithms)
                    setPort(h.port.toLong())
                    setUser(h.user.trim())
                    if (pem != null) setPrivateKey(pem)
                    if (pw != null) setPassword(pw)
                    setUseTailnet(h.useTailnet)
                    setCols(cols)
                    setRows(rows)
                    setCommand(startupCommand(h))
                    setEnv("MOBILE_TERM=1\nLANG=C.UTF-8")
                }
                val s = if (key?.hardware == true) {
                    Core.connectHardware(node, opts, app.keys.spki(key), app.keys.hardwareSigner(key), verifier, listener(gen))
                } else {
                    Core.connect(node, opts, verifier, listener(gen))
                }
                if (gen != generation) { s.close(); return@thread }
                go = s
                wantConnected = true
                attempt = 0
                _forwards.value = emptyList()
                _state.value = State.CONNECTED
                writer.execute { runCatching { s.resize(cols.toLong(), rows.toLong()) } }
                main.post { startTicker() }
            } catch (e: Exception) {
                if (gen == generation) {
                    val msg = e.message ?: e.toString()
                    _message.value = msg
                    _state.value = State.CLOSED
                    note(str(R.string.note_connect_failed, msg))
                    // The server only speaks algorithms outside the default list: retrying cannot help.
                    val noCommonAlgo = msg.contains(NO_COMMON_ALGORITHM)
                    if (noCommonAlgo && !h.legacyAlgorithms) note(str(R.string.note_try_legacy_algos))
                    // A rejected login fails the same way every time; retrying a wrong password
                    // only counts toward server lockouts (fail2ban, PAM faillock).
                    if (!isAuthFailure(msg) && !noCommonAlgo) maybeScheduleReconnect()
                }
            } finally {
                pem?.fill(0)
                pw?.fill(0)
            }
        }
    }

    /** User-initiated disconnect: no auto-reconnect. */
    fun disconnect() {
        wantConnected = false
        cancelReconnect()
        generation++
        go?.close()
        go = null
        _forwards.value = emptyList()
        _state.value = State.CLOSED
        main.post { tick() }
    }

    private val probing = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * The phone's network changed. A closed session retries right away instead of waiting for
     * the backoff. A connected one is checked with a quick keepalive: a connection that went
     * down with the old network is then dropped and reconnected within seconds, not after the
     * regular keepalive gives up (~45-60s).
     */
    fun onNetworkAvailable() {
        when (_state.value) {
            State.CLOSED -> if (wantConnected && host.autoReconnect) main.post { connect() }
            State.CONNECTED -> {
                val s = go ?: return
                if (!probing.compareAndSet(false, true)) return
                // The tailnet re-finds its path after a change, so it gets longer to answer.
                val timeoutMs = if (host.useTailnet) 10_000L else 5_000L
                thread(name = "ssh-probe") {
                    try { s.probe(timeoutMs) } catch (_: Exception) {} finally { probing.set(false) }
                }
            }
            else -> {}
        }
    }

    /** Login rejections from the Go core (x/crypto/ssh, or core.passwordAuth). */
    private fun isAuthFailure(msg: String) =
        AUTH_FAILURES.any { msg.contains(it) }

    private fun maybeScheduleReconnect() {
        if (!wantConnected || !host.autoReconnect) return
        if (attempt >= 30) { note(str(R.string.note_reconnect_gave_up)); return }
        val delaySec = minOf(30, 1 shl minOf(attempt, 5))
        attempt++
        main.post {
            cancelReconnect()
            var left = delaySec
            _reconnectIn.value = left
            val tick = object : Runnable {
                override fun run() {
                    left--
                    if (left <= 0) { _reconnectIn.value = null; reconnectTask = null; connect() }
                    else { _reconnectIn.value = left; main.postDelayed(this, 1000) }
                }
            }
            reconnectTask = tick
            main.postDelayed(tick, 1000)
        }
    }

    private fun cancelReconnect() {
        reconnectTask?.let { main.removeCallbacks(it) }
        reconnectTask = null
        _reconnectIn.value = null
    }

    private fun waitForTailscale() {
        if (app.tailscale.isRunning) return
        note(str(R.string.note_ts_waiting))
        if (!app.tailscale.awaitRunning(30_000)) {
            throw IllegalStateException(str(R.string.err_ts_state, app.tailscale.state.value))
        }
    }

    private fun isIpLiteral(a: String): Boolean =
        a.contains(':') || a.matches(Regex("""\d{1,3}(\.\d{1,3}){3}"""))

    private fun startupCommand(h: Host): String {
        oneShotCommand?.let { oneShotCommand = null; return it }
        if (!h.tmux) return ""
        val name = h.tmuxSession.ifBlank { "main" }.replace(Regex("[^A-Za-z0-9_.-]"), "_")
        return tmuxCommand(name)
    }

    companion object {
        /** Must match the errors in core/ssh.go (pinned by TestAuthFailureMessages). */
        private val AUTH_FAILURES = listOf("unable to authenticate", "password rejected", "server asked for more than a password")

        /** x/crypto/ssh's handshake error when client and server share no algorithm of a kind (pinned by TestStrictAlgorithms). */
        private const val NO_COMMON_ALGORITHM = "no common algorithm"

        /**
         * Pasted text with line endings as CR and every control character except Tab and CR
         * removed. Without this a clipboard holding "ESC[201~" (e.g. set by a server through
         * OSC 52) would end bracketed paste early and run whatever follows as typed commands.
         */
        fun sanitizePaste(text: String): String {
            val t = text.replace("\r\n", "\r").replace('\n', '\r')
            return t.filter { c -> c == '\t' || c == '\r' || !(c < ' ' || c == '\u007f' || c in '\u0080'..'\u009f') }
        }

        /**
         * A clip marked sensitive: Android 13+ then hides its text in the "copied" preview and
         * keyboards' clipboard suggestions. Terminal text often holds tokens and passwords.
         * (The key is ClipDescription.EXTRA_IS_SENSITIVE, API 33; older versions ignore it.)
         */
        fun sensitiveClip(label: String, text: String): ClipData = ClipData.newPlainText(label, text).apply {
            description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        }

        /**
         * Whether pasting [text] would run lines on its own: it has a line break before its
         * last line and the program has not turned on bracketed paste.
         */
        fun runsLines(text: String, bracketed: Boolean): Boolean =
            !bracketed && sanitizePaste(text).trimEnd('\r').contains('\r')

        /** Start of [writeFile]'s error when the file changed on the server (core.ConflictPrefix). */
        const val CONFLICT = "conflict:"

        /**
         * Shell command that attaches to (or creates) tmux session [name].
         *
         * sshd runs exec commands through the user's shell with a minimal, non-login PATH, so
         * a tmux from Homebrew / linuxbrew / ~/.local / nix is often invisible. We therefore
         * look it up via the login shell's PATH and a list of common locations.
         * Everything runs inside `sh -c '...'` so it works whatever the login shell is (fish, csh...).
         * The script must not contain single quotes.
         * If tmux is missing it emits OSC 777;panoterm;notmux so the app can warn the user.
         */
        fun tmuxCommand(name: String): String = "exec sh -c '${tmuxScript(name).joinToString("\n")}'"

        /**
         * Installs tmux with whatever package manager the server has, then attaches to tmux.
         * Runs in its own tab; sudo asks for the password in that terminal (the app never sees it).
         * Same quoting rules as [tmuxCommand].
         */
        /**
         * A message for the shell scripts above: no quotes, $, backslash or backtick (it sits in
         * echo "..." inside sh -c '...'). Empty without a running app (unit tests).
         */
        private fun shMsg(@androidx.annotation.StringRes id: Int): String =
            runCatching { str(id) }.getOrDefault("").filterNot { it in "'\"`$\\" }

        fun installTmuxCommand(name: String): String {
            val install = listOf(
                "echo \"[PanoTerm] ${shMsg(R.string.sh_tmux_install_start)}\"",
                "S=\"\"; if [ \"\$(id -u)\" != \"0\" ] && command -v sudo >/dev/null 2>&1; then S=sudo; fi",
                "if [ \"\$(uname -s)\" = \"Darwin\" ]; then " +
                    "B=\$(command -v brew 2>/dev/null); for p in /opt/homebrew/bin/brew /usr/local/bin/brew; do [ -z \"\$B\" ] && [ -x \"\$p\" ] && B=\$p; done; " +
                    "if [ -n \"\$B\" ]; then \"\$B\" install tmux; else echo \"${shMsg(R.string.sh_no_brew)}\"; fi; " +
                    "elif command -v apt-get >/dev/null 2>&1; then \$S apt-get update && \$S apt-get install -y tmux; " +
                    "elif command -v dnf >/dev/null 2>&1; then \$S dnf install -y tmux; " +
                    "elif command -v yum >/dev/null 2>&1; then \$S yum install -y tmux; " +
                    "elif command -v pacman >/dev/null 2>&1; then \$S pacman -S --noconfirm tmux; " +
                    "elif command -v zypper >/dev/null 2>&1; then \$S zypper --non-interactive install tmux; " +
                    "elif command -v apk >/dev/null 2>&1; then \$S apk add tmux; " +
                    "elif command -v pkg >/dev/null 2>&1; then \$S pkg install -y tmux; " +
                    "else echo \"${shMsg(R.string.sh_unknown_pm)}\"; fi",
                "echo \"[PanoTerm] ${shMsg(R.string.sh_install_done)}\"",
            )
            return "exec sh -c '${(install + tmuxScript(name)).joinToString("\n")}'"
        }

        private fun tmuxScript(name: String): List<String> =
            listOf(
                "export MOBILE_TERM=1",
                "T=\$(command -v tmux 2>/dev/null)",
                "if [ -z \"\$T\" ]; then T=\$(\"\${SHELL:-/bin/sh}\" -lc \"command -v tmux\" </dev/null 2>/dev/null | tail -n 1); fi",
                "for p in /opt/homebrew/bin/tmux /usr/local/bin/tmux /home/linuxbrew/.linuxbrew/bin/tmux " +
                    "\"\$HOME/.local/bin/tmux\" \"\$HOME/.nix-profile/bin/tmux\" /run/current-system/sw/bin/tmux /usr/bin/tmux /bin/tmux; do " +
                    "if [ -z \"\$T\" ] || [ ! -x \"\$T\" ]; then [ -x \"\$p\" ] && T=\$p; fi; done",
                // With logind's KillUserProcesses=yes, a tmux server started from this SSH login
                // lives in the login's session scope and is killed (with every pane) when that
                // login ends, e.g. when the phone reconnects after an app update. So when no
                // server is running yet, start it in its own user scope via systemd-run; if that
                // is not possible, new -A below starts it as before.
                "if [ -n \"\$T\" ] && [ -x \"\$T\" ]; then " +
                    "if ! \"\$T\" list-sessions >/dev/null 2>&1 && command -v systemd-run >/dev/null 2>&1; then " +
                    "R=\"\${XDG_RUNTIME_DIR:-/run/user/\$(id -u)}\"; " +
                    "[ -S \"\$R/bus\" ] && XDG_RUNTIME_DIR=\"\$R\" systemd-run --user --scope -q --collect \"\$T\" -u new-session -d -s $name >/dev/null 2>&1; fi; " +
                // Mouse on, unless the user's tmux config says otherwise: then a swipe scrolls
                // tmux history (copy mode) for programs that do not take the mouse themselves.
                // Without it tmux leaves the mouse to the program, and a swipe does nothing.
                // A plain wheel event moves copy mode 5 lines; the app's swipe sends Alt+wheel
                // there, bound here to one line (tmux has no Alt+wheel binding of its own).
                // A config that mentions the mouse or the wheel is left alone.
                "M=1; grep -qsiwE \"mouse|M-WheelUpPane|M-WheelDownPane\" \"\$HOME/.tmux.conf\" \"\${XDG_CONFIG_HOME:-\$HOME/.config}/tmux/tmux.conf\" && M=; " +
                    "if [ -n \"\$M\" ]; then exec \"\$T\" -u new -A -s $name \\; set -q mouse on" +
                    listOf("copy-mode", "copy-mode-vi").joinToString("") { t ->
                        " \\; bind -T $t M-WheelUpPane send -X scroll-up \\; bind -T $t M-WheelDownPane send -X scroll-down"
                    } + "; fi; " +
                    "exec \"\$T\" -u new -A -s $name; fi",
                "printf \"\\033]777;panoterm;notmux\\007\"",
                "echo \"[PanoTerm] ${shMsg(R.string.sh_no_tmux)}\"",
                "exec \"\${SHELL:-/bin/sh}\" -l",
            )
    }

    private fun listener(gen: Int) = object : SessionListener {
        override fun onData(data: ByteArray) {
            if (gen != generation) return
            activity.onOutput()
            scanner.feed(data)
            emit(data)
        }

        override fun onClosed(reason: String) {
            if (gen != generation) return
            go = null
            _forwards.value = emptyList()
            _message.value = reason
            _state.value = State.CLOSED
            main.post { tick() }
            note(str(R.string.note_closed, reason))
            maybeScheduleReconnect()
        }
    }

    private val verifier = object : HostKeyVerifier {
        override fun verify(hostPort: String, keyType: String, fingerprint: String, keyBase64: String): Boolean {
            val st = app.knownHosts.check(hostPort, keyType, keyBase64)
            if (st == KnownHosts.Result.MATCH) return true
            val changed = st == KnownHosts.Result.CHANGED
            val old = if (changed) app.knownHosts.entry(hostPort)?.let { (t, k) -> KnownHosts.fingerprint(k)?.let { "$t $it" } } else null
            val p = HostKeyPrompt(hostPort, keyType, fingerprint, changed = changed, oldFingerprint = old)
            Prompts.hostKey.value = p
            val ok = try {
                p.result.get(140, TimeUnit.SECONDS)
            } catch (e: Exception) {
                false
            } finally {
                Prompts.hostKey.compareAndSet(p, null)
            }
            if (ok) app.knownHosts.save(hostPort, keyType, keyBase64)
            return ok
        }
    }

    // ---- extras ----

    /** tmux session name if this connection runs inside tmux, else null. */
    fun tmuxName(): String? =
        if (host.tmux && !_noTmux.value && label == null) host.tmuxSession.ifBlank { "main" }.replace(Regex("[^A-Za-z0-9_.-]"), "_") else null

    /**
     * Runs [command] on the server over a separate channel (nothing appears in the terminal).
     * Blocking; call off the main thread. Returns null when not connected or on error.
     */
    fun execQuiet(command: String, timeoutMs: Int = 3000): String? {
        val s = go ?: return null
        return runCatching { s.exec(command, timeoutMs.toLong()) }.getOrNull()
    }

    // ---- file transfers (attach to prompt, save to phone) ----

    /** A file going to or coming from the server; [total] < 0 = size unknown. */
    data class Transfer(val id: Long, val name: String, val upload: Boolean, val done: Long, val total: Long)

    /** Thrown inside a transfer the user cancelled. */
    class TransferCancelled : java.io.IOException("cancelled")

    private val _transfers = MutableStateFlow<List<Transfer>>(emptyList())
    val transfers: StateFlow<List<Transfer>> = _transfers
    private val cancelledTransfers = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    private val transferIds = java.util.concurrent.atomic.AtomicLong()

    fun cancelTransfer(id: Long) { cancelledTransfers.add(id) }

    /** Files or text shared to PanoTerm for this session; the terminal screen sends them once connected. */
    val incoming = MutableStateFlow<Incoming?>(null)

    /** Progress of one transfer, published at most every 200 ms. Used from the transfer thread only. */
    private inner class Tracker(name: String, upload: Boolean, var total: Long) {
        val id = transferIds.incrementAndGet()
        private var done = 0L
        private var published = 0L
        val cancelled get() = id in cancelledTransfers

        init { _transfers.update { it + Transfer(id, name, upload, 0, total) } }

        fun check() { if (cancelled) throw TransferCancelled() }

        fun add(n: Int) {
            done += n
            val now = android.os.SystemClock.uptimeMillis()
            if (now - published >= 200) { published = now; publish() }
        }

        fun publish() {
            _transfers.update { l -> l.map { if (it.id == id) it.copy(done = done, total = total) else it } }
        }

        fun finish() {
            _transfers.update { l -> l.filterNot { it.id == id } }
            cancelledTransfers.remove(id)
        }

        /** The user's cancel wins over whatever error the cancel caused in the Go core. */
        fun <T> result(r: Result<T>): Result<T> = if (r.isFailure && cancelled) Result.failure(TransferCancelled()) else r
    }

    /**
     * Streams [open]'s data via SFTP to ~/.cache/panoterm/ and returns the remote path
     * through [done] (on the main thread). Any size: nothing is held in memory.
     * [size] is only for the progress bar (< 0 = unknown).
     */
    fun upload(name: String, size: Long, open: () -> java.io.InputStream?, done: (Result<String>) -> Unit) {
        val s = go ?: return done(Result.failure(IllegalStateException(str(R.string.err_not_connected))))
        val t = Tracker(name, upload = true, total = size)
        thread(name = "sftp-upload") {
            val r = t.result(runCatching {
                (open() ?: throw java.io.IOException(str(R.string.file_unreadable))).use { inp ->
                    s.uploadStream(name, object : core.ByteSource {
                        override fun read(max: Long): ByteArray {
                            t.check()
                            val buf = ByteArray(max.toInt().coerceIn(1, 1 shl 20))
                            var n = 0
                            while (n == 0) n = inp.read(buf)
                            if (n < 0) return ByteArray(0)
                            t.add(n)
                            return if (n == buf.size) buf else buf.copyOf(n)
                        }
                    })
                }
            })
            t.finish()
            main.post { done(r) }
        }
    }

    /**
     * Streams the server file [path] into [open]'s stream (a document the user picked) and
     * returns the byte count through [done]. On failure or cancel, [discard] removes the
     * half-written document.
     */
    fun download(
        path: String,
        open: () -> java.io.OutputStream?,
        discard: () -> Unit,
        done: (Result<Long>) -> Unit,
    ) {
        val s = go ?: return done(Result.failure(IllegalStateException(str(R.string.err_not_connected))))
        val t = Tracker(path.substringAfterLast('/'), upload = false, total = -1)
        thread(name = "sftp-download") {
            val r = t.result(runCatching {
                (open() ?: throw java.io.IOException(str(R.string.file_unwritable))).use { out ->
                    s.download(path, object : core.ByteSink {
                        override fun start(size: Long) { t.total = size; t.publish() }
                        override fun write(p: ByteArray) {
                            t.check()
                            out.write(p)
                            t.add(p.size)
                        }
                    })
                }
            })
            t.finish()
            if (r.isFailure) {
                runCatching(discard)
            }
            main.post { done(r) }
        }
    }

    fun forward(remoteHost: String, remotePort: Int, done: (Result<PortForward>) -> Unit) {
        val s = go ?: return done(Result.failure(IllegalStateException(str(R.string.err_not_connected))))
        thread(name = "forward") {
            val r = runCatching {
                val local = s.forwardLocal(remoteHost, remotePort.toLong()).toInt()
                PortForward(remoteHost, remotePort, local).also { _forwards.value = _forwards.value + it }
            }
            main.post { done(r) }
        }
    }

    // ---- agent status (status tabs) ----

    private val ticker = object : Runnable {
        override fun run() {
            tick()
            if (_state.value == State.CONNECTED) main.postDelayed(this, 1000)
        }
    }

    private fun startTicker() {
        main.removeCallbacks(ticker)
        main.post(ticker)
    }

    /** Main thread. Recomputes [agent] and starts a tmux poll when one is due. */
    private fun tick() {
        if (_state.value != State.CONNECTED) {
            done.reset()
            _agent.value = AgentState.OFFLINE
            _windows.value = emptyList()
            return
        }
        // Forwards close themselves after a while unused (core: forwardIdle).
        go?.let { g ->
            val open = _forwards.value.filter { g.forwardOpen(it.localPort.toLong()) }
            if (open.size != _forwards.value.size) _forwards.value = open
        }
        val visible = app.isForeground && app.visibleSessionId == id
        if (visible) activity.seen()
        val own = activity.state()
        val windowsState = _windows.value.fold(AgentState.IDLE) { acc, w -> maxState(acc, w.state) }
        _agent.value = maxState(own, windowsState)
        val now = System.currentTimeMillis()

        // Claude finished a turn: from its screen, which is kept up to date in the background too
        // (tmux: the window on screen). Output volume can't tell: a long command or a background
        // shell leaves the screen still. notifyUser skips it while the user is looking.
        val claude = when {
            own == AgentState.WAITING -> AgentState.WAITING
            agentBusy -> AgentState.WORKING
            else -> AgentState.IDLE
        }
        if (done.update(claude, now) && app.settings.current.notifyOnDone) notifyUser(host.title, str(R.string.notify_done))

        // Nobody sees the tabs while the app is in the background: no polling then.
        val name = tmuxName()
        val interval = if (visible) 2000L else 5000L
        if (name == null || !app.isForeground || !app.settings.current.agentTabs || polling || now - lastPoll < interval) return
        lastPoll = now
        polling = true
        poller.execute {
            try { pollTmux(name) } finally { polling = false }
        }
    }

    /** Poller thread. */
    private fun pollTmux(name: String) {
        val known = _windows.value.filter { it.sum.isNotEmpty() }.associate { it.index to it.sum }
        val out = execQuiet(TmuxStatus.pollCommand(name, known), 4000)
        if (out == null) {
            // Keep the last picture through a hiccup, drop it when the server stops answering.
            if (++pollFailures >= 3) _windows.value = emptyList()
            return
        }
        pollFailures = 0
        _windows.value = TmuxStatus.parse(out, _windows.value.associateBy { it.index })
    }

    /** Shows tmux window [index] in this session's terminal (the attached tmux client switches). */
    fun selectTmuxWindow(index: Int) {
        val name = tmuxName() ?: return
        // Show the switch right away; the next poll confirms it.
        _windows.value = _windows.value.map { it.copy(active = it.index == index) }
        poller.execute {
            execQuiet(TmuxStatus.selectCommand(name, index))
            pollTmux(name)
        }
    }

    // ---- files (SFTP browser) ----

    /** Blocking; call off the main thread. JSON listing of [dir] ("" = home). */
    fun listDir(dir: String): String = sftp { it.listDir(dir) }

    /** Blocking; call off the main thread. */
    fun readFile(path: String, maxBytes: Long): core.FileData = sftp { it.readFile(path, maxBytes) }

    /**
     * Blocking; call off the main thread. Returns the new modification time. Throws with a
     * message starting with [CONFLICT] when the file changed on the server since
     * it was read ([expectModTime] <= 0 skips that check).
     */
    fun writeFile(path: String, data: ByteArray, expectModTime: Long, expectSize: Long): Long =
        sftp { it.writeFile(path, data, expectModTime, expectSize) }

    /** Runs a file browser call on the connected session. */
    private inline fun <T> sftp(f: (Session) -> T): T = f(go ?: throw IllegalStateException(str(R.string.err_not_connected)))

    /** Blocking. The folder the shell (tmux pane) is in, or null. */
    fun currentDir(): String? {
        val out = execQuiet(Completion.cwdCommand(tmuxName(), "~")) ?: return null
        return out.lineSequence().firstOrNull { it.startsWith("CWD:") }?.removePrefix("CWD:")?.trim()?.ifBlank { null }
    }

    fun stopForward(f: PortForward) {
        go?.stopForward(f.localPort.toLong())
        _forwards.value = _forwards.value.filterNot { it.localPort == f.localPort }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SessionManager(private val app: App) {
    private val _sessions = MutableStateFlow<List<TermSession>>(emptyList())
    val sessions: StateFlow<List<TermSession>> = _sessions

    init {
        // The foreground service follows the tabs; its wake lock only the sessions that still need
        // the network (connected, connecting or about to reconnect), so tabs left closed in the
        // background no longer keep the CPU awake.
        CoroutineScope(Dispatchers.Main.immediate).launch {
            _sessions.flatMapLatest { list ->
                if (list.isEmpty()) flowOf(0 to false)
                else combine(list.map { s -> combine(s.state, s.reconnectIn) { st, r -> st != TermSession.State.CLOSED || r != null } }) { live ->
                    list.size to live.any { it }
                }
            }.distinctUntilChanged().collect { (tabs, live) -> SessionService.update(app, tabs, live) }
        }
    }

    fun get(id: String): TermSession? = _sessions.value.firstOrNull { it.id == id }

    /** Reuses an open session for the same host, otherwise creates one (connects once the view reports its size). */
    @Synchronized
    fun open(host: Host): TermSession {
        _sessions.value.firstOrNull { it.host.id == host.id && it.label == null }?.let {
            it.updateHost(host)
            if (it.state.value == TermSession.State.CLOSED) it.connect()
            return it
        }
        val s = TermSession(host, app)
        _sessions.value = _sessions.value + s
        return s
    }

    /** Opens an additional session for [host] that runs [command] once (does not replace the main one). */
    @Synchronized
    fun openExtra(host: Host, command: String, label: String): TermSession {
        val s = TermSession(host, app, command, label)
        _sessions.value = _sessions.value + s
        return s
    }

    private val terminals = HashMap<String, SessionTerminal>()

    /** The session's terminal, created on first use. Main thread only. */
    fun terminal(s: TermSession): SessionTerminal = terminals.getOrPut(s.id) { SessionTerminal(app, s) }

    @Synchronized
    fun close(s: TermSession) {
        app.mainExecutor.execute { terminals.remove(s.id)?.destroy() }
        s.disconnect()
        _sessions.value = _sessions.value.filterNot { it.id == s.id }
    }

    fun next(after: TermSession, delta: Int): TermSession? {
        val list = _sessions.value
        if (list.size < 2) return null
        val i = list.indexOfFirst { it.id == after.id }
        return list[((i + delta) % list.size + list.size) % list.size]
    }

    fun onHostChanged(h: Host) = _sessions.value.forEach { it.updateHost(h) }

    fun onNetworkAvailable() = _sessions.value.forEach { it.onNetworkAvailable() }
}
