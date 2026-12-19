package dev.shellkit.app.ui.theme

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
    val SuccessLight = Color(0xFF15803D)
    val Warning = Color(0xFFF59E0B)
    val Error = Color(0xFFEF4444)
}

private val ShellKitDarkColorScheme = darkColorScheme(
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
    errorContainer = Color(0xFF3B1216),
    onErrorContainer = Color(0xFFFFDAD6),
)

private val ShellKitLightColorScheme = lightColorScheme(
    primary = Color(0xFF00687A),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFACEDFF),
    onPrimaryContainer = Color(0xFF001F26),
    background = Color(0xFFF7FAFC),
    onBackground = Color(0xFF111827),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF111827),
    surfaceVariant = Color(0xFFEBF1F5),
    onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFFCBD5E1),
    error = Color(0xFFDC2626),
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
)

@Composable
fun shellKitSuccessColor(): Color {
    return if (isSystemInDarkTheme()) ShellKitColors.Success else ShellKitColors.SuccessLight
}

@Composable
fun shellKitErrorAccent(): Color {
    return if (isSystemInDarkTheme()) Color(0xFFF43F5E) else Color(0xFFE11D48)
}

@Composable
fun shellKitErrorSurface(): Color {
    return if (isSystemInDarkTheme()) Color(0xFF261116) else Color(0xFFFFF1F2)
}

@Composable
fun shellKitOnErrorSurface(): Color {
    return if (isSystemInDarkTheme()) Color(0xFFFFE4E6) else Color(0xFF881337)
}

@Composable
fun ShellKitTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> ShellKitDarkColorScheme
        else -> ShellKitLightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content,
    )
}
