package dev.panoterm.ui

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import dev.panoterm.data.Settings

/**
 * The app's own surfaces (terminal bars, key row, overlays, file viewer) in the dark or light
 * theme. Material screens (settings, host list, dialogs) take MaterialTheme's color scheme.
 * Colored banners with white text (approval bar, warnings) and status dots look the same in both.
 */
@Immutable
data class Palette(
    val dark: Boolean,
    /** Behind everything (window, terminal screen). */
    val screen: Color,
    /** Overlay pages, suggestion row, tab strip. */
    val bg: Color,
    /** Top bars of overlays and the file viewer, unselected tabs. */
    val panel: Color,
    /** Terminal top bar, key row, search bar, line-number gutter. */
    val bar: Color,
    /** Raised: selected tab, table header, suggestion chip, cursor pad. */
    val raised: Color,
    val key: Color,
    val keyPressed: Color,
    /** Table grid lines, tab separators. */
    val grid: Color,
    val divider: Color,
    /** Alternate table rows, the masked-values note. */
    val rowAlt: Color,
    /** Titles and labels. */
    val fg: Color,
    /** Body text: file contents, reader. */
    val body: Color,
    /** Hidden files. */
    val fgMuted: Color,
    val dim: Color,
    val gutterFg: Color,
    /** Key hints, cursor pad arrows. */
    val accent: Color,
    val chipFg: Color,
    val error: Color,
    val link: Color,
    /** Syntax colors (VS Code Dark+ / Light+). */
    val syn: Syntax,
) {
    @Immutable
    data class Syntax(
        val keyword: Color, val constant: Color, val string: Color, val comment: Color, val number: Color,
        val type: Color, val function: Color, val variable: Color, val punct: Color, val tag: Color,
    )

    companion object {
        val Dark = Palette(
            dark = true,
            screen = Color.Black,
            bg = Color(0xFF101014),
            panel = Color(0xFF1B1B22),
            bar = Color(0xFF15151A),
            raised = Color(0xFF263238),
            key = Color(0xFF2B2B33),
            keyPressed = Color(0xFF5A5A6A),
            grid = Color(0xFF3A3A46),
            divider = Color(0xFF22222A),
            rowAlt = Color(0xFF16161C),
            fg = Color.White,
            body = Color(0xFFE0E0E0),
            fgMuted = Color(0xFFB0B0B8),
            dim = Color(0xFF8A8A96),
            gutterFg = Color(0xFF5A5A66),
            accent = Color(0xFF80CBC4),
            chipFg = Color(0xFFE0F2F1),
            error = Color(0xFFFF8A80),
            link = Color(0xFF64B5F6),
            syn = Syntax(
                keyword = Color(0xFFC586C0), constant = Color(0xFF569CD6), string = Color(0xFFCE9178),
                comment = Color(0xFF6A9955), number = Color(0xFFB5CEA8), type = Color(0xFF4EC9B0),
                function = Color(0xFFDCDCAA), variable = Color(0xFF9CDCFE), punct = Color(0xFF808080),
                tag = Color(0xFF569CD6),
            ),
        )

        val Light = Palette(
            dark = false,
            screen = Color.White,
            bg = Color(0xFFF4F4F7),
            panel = Color(0xFFE7E7EC),
            bar = Color(0xFFEDEDF1),
            raised = Color(0xFFD6E0E5),
            key = Color(0xFFDCDCE3),
            keyPressed = Color(0xFFB4B4C2),
            grid = Color(0xFFC6C6D0),
            divider = Color(0xFFDADAE0),
            rowAlt = Color(0xFFEAEAEF),
            fg = Color(0xFF1F2328),
            body = Color(0xFF24292F),
            fgMuted = Color(0xFF424A53),
            dim = Color(0xFF59636E),
            gutterFg = Color(0xFF9AA0A8),
            accent = Color(0xFF00635A),
            chipFg = Color(0xFF12302D),
            error = Color(0xFFC62828),
            link = Color(0xFF1565C0),
            syn = Syntax(
                keyword = Color(0xFFAF00DB), constant = Color(0xFF0000FF), string = Color(0xFFA31515),
                comment = Color(0xFF008000), number = Color(0xFF098658), type = Color(0xFF267F99),
                function = Color(0xFF795E26), variable = Color(0xFF001080), punct = Color(0xFF6E6E6E),
                tag = Color(0xFF800000),
            ),
        )
    }
}

val LocalPalette = staticCompositionLocalOf { Palette.Dark }

/** Whether [mode] means light colors now (SYSTEM follows the phone's dark theme setting). */
fun isLightTheme(mode: Settings.ThemeMode, ctx: Context): Boolean = when (mode) {
    Settings.ThemeMode.LIGHT -> true
    Settings.ThemeMode.DARK -> false
    Settings.ThemeMode.SYSTEM ->
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES
}

/** Colored banners (dark background, white text) keep dark-theme buttons in the light theme too. */
@Composable
fun OnDarkBanner(content: @Composable () -> Unit) {
    if (LocalPalette.current.dark) content()
    else androidx.compose.material3.MaterialTheme(colorScheme = androidx.compose.material3.darkColorScheme(), content = content)
}

/** The current theme's palette. */
val pano: Palette
    @Composable @ReadOnlyComposable get() = LocalPalette.current
