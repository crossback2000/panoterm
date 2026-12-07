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
 * theme, in the same ink-navy neutrals and teal accent as the Material color scheme ([PanoTheme]).
 * Status dots ([Brand]) look the same in both.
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
    /** Enter key, primary buttons drawn by hand. */
    val primary: Color,
    val onPrimary: Color,
    /** Active toggles (sticky Ctrl/Alt), approval choices. */
    val primarySoft: Color,
    val onPrimarySoft: Color,
    /** The approval bar: stands out from the terminal it is drawn over. */
    val attention: Color,
    /** Warning banner (no tmux) and its text. */
    val warnBg: Color,
    val onWarn: Color,
    /** Disconnected banner and its text. */
    val dangerBg: Color,
    val onDanger: Color,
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
            // The terminal's own dark background (vt Theme.DARK): bars and screen read as one.
            screen = Color(0xFF0B0F15),
            bg = Color(0xFF0B0F15),
            panel = Color(0xFF141A23),
            bar = Color(0xFF10151D),
            raised = Color(0xFF1E2835),
            key = Color(0xFF1B222D),
            keyPressed = Color(0xFF364253),
            grid = Color(0xFF2B3544),
            divider = Color(0xFF1C232E),
            rowAlt = Color(0xFF10151C),
            fg = Color(0xFFF1F5F9),
            body = Color(0xFFE2E8F0),
            fgMuted = Color(0xFFAAB4C2),
            dim = Color(0xFF8B95A5),
            gutterFg = Color(0xFF4B5666),
            accent = Brand.Teal,
            chipFg = Color(0xFFE6FFFA),
            error = Brand.Danger,
            link = Color(0xFF7DB4FF),
            primary = Brand.Teal,
            onPrimary = Color(0xFF00332D),
            primarySoft = Color(0xFF113B37),
            onPrimarySoft = Color(0xFFA7F3E8),
            attention = Color(0xFF161D27),
            warnBg = Color(0xFF33290E),
            onWarn = Color(0xFFFDE7B0),
            dangerBg = Color(0xFF3A1519),
            onDanger = Color(0xFFFFD7D7),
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
            bg = Color(0xFFF5F6F8),
            panel = Color(0xFFECEFF3),
            bar = Color(0xFFE9ECF0),
            raised = Color(0xFFD9F2EE),
            key = Color.White,
            keyPressed = Color(0xFFC5CDD8),
            grid = Color(0xFFCDD3DC),
            divider = Color(0xFFDDE1E7),
            rowAlt = Color(0xFFEFF1F4),
            fg = Color(0xFF0F172A),
            body = Color(0xFF1E293B),
            fgMuted = Color(0xFF475569),
            dim = Color(0xFF566173),
            gutterFg = Color(0xFF94A3B8),
            accent = Brand.TealDeep,
            chipFg = Color(0xFF0B3B36),
            error = Color(0xFFB91C1C),
            link = Color(0xFF1D4ED8),
            primary = Brand.TealDeep,
            onPrimary = Color.White,
            primarySoft = Color(0xFFCCF5EE),
            onPrimarySoft = Color(0xFF053B36),
            attention = Color.White,
            warnBg = Color(0xFFFEF3C7),
            onWarn = Color(0xFF5C3B00),
            dangerBg = Color(0xFFFEE2E2),
            onDanger = Color(0xFF7F1D1D),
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

/** The current theme's palette. */
val pano: Palette
    @Composable @ReadOnlyComposable get() = LocalPalette.current
