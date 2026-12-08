package io.github.kylian1999.shutterbridge.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Accent = Color(0xFFFF7A1A)
val Ok = Color(0xFF4CD08A)
val Muted = Color(0xFF8C9099)

private val colors = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF1A0E05),
    primaryContainer = Color(0xFF3A2414),
    onPrimaryContainer = Color(0xFFFFD9BF),
    secondary = Color(0xFFB9BDC6),
    background = Color(0xFF0E0F11),
    onBackground = Color(0xFFECEDEF),
    surface = Color(0xFF0E0F11),
    onSurface = Color(0xFFECEDEF),
    surfaceVariant = Color(0xFF1C1E22),
    onSurfaceVariant = Color(0xFFB9BDC6),
    surfaceContainer = Color(0xFF17191C),
    surfaceContainerHigh = Color(0xFF1F2125),
    surfaceContainerHighest = Color(0xFF272A2F),
    outline = Color(0xFF3A3D43),
    outlineVariant = Color(0xFF2A2D32),
    error = Color(0xFFFF6B6B),
)

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, content = content)
}
