package com.jarvis.assistant.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.jarvis.assistant.R

/**
 * Bundled Google Fonts matching the original Warm Cotton & Sculpted 3D Clay Web/PWA 1:1:
 * - Bricolage Grotesque: display headings, greetings, sheet titles, JARVIS wordmark
 * - Plus Jakarta Sans: body copy, buttons, toggles, labels
 * - JetBrains Mono: tabular timers, counts, package IDs, telemetry pills
 */
val PlusJakartaFontFamily = FontFamily(
    Font(R.font.plus_jakarta_sans_regular, FontWeight.Normal),
    Font(R.font.plus_jakarta_sans_medium, FontWeight.Medium),
    Font(R.font.plus_jakarta_sans_semibold, FontWeight.SemiBold),
    Font(R.font.plus_jakarta_sans_bold, FontWeight.Bold)
)

val BricolageFontFamily = FontFamily(
    Font(R.font.bricolage_grotesque_semibold, FontWeight.Normal),
    Font(R.font.bricolage_grotesque_semibold, FontWeight.Medium),
    Font(R.font.bricolage_grotesque_semibold, FontWeight.SemiBold),
    Font(R.font.bricolage_grotesque_bold, FontWeight.Bold)
)

val JetBrainsMonoFontFamily = FontFamily(
    Font(R.font.jetbrains_mono_regular, FontWeight.Normal),
    Font(R.font.jetbrains_mono_medium, FontWeight.Medium),
    Font(R.font.jetbrains_mono_semibold, FontWeight.SemiBold),
    Font(R.font.jetbrains_mono_semibold, FontWeight.Bold)
)

/**
 * Exact Warm Cotton (Light) & Warm Espresso (Dark) Sculpted 3D Clay Design Tokens
 * mirrored 1:1 from the reference screenshots and `src/index.css`.
 */
@Immutable
data class JarvisClayPalette(
    val isDark: Boolean,
    val canvas: Color,
    val canvasGlowTopLeft: Color,
    val canvasGlowBottomRight: Color,
    val surface: Color,
    val cardTop: Color,
    val cardBottom: Color,
    val cardBorder: Color,
    val cardHighlightTop: Color,
    val cardAmbientShadow: Color,
    val softTop: Color,
    val softBottom: Color,
    val softBevel: Color,
    val insetTop: Color,
    val insetBottom: Color,
    val insetBorder: Color,
    val insetShadow: Color,
    val switchOffTop: Color,
    val switchOffBottom: Color,
    val switchOffBorder: Color,
    val dockTop: Color,
    val dockBottom: Color,
    val dockLensTop: Color,
    val dockLensBottom: Color,
    val ink: Color,
    val inkSecondary: Color,
    val inkMuted: Color,
    val divider: Color,
    val terracottaTop: Color,
    val terracottaMid: Color,
    val terracottaBottom: Color,
    val terracottaBevel: Color,
    val terracottaAccentText: Color,
    val tealTop: Color,
    val tealMid: Color,
    val tealBottom: Color,
    val tealBevel: Color,
    val tealAccentText: Color,
    val espressoTop: Color,
    val espressoMid: Color,
    val espressoBottom: Color,
    val espressoBevel: Color,
    val dangerTop: Color,
    val dangerMid: Color,
    val dangerBottom: Color,
    val dangerBevel: Color,
    val emeraldCaret: Color,
    val successSurface: Color,
    val successInk: Color,
    val warningSurface: Color,
    val warningInk: Color
)

val LightClayPalette = JarvisClayPalette(
    isDark = false,
    canvas = Color(0xFFF6F2EA),
    canvasGlowTopLeft = Color(0xEBFFFAF0),
    canvasGlowBottomRight = Color(0x6BEBD6C2),
    surface = Color(0xFFFCFBF8),
    cardTop = Color(0xFFFFFDF9),
    cardBottom = Color(0xFFF7F2E9),
    cardBorder = Color(0xD8FFFFFF),
    cardHighlightTop = Color(0xF5FFFFFF),
    cardAmbientShadow = Color(0x28664F39),
    softTop = Color(0xFFFFFDFB),
    softBottom = Color(0xFFEDE5D8),
    softBevel = Color(0xFFD6CBBB),
    insetTop = Color(0xFFECE5D9),
    insetBottom = Color(0xFFF4EFE6),
    insetBorder = Color(0x2EA48D72),
    insetShadow = Color(0x246E5842),
    switchOffTop = Color(0xFFD9CFC0),
    switchOffBottom = Color(0xFFE5DDD0),
    switchOffBorder = Color(0x578A7660),
    dockTop = Color(0xF7FFFDF9),
    dockBottom = Color(0xF7F1E9DC),
    dockLensTop = Color(0xF5FFFFFF),
    dockLensBottom = Color(0xEBFFFCF6),
    ink = Color(0xFF1F1B18),
    inkSecondary = Color(0xFF5E544B),
    inkMuted = Color(0xFF6B6259),
    divider = Color(0x121F1B18),
    terracottaTop = Color(0xFFF4845B),
    terracottaMid = Color(0xFFDF5939),
    terracottaBottom = Color(0xFFBF3C25),
    terracottaBevel = Color(0xFF9A2B19),
    terracottaAccentText = Color(0xFFC94B30),
    tealTop = Color(0xFF52A09C),
    tealMid = Color(0xFF327676),
    tealBottom = Color(0xFF21575A),
    tealBevel = Color(0xFF173F42),
    tealAccentText = Color(0xFF1F5A5C),
    espressoTop = Color(0xFF60554B),
    espressoMid = Color(0xFF3B342E),
    espressoBottom = Color(0xFF251F1B),
    espressoBevel = Color(0xFF14100D),
    dangerTop = Color(0xFFE85E5E),
    dangerMid = Color(0xFFCA3838),
    dangerBottom = Color(0xFFA52525),
    dangerBevel = Color(0xFF821B1B),
    emeraldCaret = Color(0xFF16A34A),
    successSurface = Color(0xFFEAF5F2),
    successInk = Color(0xFF1E5950),
    warningSurface = Color(0xFFF4E6D4),
    warningInk = Color(0xFF8A4B1C)
)

val DarkClayPalette = JarvisClayPalette(
    isDark = true,
    canvas = Color(0xFF191512),
    canvasGlowTopLeft = Color(0x4748362A),
    canvasGlowBottomRight = Color(0x242C6769),
    surface = Color(0xFF241E1A),
    cardTop = Color(0xFF27211C),
    cardBottom = Color(0xFF1E1916),
    cardBorder = Color(0x17FFF0E0),
    cardHighlightTop = Color(0x16FFF2E2),
    cardAmbientShadow = Color(0x94000000),
    softTop = Color(0xFF352D26),
    softBottom = Color(0xFF211B17),
    softBevel = Color(0xFF120E0B),
    insetTop = Color(0xFF120F0D),
    insetBottom = Color(0xFF171310),
    insetBorder = Color(0x14FFF0E0),
    insetShadow = Color(0x8C000000),
    switchOffTop = Color(0xFF100D0B),
    switchOffBottom = Color(0xFF191411),
    switchOffBorder = Color(0x29FFF0E0),
    dockTop = Color(0xFA28221D),
    dockBottom = Color(0xFC1A1612),
    dockLensTop = Color(0xE03E342C),
    dockLensBottom = Color(0xDB362D26),
    ink = Color(0xFFF4EEE6),
    inkSecondary = Color(0xFFC9BEB0),
    inkMuted = Color(0xFFA89C8E),
    divider = Color(0x14F4EEE6),
    terracottaTop = Color(0xFFF38660),
    terracottaMid = Color(0xFFDC593B),
    terracottaBottom = Color(0xFFB63A25),
    terracottaBevel = Color(0xFF7E2214),
    terracottaAccentText = Color(0xFFF07A5B),
    tealTop = Color(0xFF54A6A2),
    tealMid = Color(0xFF337B7B),
    tealBottom = Color(0xFF225A5D),
    tealBevel = Color(0xFF123336),
    tealAccentText = Color(0xFF63BEB9),
    espressoTop = Color(0xFF52473E),
    espressoMid = Color(0xFF372F29),
    espressoBottom = Color(0xFF251F1A),
    espressoBevel = Color(0xFF0F0B09),
    dangerTop = Color(0xFFE85E5E),
    dangerMid = Color(0xFFCA3838),
    dangerBottom = Color(0xFFA52525),
    dangerBevel = Color(0xFF6E1414),
    emeraldCaret = Color(0xFF22C55E),
    successSurface = Color(0xFF192F2B),
    successInk = Color(0xFF63BEB9),
    warningSurface = Color(0xFF3F2E1E),
    warningInk = Color(0xFFF5C58A)
)

val LocalJarvisClayPalette = staticCompositionLocalOf { LightClayPalette }

val JarvisTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = BricolageFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.6).sp
    ),
    headlineMedium = TextStyle(
        fontFamily = BricolageFontFamily,
        fontWeight = FontWeight.Bold,
        fontSize = 25.sp,
        lineHeight = 31.sp,
        letterSpacing = (-0.45).sp
    ),
    titleLarge = TextStyle(
        fontFamily = BricolageFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
        letterSpacing = (-0.25).sp
    ),
    titleMedium = TextStyle(
        fontFamily = PlusJakartaFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.15).sp
    ),
    bodyLarge = TextStyle(
        fontFamily = PlusJakartaFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = PlusJakartaFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 13.5.sp,
        lineHeight = 19.sp
    ),
    bodySmall = TextStyle(
        fontFamily = PlusJakartaFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.5.sp
    ),
    labelLarge = TextStyle(
        fontFamily = PlusJakartaFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.5.sp,
        lineHeight = 17.sp
    ),
    labelMedium = TextStyle(
        fontFamily = PlusJakartaFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.7.sp
    ),
    labelSmall = TextStyle(
        fontFamily = JetBrainsMonoFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontFeatureSettings = "tnum"
    )
)

@Composable
fun JarvisClayTheme(
    themeMode: String = "system",
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val useDark = when (themeMode.lowercase()) {
        "dark" -> true
        "light" -> false
        else -> systemDark
    }
    val palette = if (useDark) DarkClayPalette else LightClayPalette
    val colorScheme = if (useDark) {
        darkColorScheme(
            primary = palette.terracottaMid,
            onPrimary = Color(0xFFFFFDF9),
            secondary = palette.tealMid,
            onSecondary = Color(0xFFF7FCFC),
            tertiary = palette.espressoMid,
            background = palette.canvas,
            onBackground = palette.ink,
            surface = palette.surface,
            onSurface = palette.ink,
            surfaceVariant = palette.insetTop,
            onSurfaceVariant = palette.inkMuted,
            error = palette.dangerMid,
            onError = Color(0xFFFFFDFC),
            outline = palette.cardBorder
        )
    } else {
        lightColorScheme(
            primary = palette.terracottaMid,
            onPrimary = Color(0xFFFFFDF9),
            secondary = palette.tealMid,
            onSecondary = Color(0xFFF7FCFC),
            tertiary = palette.espressoMid,
            background = palette.canvas,
            onBackground = palette.ink,
            surface = palette.surface,
            onSurface = palette.ink,
            surfaceVariant = palette.insetTop,
            onSurfaceVariant = palette.inkMuted,
            error = palette.dangerMid,
            onError = Color(0xFFFFFDFC),
            outline = palette.insetBorder
        )
    }

    CompositionLocalProvider(LocalJarvisClayPalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = JarvisTypography,
            content = content
        )
    }
}

object JarvisTheme {
    val clay: JarvisClayPalette
        @Composable
        get() = LocalJarvisClayPalette.current
}
