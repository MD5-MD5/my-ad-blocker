package com.myapps.adblocker.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

val ShieldEmerald = Color(0xFF10B981)
val ShieldEmeraldDark = Color(0xFF059669)
val ShieldSlate = Color(0xFF0B1F24)
val ShieldRed = Color(0xFFEF4444)
val ShieldAmber = Color(0xFFF59E0B)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF34D399),
    onPrimary = Color(0xFF003824),
    primaryContainer = Color(0xFF0A4D36),
    onPrimaryContainer = Color(0xFFA7F3D0),
    secondary = Color(0xFF6EE7B7),
    onSecondary = Color(0xFF003824),
    secondaryContainer = Color(0xFF1A343B),
    onSecondaryContainer = Color(0xFFD1FAE5),
    background = Color(0xFF0B1215),
    onBackground = Color(0xFFE6EEF0),
    surface = Color(0xFF0F191D),
    onSurface = Color(0xFFE6EEF0),
    surfaceVariant = Color(0xFF17262C),
    onSurfaceVariant = Color(0xFF9FB4BC),
    error = Color(0xFFF87171),
    errorContainer = Color(0xFF4C1D1D),
    onErrorContainer = Color(0xFFFECACA),
    outline = Color(0xFF2D434B)
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF047857),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD1FAE5),
    onPrimaryContainer = Color(0xFF064E3B),
    secondary = Color(0xFF0D9488),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0F2F1),
    onSecondaryContainer = Color(0xFF0F3D39),
    background = Color(0xFFF5F8F7),
    onBackground = Color(0xFF0E1B1E),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0E1B1E),
    surfaceVariant = Color(0xFFE7EFEC),
    onSurfaceVariant = Color(0xFF425A5F),
    error = Color(0xFFDC2626),
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
    outline = Color(0xFFCBD9D6)
)

@Composable
fun MyAdBlockerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
