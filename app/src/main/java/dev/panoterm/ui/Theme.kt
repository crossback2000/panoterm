package dev.panoterm.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * PanoTerm's look: the launcher icon's teal on ink-navy neutrals. One theme for Material screens
 * (settings, host list, dialogs) and the app's own surfaces ([Palette]), so every screen
 * shares the same accent, neutrals and corner radii.
 */
object Brand {
    /** The launcher icon's teal. */
    val Teal = Color(0xFF2DD4BF)
    val TealDeep = Color(0xFF0F766E)

    // Status colors, the same in both themes (dots, tab chips, banners' accents).
    val Working = Color(0xFF60A5FA)
    val Waiting = Color(0xFFFBBF24)
    val Ok = Color(0xFF34D399)
    val Offline = Color(0xFF6B7280)
    val Danger = Color(0xFFF87171)
}

private val DarkScheme = darkColorScheme(
    primary = Brand.Teal,
    onPrimary = Color(0xFF00332D),
    primaryContainer = Color(0xFF113B37),
    onPrimaryContainer = Color(0xFFA7F3E8),
    inversePrimary = Brand.TealDeep,
    secondary = Color(0xFF9AA8BA),
    onSecondary = Color(0xFF111827),
    secondaryContainer = Color(0xFF1F2835),
    onSecondaryContainer = Color(0xFFDCE3EC),
    tertiary = Color(0xFF7DB4FF),
    onTertiary = Color(0xFF0A2547),
    tertiaryContainer = Color(0xFF16304F),
    onTertiaryContainer = Color(0xFFD3E5FF),
    background = Color(0xFF0B0F15),
    onBackground = Color(0xFFE6EAF0),
    surface = Color(0xFF0B0F15),
    onSurface = Color(0xFFE6EAF0),
    surfaceVariant = Color(0xFF1C2430),
    onSurfaceVariant = Color(0xFFA3ADBB),
    surfaceTint = Brand.Teal,
    inverseSurface = Color(0xFFE6EAF0),
    inverseOnSurface = Color(0xFF141A23),
    error = Brand.Danger,
    onError = Color(0xFF450A0A),
    errorContainer = Color(0xFF4A1717),
    onErrorContainer = Color(0xFFFECACA),
    outline = Color(0xFF465263),
    outlineVariant = Color(0xFF263040),
    scrim = Color.Black,
    surfaceBright = Color(0xFF242D3A),
    surfaceDim = Color(0xFF0B0F15),
    surfaceContainerLowest = Color(0xFF080B10),
    surfaceContainerLow = Color(0xFF10151D),
    surfaceContainer = Color(0xFF141A23),
    surfaceContainerHigh = Color(0xFF19202B),
    surfaceContainerHighest = Color(0xFF202834),
)

private val LightScheme = lightColorScheme(
    primary = Brand.TealDeep,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCCF5EE),
    onPrimaryContainer = Color(0xFF053B36),
    inversePrimary = Brand.Teal,
    secondary = Color(0xFF475569),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE2E8F0),
    onSecondaryContainer = Color(0xFF0F172A),
    tertiary = Color(0xFF1D4ED8),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFDBE6FF),
    onTertiaryContainer = Color(0xFF0B2161),
    background = Color(0xFFF5F6F8),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFF5F6F8),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFE5E9EF),
    onSurfaceVariant = Color(0xFF4B5563),
    surfaceTint = Brand.TealDeep,
    inverseSurface = Color(0xFF1E293B),
    inverseOnSurface = Color(0xFFF1F5F9),
    error = Color(0xFFB91C1C),
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
    outline = Color(0xFF9AA4B2),
    outlineVariant = Color(0xFFD7DCE3),
    scrim = Color.Black,
    surfaceBright = Color.White,
    surfaceDim = Color(0xFFE3E7EC),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFF0F2F5),
    surfaceContainerHigh = Color(0xFFEAEDF1),
    surfaceContainerHighest = Color(0xFFE3E7EC),
)

fun panoColorScheme(light: Boolean): ColorScheme = if (light) LightScheme else DarkScheme

private val PanoShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

private val PanoType = Typography().let { t ->
    t.copy(
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 21.sp),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        titleSmall = t.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = t.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    )
}

/** Material theme + [Palette] for the light or dark look. */
@Composable
fun PanoTheme(light: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = panoColorScheme(light), shapes = PanoShapes, typography = PanoType) {
        CompositionLocalProvider(LocalPalette provides if (light) Palette.Light else Palette.Dark, content = content)
    }
}
