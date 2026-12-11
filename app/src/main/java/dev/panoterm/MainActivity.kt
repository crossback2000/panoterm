package dev.panoterm

import androidx.compose.ui.res.stringResource
import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.platform.LocalConfiguration
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Text
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import dev.panoterm.data.Host
import dev.panoterm.term.Incoming
import dev.panoterm.term.KeyAuthPrompt
import dev.panoterm.term.TermSession
import dev.panoterm.term.Prompts
import dev.panoterm.term.TerminalInputView
import dev.panoterm.data.Settings
import dev.panoterm.ui.HostEditScreen
import dev.panoterm.ui.pano
import dev.panoterm.ui.HostKeyDialog
import dev.panoterm.ui.HostListScreen
import dev.panoterm.ui.KeysScreen
import dev.panoterm.ui.LicensesScreen
import dev.panoterm.ui.SettingsScreen
import dev.panoterm.ui.TerminalScreen
import kotlinx.coroutines.flow.MutableStateFlow

sealed interface Screen {
    data object Hosts : Screen
    data object Keys : Screen
    data object Settings : Screen
    data object Licenses : Screen
    data object KeyBarEditor : Screen
    data object TopBarEditor : Screen
    data object Snippets : Screen
    data class EditHost(val id: String?, val prefill: Host? = null) : Screen
    data class Terminal(val sessionId: String) : Screen
}

class MainActivity : FragmentActivity() {
    /** Set while the terminal screen is visible; receives hardware (K380) keys. */
    var keyTarget: TerminalInputView? = null
    private val consumedDown = HashSet<Int>()

    /** Navigation requests from intents (notifications, launcher shortcuts). */
    val navRequest = MutableStateFlow<Screen?>(null)
    val locked = MutableStateFlow(false)
    private var unlockedOnce = false
    private var lastStop = 0L

    private val requestPermissions = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    val biometricAvailable: Boolean
        get() = BiometricManager.from(this).canAuthenticate(BIOMETRIC_WEAK or DEVICE_CREDENTIAL) == BiometricManager.BIOMETRIC_SUCCESS

    /** Runs [ok] after a biometric check when "접속할 때 생체인증" is on; otherwise immediately. */
    fun requireAuth(title: String, ok: () -> Unit) {
        if (!App.instance.settings.current.keyAuth || !biometricAvailable) { ok(); return }
        BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = ok()
        }).authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle(title)
                .setAllowedAuthenticators(BIOMETRIC_WEAK or DEVICE_CREDENTIAL)
                .build()
        )
    }

    /** Unlocks one signature of a user-auth-bound hardware key (see KeyRepository.hardwareSigner). */
    fun authorizeKey(p: KeyAuthPrompt) {
        BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { p.result.complete(true) }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) { p.result.complete(false) }
        }).authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle(getString(R.string.auth_key_title))
                .setSubtitle(p.keyName)
                .setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)
                .build(),
            BiometricPrompt.CryptoObject(p.signature),
        )
    }

    /**
     * Opens (or resumes) a session for [h], asking for biometrics first if configured.
     * [onOpen] gets the session before its screen shows (e.g. to hand it a shared file).
     */
    fun connectHost(h: Host, onOpen: (TermSession) -> Unit = {}) {
        Shortcuts.reportUsed(this, h.id)
        fun go() {
            val s = App.instance.sessions.open(h)
            onOpen(s)
            navRequest.value = Screen.Terminal(s.id)
        }
        if (App.instance.sessions.sessions.value.any { it.host.id == h.id }) return go()
        // Such a key asks for its own check while connecting; don't ask twice.
        if (!h.usePassword && h.keyId?.let { App.instance.keys.get(it) }?.userAuth == true) return go()
        requireAuth(getString(R.string.auth_connect, h.title)) { go() }
    }

    /** Files or text shared from another app, waiting for the user to pick a session. */
    val pendingShare = MutableStateFlow<Incoming?>(null)

    /** The session shown last: offered first when something is shared. */
    var lastSessionId: String? = null

    /** The app theme is light: dark status/navigation bar icons. */
    @Volatile private var lightBars = false

    /**
     * One style whose dark/light decision reads [lightBars]. enableEdgeToEdge keeps the style of
     * its first call and re-applies it on every configuration change (rotation, keyboard,
     * uiMode); a fixed dark style from onCreate therefore turned the icons white again in the
     * light theme. Reading the field makes every re-application use the current theme.
     */
    private val barStyle = SystemBarStyle.auto(
        android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT,
    ) { !lightBars }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // System bar icons follow the app theme (Settings), not the system's: see [barStyle].
        // Decided here already so the first frame does not show the wrong icon color.
        lightBars = when (App.instance.settings.values.value.theme) {
            Settings.ThemeMode.LIGHT -> true
            Settings.ThemeMode.DARK -> false
            Settings.ThemeMode.SYSTEM -> resources.configuration.uiMode and
                android.content.res.Configuration.UI_MODE_NIGHT_MASK != android.content.res.Configuration.UI_MODE_NIGHT_YES
        }
        enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
        window.isNavigationBarContrastEnforced = false
        // Android 17+ blocks LAN traffic (SSH to 192.168.x.x, Tailscale's direct path to a peer
        // on the same Wi-Fi) until ACCESS_LOCAL_NETWORK is granted. Without it Tailscale still
        // works over the internet/DERP, so a denial only costs LAN hosts and latency.
        val wanted = buildList {
            // POST_NOTIFICATIONS only exists from Android 13; Android 12 shows notifications without asking.
            if (android.os.Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            if (android.os.Build.VERSION.SDK_INT >= 37) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) requestPermissions.launch(wanted.toTypedArray())
        handleIntent(intent)
        // A share is handled once, not again when the Activity is recreated.
        if (savedInstanceState == null) handleShare(intent)
        setContent {
            val themeMode = App.instance.settings.values.collectAsState().value.theme
            val light = when (themeMode) {
                Settings.ThemeMode.LIGHT -> true
                Settings.ThemeMode.DARK -> false
                Settings.ThemeMode.SYSTEM -> !isSystemInDarkTheme()
            }
            // Re-applied on configuration changes too, so the contrast setting the library
            // re-enables there (it runs before Compose sees the new configuration) is undone.
            val configuration = LocalConfiguration.current
            LaunchedEffect(light, configuration) {
                lightBars = light
                enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
                window.isNavigationBarContrastEnforced = false
            }
            dev.panoterm.ui.PanoTheme(light) {
              run {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(pano.screen)
                        // The keyboard is left out here: the terminal moves with the keyboard
                        // animation itself (TerminalScreen); other screens pad for it in AppRoot.
                        .windowInsetsPadding(WindowInsets.safeDrawing.exclude(WindowInsets.ime))
                ) {
                    val isLocked by locked.collectAsState()
                    // With the app lock on, the recents screen must not show a snapshot of the
                    // terminal (it would bypass the lock). Android 13+; screenshots stay allowed.
                    val settingsNow = App.instance.settings.values.collectAsState().value
                    val lockOn = settingsNow.biometricLock
                    // "Protect screen" blocks screenshots, recordings and the recents preview. On
                    // Android 12 the app lock needs it too, for the recents preview alone.
                    val secure = settingsNow.secureScreen || (lockOn && android.os.Build.VERSION.SDK_INT < 33)
                    LaunchedEffect(lockOn) {
                        if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!lockOn)
                    }
                    LaunchedEffect(secure) {
                        if (secure) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                        else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE)
                    }
                    if (isLocked) LockScreen { authenticate() } else AppRoot(this@MainActivity)
                }
              }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        val app = App.instance
        val needLock = app.settings.current.biometricLock && biometricAvailable &&
            (!unlockedOnce || SystemClock.elapsedRealtime() - lastStop > 5 * 60_000)
        if (needLock) {
            locked.value = true
            authenticate()
        }
    }

    override fun onStop() {
        super.onStop()
        lastStop = SystemClock.elapsedRealtime()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
        handleShare(intent)
    }

    /** "Share → PanoTerm" from another app: files (one or several) or plain text. */
    private fun handleShare(i: Intent?) {
        if (i == null || (i.action != Intent.ACTION_SEND && i.action != Intent.ACTION_SEND_MULTIPLE)) return
        val uris = buildList {
            if (i.action == Intent.ACTION_SEND_MULTIPLE) {
                androidx.core.content.IntentCompat.getParcelableArrayListExtra(i, Intent.EXTRA_STREAM, android.net.Uri::class.java)?.let { addAll(it) }
            } else {
                androidx.core.content.IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, android.net.Uri::class.java)?.let { add(it) }
            }
            // Some apps put the files only in ClipData.
            if (isEmpty()) i.clipData?.let { c -> for (n in 0 until c.itemCount) c.getItemAt(n).uri?.let { add(it) } }
        }.filter {
            // Only another app's documents: never file:// or our own package's data.
            it.scheme == "content" && it.authority?.startsWith(packageName) != true
        }
        val text = i.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        if (uris.isEmpty() && text.isNullOrBlank()) return
        pendingShare.value = Incoming(uris, text)
    }
    private fun handleIntent(i: Intent?) {
        val app = App.instance
        // Only PanoTerm's own shortcuts and notifications may open a session or connect.
        if (i == null || !IntentToken.valid(this, i)) return
        i.getStringExtra(Notifier.EXTRA_SESSION)?.let { id ->
            if (app.sessions.get(id) != null) navRequest.value = Screen.Terminal(id)
        }
        i.getStringExtra(Notifier.EXTRA_HOST)?.let { id ->
            val h = app.hosts.get(id) ?: return@let
            if (h.hasAuth) connectHost(h)
            else navRequest.value = Screen.EditHost(h.id)
        }
    }

    private fun authenticate() {
        val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                unlockedOnce = true
                locked.value = false
            }
        })
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle(getString(R.string.unlock_title))
                .setAllowedAuthenticators(BIOMETRIC_WEAK or DEVICE_CREDENTIAL)
                .build()
        )
    }

    /**
     * Hardware keys are taken here, before Compose focus handling, so Tab / arrows /
     * Esc never move UI focus and Shift+Tab etc. reach the terminal.
     *
     * RestrictedApi is a false positive: dispatchKeyEvent is public Activity API; lint trips on
     * androidx.core's ComponentActivity override being marked @RestrictTo. The alternatives
     * (onKeyDown, Compose onPreviewKeyEvent) run after the focused terminal view/Compose node has
     * already taken Tab/arrows, so they can't replace this.
     */
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(original: KeyEvent): Boolean {
        val t = keyTarget
        if (t != null && t.isAttachedToWindow && !locked.value) {
            val event = backAsEscape(original) ?: original
            // Volume-down as a sticky Ctrl (optional).
            if (event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN && App.instance.settings.current.volumeAsCtrl) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) t.toggleCtrl()
                return true
            }
            if (event.action == KeyEvent.ACTION_DOWN) t.reclaimKeyboard()
            when (event.action) {
                KeyEvent.ACTION_DOWN -> if (t.handleHardwareKey(event)) {
                    consumedDown.add(event.keyCode)
                    return true
                }
                KeyEvent.ACTION_UP -> {
                    if (t.handleHardwareKeyUp(event)) return true
                    if (consumedDown.remove(event.keyCode)) return true
                }
            }
        }
        return super.dispatchKeyEvent(original)
    }

    /**
     * Samsung (and some keyboard layouts) deliver the physical Esc key as BACK, or Android turns
     * it into a fallback BACK, which would leave the terminal. While the terminal has the keys,
     * a BACK from an external hardware keyboard is Esc. The on-screen back gesture comes from a
     * virtual device and still navigates.
     *
     * GestureBackNavigation is a false positive: this isn't back handling (that goes through
     * BackHandler / OnBackPressedDispatcher). OnBackPressedCallback can't tell which device sent
     * BACK, so it can't keep keyboard Esc and the back gesture apart; the KeyEvent can.
     * This needs predictive back off for the Activity (enableOnBackInvokedCallback="false" in
     * the manifest): with it on, the system takes BACK before dispatchKeyEvent sees it.
     */
    @SuppressLint("GestureBackNavigation")
    private fun backAsEscape(e: KeyEvent): KeyEvent? {
        if (e.keyCode != KeyEvent.KEYCODE_BACK) return null
        val dev = e.device
        val hardwareKeyboard = dev != null && !dev.isVirtual && dev.isExternal &&
            dev.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC
        if (!hardwareKeyboard && (e.flags and KeyEvent.FLAG_FALLBACK) == 0) return null
        return KeyEvent(
            e.downTime, e.eventTime, e.action, KeyEvent.KEYCODE_ESCAPE, e.repeatCount, e.metaState,
            e.deviceId, e.scanCode, e.flags and KeyEvent.FLAG_FALLBACK.inv(), e.source,
        )
    }
}

@Composable
private fun LockScreen(onUnlock: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        androidx.compose.foundation.layout.Box(
            Modifier.size(72.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(22.dp))
                .background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            androidx.compose.material3.Icon(
                androidx.compose.material.icons.Icons.Rounded.Lock, contentDescription = null,
                tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(36.dp),
            )
        }
        androidx.compose.foundation.layout.Spacer(Modifier.size(20.dp))
        Text("PanoTerm", color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.headlineSmall)
        androidx.compose.foundation.layout.Spacer(Modifier.size(28.dp))
        Button(onClick = onUnlock, modifier = Modifier.height(48.dp).widthIn(min = 180.dp)) { Text(stringResource(R.string.unlock)) }
    }
}

@Composable
private fun AppRoot(activity: MainActivity) {
    val app = App.instance
    var screen by remember { mutableStateOf<Screen>(Screen.Hosts) }
    val prompt by Prompts.hostKey.collectAsState()
    val keyAuth by Prompts.keyAuth.collectAsState()
    LaunchedEffect(keyAuth) { keyAuth?.let { activity.authorizeKey(it) } }
    val nav by activity.navRequest.collectAsState()
    val hosts by app.hosts.hosts.collectAsState()

    LaunchedEffect(nav) {
        nav?.let { screen = it; activity.navRequest.value = null }
    }
    LaunchedEffect(screen) { (screen as? Screen.Terminal)?.let { activity.lastSessionId = it.sessionId } }

    // Shared from another app: straight to the only open session, else let the user pick.
    val share by activity.pendingShare.collectAsState()
    share?.let { inc ->
        dev.panoterm.ui.ShareTarget(
            app = app,
            lastSessionId = activity.lastSessionId,
            onSession = { s ->
                activity.pendingShare.value = null
                s.incoming.value = inc
                screen = Screen.Terminal(s.id)
            },
            onHost = { h ->
                activity.pendingShare.value = null
                activity.connectHost(h) { it.incoming.value = inc }
            },
            onDismiss = { activity.pendingShare.value = null },
        )
    }
    LaunchedEffect(hosts) { Shortcuts.refresh(activity, hosts) }

    BackHandler(enabled = screen != Screen.Hosts) {
        screen = when (val s = screen) {
            Screen.Licenses, Screen.KeyBarEditor, Screen.TopBarEditor, Screen.Snippets -> Screen.Settings
            else -> Screen.Hosts
        }
    }

    Box(if (screen is Screen.Terminal) Modifier.fillMaxSize() else Modifier.fillMaxSize().imePadding()) {
    when (val s = screen) {
        Screen.Hosts -> HostListScreen(
            app = app,
            onOpenSession = { screen = Screen.Terminal(it.id) },
            onConnectHost = { activity.connectHost(it) },
            onEdit = { id, prefill -> screen = Screen.EditHost(id, prefill) },
            onKeys = { screen = Screen.Keys },
            onLicenses = { screen = Screen.Settings },
        )
        Screen.Keys -> KeysScreen(app = app, onBack = { screen = Screen.Hosts })
        Screen.Settings -> SettingsScreen(
            app = app,
            biometricAvailable = activity.biometricAvailable,
            onLicenses = { screen = Screen.Licenses },
            onKeyBar = { screen = Screen.KeyBarEditor },
            onTopBar = { screen = Screen.TopBarEditor },
            onSnippets = { screen = Screen.Snippets },
            onBack = { screen = Screen.Hosts },
        )
        Screen.Licenses -> LicensesScreen(onBack = { screen = Screen.Settings })
        Screen.KeyBarEditor -> dev.panoterm.ui.KeyBarEditorScreen(app) { screen = Screen.Settings }
        Screen.TopBarEditor -> dev.panoterm.ui.TopBarEditorScreen(app) { screen = Screen.Settings }
        Screen.Snippets -> dev.panoterm.ui.SnippetsEditorScreen(app) { screen = Screen.Settings }
        is Screen.EditHost -> HostEditScreen(app = app, hostId = s.id, prefill = s.prefill, onDone = { screen = Screen.Hosts })
        is Screen.Terminal -> {
            val session = app.sessions.get(s.sessionId)
            if (session == null) LaunchedEffect(s) { screen = Screen.Hosts }
            // key(): a session switch must build a new screen. Reusing it left the new session's
            // input view off-screen (hardware keys ignored, phone keyboard typing into the old session).
            else key(session.id) {
                TerminalScreen(
                    app = app, session = session, activity = activity,
                    onBack = { screen = Screen.Hosts },
                    onSwitch = { screen = Screen.Terminal(it.id) },
                )
            }
        }
    }
    }

    prompt?.let { HostKeyDialog(it) }
}
