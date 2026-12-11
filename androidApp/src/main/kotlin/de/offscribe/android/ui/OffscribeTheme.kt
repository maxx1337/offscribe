package de.offscribe.android.ui

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext

/** Offscribe's teal (Material 3 tonal palette); the same colors as the iOS accent color. */
private val Light = lightColorScheme(
    primary = Color(0xFF006A6A), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF9CF1F0), onPrimaryContainer = Color(0xFF002020),
    secondary = Color(0xFF4A6363), onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCCE8E7), onSecondaryContainer = Color(0xFF051F1F),
    tertiary = Color(0xFF4B607C), onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD3E4FF), onTertiaryContainer = Color(0xFF041C35),
    background = Color(0xFFFAFDFC), onBackground = Color(0xFF191C1C),
    surface = Color(0xFFFAFDFC), onSurface = Color(0xFF191C1C),
    surfaceVariant = Color(0xFFDAE5E4), onSurfaceVariant = Color(0xFF3F4948),
    outline = Color(0xFF6F7979), outlineVariant = Color(0xFFBEC9C8),
    surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFF4F7F6),
    surfaceContainer = Color(0xFFEEF1F0), surfaceContainerHigh = Color(0xFFE8EBEA),
    surfaceContainerHighest = Color(0xFFE3E6E5),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF80D5D4), onPrimary = Color(0xFF003737),
    primaryContainer = Color(0xFF004F4F), onPrimaryContainer = Color(0xFF9CF1F0),
    secondary = Color(0xFFB0CCCB), onSecondary = Color(0xFF1B3534),
    secondaryContainer = Color(0xFF324B4B), onSecondaryContainer = Color(0xFFCCE8E7),
    tertiary = Color(0xFFB3C8E8), onTertiary = Color(0xFF1C314B),
    tertiaryContainer = Color(0xFF334863), onTertiaryContainer = Color(0xFFD3E4FF),
    background = Color(0xFF101414), onBackground = Color(0xFFE0E3E2),
    surface = Color(0xFF101414), onSurface = Color(0xFFE0E3E2),
    surfaceVariant = Color(0xFF3F4948), onSurfaceVariant = Color(0xFFBEC9C8),
    outline = Color(0xFF889392), outlineVariant = Color(0xFF3F4948),
    surfaceContainerLowest = Color(0xFF0B0F0F), surfaceContainerLow = Color(0xFF191C1C),
    surfaceContainer = Color(0xFF1D2020), surfaceContainerHigh = Color(0xFF272B2A),
    surfaceContainerHighest = Color(0xFF323535),
)

/** Whether to use the colors of the wallpaper (Material You) instead of Offscribe's teal. Off by default. */
object ThemeSettings {
    private const val PREFS = "darstellung"
    private const val KEY_DYNAMIC = "farben_vom_hintergrund"

    var dynamicColor by mutableStateOf(false)
        private set

    fun load(context: Context) {
        dynamicColor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_DYNAMIC, false)
    }

    fun setDynamicColor(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_DYNAMIC, value).apply()
        dynamicColor = value
    }
}

/** Light or dark as the system is set; minSdk 31 always has dynamic colors available. */
@Composable
fun OffscribeTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        ThemeSettings.dynamicColor -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> Dark
        else -> Light
    }
    MaterialTheme(colorScheme = colors, content = content)
}

/**
 * Status colors Material 3 has no role for. Darker in light mode, lighter in dark mode, so text keeps at least
 * 4.5:1 on surfaces and cards (WCAG AA); also correct with dynamic colors, which keep surfaces light or dark.
 */
object StatusColors {
    /** "Works", "Bereit": #17702F (6.2:1 on white) or #6DD58C (> 9:1 on dark surfaces). */
    val success: Color @Composable get() = if (isDark()) Color(0xFF6DD58C) else Color(0xFF17702F)

    /** Warnings, "Pausiert": #8B5000 (6.5:1 on white) or #FFB95C (> 10:1 on dark surfaces). */
    val warning: Color @Composable get() = if (isDark()) Color(0xFFFFB95C) else Color(0xFF8B5000)

    @Composable
    private fun isDark(): Boolean = MaterialTheme.colorScheme.surface.luminance() < 0.5f
}
