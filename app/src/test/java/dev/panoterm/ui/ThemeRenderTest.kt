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
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import dev.panoterm.term.ApprovalPrompt
import dev.panoterm.term.Suggestion
import dev.panoterm.term.TermTable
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
 * Draws the app's own surfaces (suggestions, key row, approval bar, table lens) in the dark and
 * light palettes with the real graphics stack, writes app/build/render/theme-*.png for a look,
 * and checks that text stands out from its background in both.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h700dp-xxhdpi", application = android.app.Application::class)
class ThemeRenderTest {
    private fun render(light: Boolean): Bitmap {
        val act = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val p = if (light) Palette.Light else Palette.Dark
        act.setContent {
            MaterialTheme(colorScheme = if (light) lightColorScheme() else darkColorScheme()) {
                CompositionLocalProvider(LocalPalette provides p) {
                    Column(Modifier.fillMaxSize().background(pano.screen)) {
                        SuggestionBar(listOf(Suggestion("/compact", "/compact", "summarize"), Suggestion("/clear", "/clear"))) {}
                        KeyBar(
                            listOf(
                                BarKey.Code("tab", "Tab", KeyEvent.KEYCODE_TAB), BarKey.Code("esc", "Esc", KeyEvent.KEYCODE_ESCAPE),
                                BarKey.Pad("pad", "◀ ▶"), BarKey.Toggle("ctrl", "Ctrl", ctrl = true), BarKey.Text("slash", "/", "/"),
                            ),
                            showTmux = false, ctrlOn = true, altOn = false,
                        ) {}
                        ApprovalBar(ApprovalPrompt("Do you want to proceed?", listOf("1" to "Yes", "2" to "No")), {}, {}, {})
                        Box(Modifier.fillMaxWidth().height(260.dp)) {
                            TableLens(listOf(TermTable(true, listOf(listOf("앱", "장점"), listOf("PanoTerm", "빠름"), listOf("vim", "익숙함")))), 14) {}
                        }
                    }
                }
            }
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        val root = act.window.decorView
        val w = 1200; val h = 2100
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, w, h)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File("build/render").mkdirs()
        FileOutputStream("build/render/theme-${if (light) "light" else "dark"}.png").use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return bmp
    }

    private fun lum(c: Int): Double {
        fun ch(v: Int): Double { val s = v / 255.0; return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4) }
        return 0.2126 * ch((c shr 16) and 0xFF) + 0.7152 * ch((c shr 8) and 0xFF) + 0.0722 * ch(c and 0xFF)
    }

    private fun contrast(a: Int, b: Int): Double { val x = lum(a); val y = lum(b); return (maxOf(x, y) + 0.05) / (minOf(x, y) + 0.05) }

    @Test
    fun bothThemesRenderWithReadableText() {
        val dark = render(false)
        val light = render(true)
        // The key row background follows the palette.
        val keyRowY = 200
        assertTrue(lum(light.getPixel(5, keyRowY)) > 0.7)
        assertTrue(lum(dark.getPixel(5, keyRowY)) < 0.05)
        // Text colors against their surfaces: WCAG AA (4.5:1) for every text/surface pair the palettes use.
        for (p in listOf(Palette.Dark, Palette.Light)) {
            val pairs = listOf(
                p.fg to p.bg, p.fg to p.panel, p.fg to p.bar, p.fg to p.key, p.fg to p.raised,
                p.body to p.bg, p.dim to p.bg, p.dim to p.bar, p.accent to p.raised, p.chipFg to p.raised,
                p.error to p.bar, p.link to p.bar, p.fgMuted to p.bg,
            )
            for ((t, s) in pairs) {
                val c = contrast(t.toArgb(), s.toArgb())
                assertTrue("${if (p.dark) "dark" else "light"}: ${Integer.toHexString(t.toArgb())} on ${Integer.toHexString(s.toArgb())} = $c", c >= 4.5)
            }
        }
    }
}
