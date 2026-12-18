package com.schmitzkr.grimreader.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.schmitzkr.grimreader.data.ThemeMode

/**
 * The accent colours a user can pick. One accent is used for the primary
 * button, the active pill, progress bars and little else; everything
 * around it stays neutral.
 */
enum class Accent(val label: String, val color: Color) {
    SYSTEM("System accent (Material You)", Color.Unspecified),
    VIOLET("Violet", Color(0xFF8B7CF6)),
    EMBER("Ember", Color(0xFFF08A24)),
    TEAL("Teal", Color(0xFF3FA9A2)),
    MOSS("Moss", Color(0xFF6DAA5B)),
    ROSE("Rose", Color(0xFFE0607E)),
    SLATE("Slate", Color(0xFF8A96A8));

    companion object {
        fun byName(name: String?): Accent = entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: VIOLET
    }
}

/** WCAG relative-luminance contrast ratio between two colours (1..21). */
private fun contrastRatio(a: Color, b: Color): Float {
    val l1 = a.luminance() + 0.05f
    val l2 = b.luminance() + 0.05f
    return maxOf(l1, l2) / minOf(l1, l2)
}

private const val TextContrast = 4.5f
private val LightSurfaceContainerHighest = Color(0xFFE0E0E0)
private val DarkSurfaceBright = Color(0xFF2A2A2A)
private val LightOnSurface = Color(0xFF1A1A1A)
private val DarkOnSurface = Color(0xFFECECEC)

/** Choose text for a filled accent control. */
fun onColorFor(background: Color): Color {
    val nearBlack = Color(0xFF111111)
    val whiteContrast = contrastRatio(background, Color.White)
    val nearBlackContrast = contrastRatio(background, nearBlack)
    return when {
        maxOf(whiteContrast, nearBlackContrast) < TextContrast -> Color.Black
        whiteContrast >= nearBlackContrast -> Color.White
        else -> nearBlack
    }
}

private fun readableAccent(accent: Color, dark: Boolean): Color {
    // Use the lightest dark surface or darkest light surface as the baseline.
    val surface = if (dark) DarkSurfaceBright else LightSurfaceContainerHighest
    if (contrastRatio(accent, surface) >= TextContrast) return accent

    val tint = if (dark) Color.White else Color.Black
    var low = 0f
    var high = 1f
    repeat(8) {
        val amount = (low + high) / 2
        val candidate = tint.copy(alpha = amount).compositeOver(accent)
        if (contrastRatio(candidate, surface) >= TextContrast) high = amount else low = amount
    }
    return tint.copy(alpha = high).compositeOver(accent)
}

/**
 * Neutral grey surfaces (or pure black on OLED), one accent, no tonal tint
 * anywhere. Selection colours are a wash of the accent over the surface.
 */
private fun grimScheme(dark: Boolean, accent: Color, oledBlack: Boolean): ColorScheme {
    val onA = onColorFor(accent)
    val inverseAccent = readableAccent(accent, dark = !dark)
    return if (dark) {
        val surface = if (oledBlack) Color.Black else Color(0xFF0E0E0E)
        val onSurface = DarkOnSurface
        val accentContainer = accent.copy(alpha = 0.32f).compositeOver(surface)
        darkColorScheme(
            primary = accent,
            onPrimary = onA,
            secondary = accent,
            onSecondary = onA,
            tertiary = accent,
            onTertiary = onA,
            primaryContainer = accentContainer,
            onPrimaryContainer = onSurface,
            secondaryContainer = accent.copy(alpha = 0.24f).compositeOver(surface),
            onSecondaryContainer = onSurface,
            tertiaryContainer = accentContainer,
            onTertiaryContainer = onSurface,
            surface = surface,
            onSurface = onSurface,
            background = surface,
            onBackground = onSurface,
            surfaceVariant = if (oledBlack) Color(0xFF0F0F0F) else Color(0xFF242424),
            onSurfaceVariant = Color(0xFFA3A3A3),
            // 3:1 against the surface and the cards, the least a control's
            // boundary needs; outlineVariant stays a decorative hairline.
            outline = Color(0xFF6A6A6A),
            outlineVariant = if (oledBlack) Color(0xFF1C1C1C) else Color(0xFF262626),
            surfaceTint = Color.Transparent,
            inverseSurface = LightSurfaceContainerHighest,
            inverseOnSurface = LightOnSurface,
            inversePrimary = inverseAccent,
            surfaceDim = surface,
            surfaceBright = DarkSurfaceBright,
            surfaceContainerLowest = if (oledBlack) Color.Black else Color(0xFF0A0A0A),
            surfaceContainerLow = if (oledBlack) Color.Black else Color(0xFF141414),
            surfaceContainer = if (oledBlack) Color(0xFF050505) else Color(0xFF181818),
            surfaceContainerHigh = if (oledBlack) Color(0xFF0A0A0A) else Color(0xFF1E1E1E),
            surfaceContainerHighest = if (oledBlack) Color(0xFF0F0F0F) else Color(0xFF242424),
            // The fixed roles default to the library's baseline purple.
            primaryFixed = accent,
            primaryFixedDim = accent,
            onPrimaryFixed = onA,
            onPrimaryFixedVariant = onA,
            secondaryFixed = accent,
            secondaryFixedDim = accent,
            onSecondaryFixed = onA,
            onSecondaryFixedVariant = onA,
            tertiaryFixed = accent,
            tertiaryFixedDim = accent,
            onTertiaryFixed = onA,
            onTertiaryFixedVariant = onA,
        )
    } else {
        val surface = Color(0xFFF6F6F6)
        val onSurface = LightOnSurface
        val accentContainer = accent.copy(alpha = 0.22f).compositeOver(surface)
        lightColorScheme(
            primary = accent,
            onPrimary = onA,
            secondary = accent,
            onSecondary = onA,
            tertiary = accent,
            onTertiary = onA,
            primaryContainer = accentContainer,
            onPrimaryContainer = onSurface,
            secondaryContainer = accent.copy(alpha = 0.18f).compositeOver(surface),
            onSecondaryContainer = onSurface,
            tertiaryContainer = accentContainer,
            onTertiaryContainer = onSurface,
            surface = surface,
            onSurface = onSurface,
            background = surface,
            onBackground = onSurface,
            surfaceVariant = LightSurfaceContainerHighest,
            onSurfaceVariant = Color(0xFF5C5C5C),
            outline = Color(0xFF808080),
            outlineVariant = Color(0xFFDADADA),
            surfaceTint = Color.Transparent,
            inverseSurface = DarkSurfaceBright,
            inverseOnSurface = DarkOnSurface,
            inversePrimary = inverseAccent,
            surfaceDim = Color(0xFFE4E4E4),
            surfaceBright = Color.White,
            surfaceContainerLowest = Color.White,
            surfaceContainerLow = Color(0xFFF1F1F1),
            surfaceContainer = Color(0xFFECECEC),
            surfaceContainerHigh = Color(0xFFE6E6E6),
            surfaceContainerHighest = LightSurfaceContainerHighest,
            // The fixed roles default to the library's baseline purple.
            primaryFixed = accent,
            primaryFixedDim = accent,
            onPrimaryFixed = onA,
            onPrimaryFixedVariant = onA,
            secondaryFixed = accent,
            secondaryFixedDim = accent,
            onSecondaryFixed = onA,
            onSecondaryFixedVariant = onA,
            tertiaryFixed = accent,
            tertiaryFixedDim = accent,
            onTertiaryFixed = onA,
            onTertiaryFixedVariant = onA,
        )
    }
}

@Composable
internal fun ThemeMode.isDarkTheme(): Boolean = when (this) {
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

@Composable
internal fun Accent.resolveColor(dark: Boolean): Color {
    val base = when {
        this != Accent.SYSTEM -> color
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> Accent.VIOLET.color
        dark -> dynamicDarkColorScheme(LocalContext.current).primary
        else -> dynamicLightColorScheme(LocalContext.current).primary
    }
    return readableAccent(base, dark)
}

@Composable
fun GrimReaderTheme(
    mode: ThemeMode,
    accent: Accent,
    oledBlack: Boolean,
    content: @Composable () -> Unit,
) {
    val dark = mode.isDarkTheme()
    val scheme = grimScheme(dark, accent.resolveColor(dark), oledBlack)
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    MaterialTheme(
        colorScheme = scheme,
        typography = GrimTypography,
        shapes = GrimShapes,
        content = content,
    )
}
