package com.pdf360.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.pdf360.app.model.AppThemeMode

// Style A: Deep AMOLED (Pitch-black battery-saving dark mode with crisp cyan & warm amber accents)
private val DeepAmoledScheme = darkColorScheme(
    primary = Color(0xFF8BE2EC),
    onPrimary = Color(0xFF042024),
    primaryContainer = Color(0xFF14353A),
    onPrimaryContainer = Color(0xFFCCF6FA),
    secondary = Color(0xFFE6B566),
    onSecondary = Color(0xFF2B1C03),
    secondaryContainer = Color(0xFF332611),
    onSecondaryContainer = Color(0xFFFFE2B3),
    background = Color(0xFF000000),
    onBackground = Color(0xFFF2F4F7),
    surface = Color(0xFF0A0C0E),
    onSurface = Color(0xFFF2F4F7),
    surfaceVariant = Color(0xFF171A1F),
    onSurfaceVariant = Color(0xFFA7B0BC),
    outline = Color(0xFF2D333B)
)

// Style B: Warm Paper (Book-like ivory surface with deep ink-navy & muted terracotta accents)
private val WarmPaperScheme = lightColorScheme(
    primary = Color(0xFFB55D3C),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFF6E2D7),
    onPrimaryContainer = Color(0xFF3E190B),
    secondary = Color(0xFF1E2D45),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE4E9F2),
    onSecondaryContainer = Color(0xFF142033),
    background = Color(0xFFF8F2E8),
    onBackground = Color(0xFF1D1B18),
    surface = Color(0xFFFFFBF4),
    onSurface = Color(0xFF1D1B18),
    surfaceVariant = Color(0xFFEDE4D5),
    onSurfaceVariant = Color(0xFF5D564C),
    outline = Color(0xFFD6CBB8)
)

@Composable
fun Pdf360Theme(
    themeMode: AppThemeMode,
    content: @Composable () -> Unit
) {
    val useAmoled = when (themeMode) {
        AppThemeMode.DEEP_AMOLED -> true
        AppThemeMode.WARM_PAPER -> false
        AppThemeMode.AUTO -> isSystemInDarkTheme()
    }

    MaterialTheme(
        colorScheme = if (useAmoled) DeepAmoledScheme else WarmPaperScheme,
        content = content
    )
}
