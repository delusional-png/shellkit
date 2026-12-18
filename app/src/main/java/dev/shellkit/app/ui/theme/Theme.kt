package dev.shellkit.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object ShellKitColors {
    val Background = Color(0xFF0E141B)
    val Surface = Color(0xFF151D27)
    val SurfaceElevated = Color(0xFF1C2735)
    val Border = Color(0xFF283648)
    val Accent = Color(0xFF19D3F3)
    val AccentMuted = Color(0xFF123A46)
    val TextPrimary = Color(0xFFF3F6FA)
    val TextSecondary = Color(0xFF94A3B8)
    val Success = Color(0xFF22C55E)
    val Warning = Color(0xFFF59E0B)
    val Error = Color(0xFFEF4444)
}

private val ShellKitColorScheme = darkColorScheme(
    primary = ShellKitColors.Accent,
    onPrimary = Color(0xFF061319),
    primaryContainer = ShellKitColors.AccentMuted,
    onPrimaryContainer = ShellKitColors.TextPrimary,
    background = ShellKitColors.Background,
    onBackground = ShellKitColors.TextPrimary,
    surface = ShellKitColors.Surface,
    onSurface = ShellKitColors.TextPrimary,
    surfaceVariant = ShellKitColors.SurfaceElevated,
    onSurfaceVariant = ShellKitColors.TextSecondary,
    outline = ShellKitColors.Border,
    error = ShellKitColors.Error,
    onError = Color.White,
)

@Composable
fun ShellKitTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ShellKitColorScheme,
        content = content
    )
}
