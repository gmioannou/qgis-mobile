package org.qgisplatform.mobile.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = Color(0xFF1976B9),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFEDF7FF),
    onPrimaryContainer = Color(0xFF0D5F9C),
    secondary = Color(0xFF4AA3DF),
    background = Color(0xFFF6F9FC),
    onBackground = Color(0xFF17212B),
    surface = Color.White,
    onSurface = Color(0xFF17212B),
    onSurfaceVariant = Color(0xFF5D6B73),
    surfaceContainerHighest = Color(0xFFEDF7FF),
    surfaceTint = Color(0xFF4AA3DF),
    outline = Color(0xFF5D6B73),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8FCAEF),
    onPrimary = Color(0xFF073653),
    primaryContainer = Color(0xFF124E78),
    onPrimaryContainer = Color(0xFFEDF7FF),
    secondary = Color(0xFF4AA3DF),
    background = Color(0xFF101820),
    onBackground = Color(0xFFEDF7FF),
    surface = Color(0xFF101820),
    onSurface = Color(0xFFEDF7FF),
    onSurfaceVariant = Color(0xFFB7C9D8),
    surfaceContainerHighest = Color(0xFF203648),
    surfaceTint = Color(0xFF4AA3DF),
    outline = Color(0xFF8DA5B7),
)

@Composable
fun QgisMobileTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        content = content,
    )
}
