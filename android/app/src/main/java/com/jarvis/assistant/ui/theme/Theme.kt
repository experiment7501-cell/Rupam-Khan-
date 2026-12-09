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
    surface = Color(0xF5FCFBF8),
    cardTop = Color(0xEDFFFDF9),
    cardBottom = Color(0xE0F4ECE0),
    cardBorder = Color(0xCCFFFFFF),
    cardHighlightTop = Color(0x52FFFFFF),
    cardAmbientShadow = Color(0x1A664F39),
    softTop = Color(0xFFFAF6F0),
    softBottom = Color(0xFFECE4D7),
    softBevel = Color(0xFFD3C7B6),
    insetTop = Color(0xFFECE5D9),
    insetBottom = Color(0xFFF4EFE6),
    insetBorder = Color(0x2EA48D72),
    insetShadow = Color(0x1E6E5842),
    switchOffTop = Color(0xFFD9CFC0),
    switchOffBottom = Color(0xFFE5DDD0),
    switchOffBorder = Color(0x528A7660),
    dockTop = Color(0xE8FFFDF9),
    dockBottom = Color(0xDCF0E7D9),
    dockLensTop = Color(0xF2FFFFFF),
    dockLensBottom = Color(0xE6FAF3E8),
    ink = Color(0xFF1F1B18),
    inkSecondary = Color(0xFF5E544B),
    inkMuted = Color(0xFF6B6259),
    divider = Color(0x121F1B18),
    terracottaTop = Color(0xFFEA7C57),
    terracottaMid = Color(0xFFDA5A3C),
    terracottaBottom = Color(0xFFC1422A),
    terracottaBevel = Color(0xFF982E1C),
    terracottaAccentText = Color(0xFFC94B30),
    tealTop = Color(0xFF4F9793),
    tealMid = Color(0xFF337575),
    tealBottom = Color(0xFF23575A),
    tealBevel = Color(0xFF173F42),
    tealAccentText = Color(0xFF1F5A5C),
    espressoTop = Color(0xFF594E45),
    espressoMid = Color(0xFF3C352F),
    espressoBottom = Color(0xFF27211D),
    espressoBevel = Color(0xFF14100D),
    dangerTop = Color(0xFFDF5C5C),
    dangerMid = Color(0xFFC83A3A),
    dangerBottom = Color(0xFFA62929),
    dangerBevel = Color(0xFF801D1D),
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
    surface = Color(0xEB241E1A),
    cardTop = Color(0xE62B241F),
    cardBottom = Color(0xD91E1916),
    cardBorder = Color(0x22FFF0E0),
    cardHighlightTop = Color(0x1CFFF2E2),
    cardAmbientShadow = Color(0x70000000),
    softTop = Color(0xFF322A24),
    softBottom = Color(0xFF221C18),
    softBevel = Color(0xFF120E0B),
    insetTop = Color(0xFF120F0D),
    insetBottom = Color(0xFF171310),
    insetBorder = Color(0x16FFF0E0),
    insetShadow = Color(0x76000000),
    switchOffTop = Color(0xFF100D0B),
    switchOffBottom = Color(0xFF191411),
    switchOffBorder = Color(0x29FFF0E0),
    dockTop = Color(0xE62C2520),
    dockBottom = Color(0xDC1C1713),
    dockLensTop = Color(0xDB40362E),
    dockLensBottom = Color(0xD4352C25),
    ink = Color(0xFFF4EEE6),
    inkSecondary = Color(0xFFC9BEB0),
    inkMuted = Color(0xFFA89C8E),
    divider = Color(0x14F4EEE6),
    terracottaTop = Color(0xFFE87E5A),
    terracottaMid = Color(0xFFD85B3E),
    terracottaBottom = Color(0xFFB8402B),
    terracottaBevel = Color(0xFF7E2416),
    terracottaAccentText = Color(0xFFF07A5B),
    tealTop = Color(0xFF4F9D99),
    tealMid = Color(0xFF347979),
    tealBottom = Color(0xFF23595C),
    tealBevel = Color(0xFF123336),
    tealAccentText = Color(0xFF63BEB9),
    espressoTop = Color(0xFF4E433B),
    espressoMid = Color(0xFF38302A),
    espressoBottom = Color(0xFF26201B),
    espressoBevel = Color(0xFF0F0B09),
    dangerTop = Color(0xFFDF5C5C),
    dangerMid = Color(0xFFC83A3A),
    dangerBottom = Color(0xFFA62929),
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
