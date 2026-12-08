package dev.panoterm.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import dev.panoterm.data.Host
import dev.panoterm.net.TailscaleManager
import dev.panoterm.term.AgentState
import dev.panoterm.term.ApprovalPrompt
import dev.panoterm.term.TermSession
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.time.Duration

/**
 * Draws whole screens (host list, terminal chrome) in both themes with the real graphics stack
 * and writes app/build/render/design-*.png for a look. Checks that the screens use the brand
 * neutrals (not Material's default purple) and that the host list's text stands out.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-xxhdpi", application = android.app.Application::class)
class DesignRenderTest {
    private fun render(name: String, light: Boolean, h: Int = 2400, content: @Composable () -> Unit): Bitmap {
        val act = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        act.setContent { PanoTheme(light) { Box(Modifier.fillMaxSize().background(pano.screen)) { content() } } }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        val root = act.window.decorView
        val w = 1200
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File("build/render").mkdirs()
        FileOutputStream("build/render/design-$name-${if (light) "light" else "dark"}.png").use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return bmp
    }

    private val hosts = listOf(
        Host(id = "1", name = "vm-prod", address = "vm-prod.tail1234.ts.net", user = "ubuntu"),
        Host(id = "2", name = "homelab", address = "192.168.0.20", port = 2222, user = "pi", useTailnet = false, tmuxSession = "dev"),
        Host(id = "3", name = "", address = "build-box", user = "root", useTailnet = true, tmux = false),
    )
    private val sessions = listOf(
        SessionItem("a", "vm-prod", TermSession.State.CONNECTED, AgentState.WAITING),
        SessionItem("b", "homelab · logs", TermSession.State.CLOSED, AgentState.OFFLINE),
    )
    private val peers = listOf(
        TailscaleManager.Peer("macbook", "macbook.tail1234.ts.net", "100.64.0.3", "macOS", true),
        TailscaleManager.Peer("nas", "nas.tail1234.ts.net", "100.64.0.9", "linux", false),
    )

    @Composable
    private fun HostList() = HostListContent(
        hosts = hosts, sessions = sessions, tsState = "Running", authUrl = null, tsError = "", peers = peers,
        updateCard = null, onOpenSession = {}, onConnect = {}, onEdit = { _, _ -> }, onKeys = {}, onSettings = {},
        onTsLogin = {}, onTsRefresh = {}, onTsLogout = {},
    )

    @Composable
    private fun TerminalChrome() = Column(Modifier.fillMaxSize()) {
        TerminalTopBar(
            title = "vm-prod · claude", subtitle = "ubuntu@vm-prod.tail1234.ts.net", state = TermSession.State.CONNECTED, hangulOn = true, switchable = true,
            pinned = listOf(
                TopAction("files", androidx.compose.material.icons.Icons.Rounded.FolderOpen, "Files"),
                TopAction("compose", androidx.compose.material.icons.Icons.Rounded.EditNote, "Compose"),
                TopAction("palette", androidx.compose.material.icons.Icons.Rounded.Bolt, "Palette"),
            ), tmuxShown = false,
            onBack = {}, onTitle = {}, onAction = {}, onMore = {},
        )
        // The terminal area as TerminalView draws it: the theme's screen color, 4dp side padding.
        Box(Modifier.weight(1f).fillMaxWidth().background(pano.screen)) {
            Text("~/panoterm $ claude", color = pano.body, fontSize = 14.sp, modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp))
            Column(Modifier.align(androidx.compose.ui.Alignment.BottomCenter)) {
                SuggestionBar(listOf(dev.panoterm.term.Suggestion("/compact", "/compact", "summarize"), dev.panoterm.term.Suggestion("/clear", "/clear"))) {}
                ApprovalBar(ApprovalPrompt("Do you want to make this edit to TerminalScreen.kt?", listOf("1" to "Yes", "2" to "Yes, allow all edits", "3" to "No")), {}, {}, {})
            }
        }
        KeyBar(
            listOf(
                BarKey.Code("tab", "Tab", KeyEvent.KEYCODE_TAB), BarKey.Code("esc", "Esc", KeyEvent.KEYCODE_ESCAPE),
                BarKey.Pad("pad", "◀ ▶"), BarKey.Toggle("ctrl", "Ctrl", ctrl = true), BarKey.Text("slash", "/", "/"),
            ),
            showTmux = false, ctrlOn = true, altOn = false,
        ) {}
    }

    private fun lum(c: Int): Double {
        fun ch(v: Int): Double { val s = v / 255.0; return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4) }
        return 0.2126 * ch((c shr 16) and 0xFF) + 0.7152 * ch((c shr 8) and 0xFF) + 0.0722 * ch(c and 0xFF)
    }

    private fun contrast(a: Int, b: Int): Double { val x = lum(a); val y = lum(b); return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05) }

    @Test
    fun screensRenderInBothThemes() {
        for (light in listOf(false, true)) {
            val list = render("hosts", light) { HostList() }
            // Background is the brand neutral, not Material's default purple-tinted surface.
            val bg = list.getPixel(4, 2300)
            val expected = panoColorScheme(light).background.toArgb()
            assertTrue("hosts bg ${Integer.toHexString(bg)} != ${Integer.toHexString(expected)}", bg == expected)
            render("terminal", light) { TerminalChrome() }
            // First launch: no hosts, no sessions, Tailscale not signed in.
            render("hosts-empty", light) {
                HostListContent(
                    hosts = emptyList(), sessions = emptyList(), tsState = "NeedsLogin", authUrl = "https://login.invalid", tsError = "",
                    peers = emptyList(), updateCard = null, onOpenSession = {}, onConnect = {}, onEdit = { _, _ -> }, onKeys = {},
                    onSettings = {}, onTsLogin = {}, onTsRefresh = {}, onTsLogout = {},
                )
            }
        }
        // Text pairs of the Material screens: WCAG AA.
        for (light in listOf(false, true)) {
            val c = panoColorScheme(light)
            val pairs = listOf(
                c.onBackground to c.background, c.onSurface to c.surfaceContainerLow, c.onSurfaceVariant to c.surfaceContainerLow,
                c.onSurfaceVariant to c.background, c.primary to c.background, c.onPrimary to c.primary,
                c.onPrimaryContainer to c.primaryContainer, c.primary to c.primaryContainer, c.onSurfaceVariant to c.surfaceContainerHighest,
            )
            for ((t, s) in pairs) {
                val r = contrast(t.toArgb(), s.toArgb())
                assertTrue("${if (light) "light" else "dark"}: ${Integer.toHexString(t.toArgb())} on ${Integer.toHexString(s.toArgb())} = $r", r >= 4.5)
            }
        }
    }

    /** The host form (saved host, key login) and the key row editor, whole pages, in both themes. */
    @Test
    fun editorScreens() {
        // Key labels resolve through App.instance (str()); give it the test application's resources.
        val app = dev.panoterm.App()
        android.content.ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", android.content.Context::class.java)
            .apply { isAccessible = true }.invoke(app, org.robolectric.RuntimeEnvironment.getApplication())
        dev.panoterm.App::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, app)
        for (light in listOf(false, true)) {
            render("host-edit", light, h = 4000) {
                val form = remember {
                    HostForm(Host(id = "1", name = "vm-prod", address = "vm-prod.tail1234.ts.net", user = "ubuntu"), keyId = "k1", usePassword = false)
                }
                HostEditContent(
                    form, listOf(KeyChoice("k1", "oci", "ssh-ed25519", "SHA256:oJ1p4efs3FzLCXmNIq0wE2c9vH7aTn5bYd8kRuS1xZg")),
                    isNew = false, savedPassword = false, onBack = {}, onManageKeys = {}, onSave = {}, onPin = {}, onDelete = {},
                )
            }
            render("keybar-edit", light, h = 6400) {
                KeyBarEditorContent(listOf("tab", "esc", "left", "right", "palette", "slash", "bs"), onSave = {}, onBack = {})
            }
            render("topbar-edit", light, h = 4000) {
                TopBarEditorContent(listOf("files", "attach", "image"), onSave = {}, onBack = {})
            }
            render("snippets-edit", light, h = 3200) {
                SnippetsEditorContent(dev.panoterm.data.Snippets.DEFAULTS, onSet = {}, onBack = {})
            }
        }
    }

    /** Every step of the update card, stacked, in both themes (design-update-*.png). */
    @Test
    fun updateCardStates() {
        val u = dev.panoterm.net.UpdateChecker.Update("1.7.2", "https://example.invalid", "x", 28_663_724)
        val f = File("PanoTerm-1.7.2.apk")
        val states = listOf(
            dev.panoterm.net.UpdateChecker.State.Available(u),
            dev.panoterm.net.UpdateChecker.State.Downloading(u, 43, 12_325_400, 28_663_724),
            dev.panoterm.net.UpdateChecker.State.Ready(u, f),
            dev.panoterm.net.UpdateChecker.State.NeedsPermission(u, f),
            // Installing is left out: its indeterminate bar animates forever and the render never idles.
            dev.panoterm.net.UpdateChecker.State.Failed(u, "다운로드 실패: timeout"),
        )
        for (light in listOf(false, true)) {
            val bmp = render("update", light) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
                    states.forEach { UpdatePanel(it, sessionsOpen = it is dev.panoterm.net.UpdateChecker.State.Ready, {}, {}, {}, {}, {}) }
                }
            }
            // The cards drew something other than the screen background near the top.
            val bg = panoColorScheme(light).background.toArgb()
            assertTrue((0 until 1200 step 7).any { x -> bmp.getPixel(x, 120) != bg })
        }
    }

    /** The grouped settings look (design-settings-*.png): header, card rows, footnote. */
    @Test
    fun settingsGroups() {
        for (light in listOf(false, true)) {
            render("settings", light) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Group("Theme", androidx.compose.material.icons.Icons.Rounded.Palette, footer = "Follows the system unless you pick one.") {
                        ChoiceRow("System", true) {}
                        ChoiceRow("Dark", false) {}
                        ChoiceRow("Light", false) {}
                    }
                    Group("Backup", androidx.compose.material.icons.Icons.Rounded.Backup, footer = "Hosts, keys and snippets in one encrypted file.") {
                        NavRow("Export", androidx.compose.material.icons.Icons.Rounded.Upload) {}
                        NavRow("Import", androidx.compose.material.icons.Icons.Rounded.Download) {}
                    }
                    Group("Claude Code", androidx.compose.material.icons.Icons.Rounded.AutoAwesome) {
                        Toggle("Status tabs", "Working (blue) / needs input (amber) per session and tmux window", true) {}
                        Toggle("Approval buttons", null, false) {}
                        Toggle("Disabled option", "Needs the setting above", false, enabled = false) {}
                    }
                    Group(null, null) {
                        InfoRow("Version 1.7.2")
                        NavRow("Check now", androidx.compose.material.icons.Icons.Rounded.Refresh) {}
                    }
                }
            }
        }
    }
}
