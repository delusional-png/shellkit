package dev.shellkit.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

object ShellKitDimens {
    val CardRadius = 16.dp
    val ControlRadius = 12.dp
    val ChipRadius = 8.dp
    val SheetRadius = 20.dp
    val CardPadding = 16.dp
    val CompactPadding = 12.dp
    val SectionGap = 12.dp
}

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
    val WarningLight = Color(0xFFB45309)
    val Error = Color(0xFFEF4444)
}

@Immutable
data class ShellKitSemanticColors(
    val success: Color,
    val warning: Color,
    val warningSurface: Color,
    val onWarningSurface: Color,
    val errorAccent: Color,
    val errorSurface: Color,
    val onErrorSurface: Color,
)

private val DarkSemanticColors = ShellKitSemanticColors(
    success = ShellKitColors.Success,
    warning = ShellKitColors.Warning,
    warningSurface = Color(0xFF2A200B),
    onWarningSurface = Color(0xFFFEF3C7),
    errorAccent = Color(0xFFF43F5E),
    errorSurface = Color(0xFF261116),
    onErrorSurface = Color(0xFFFFE4E6),
)

private val LightSemanticColors = ShellKitSemanticColors(
    success = ShellKitColors.SuccessLight,
    warning = ShellKitColors.WarningLight,
    warningSurface = Color(0xFFFFFBEB),
    onWarningSurface = Color(0xFF78350F),
    errorAccent = Color(0xFFE11D48),
    errorSurface = Color(0xFFFFF1F2),
    onErrorSurface = Color(0xFF881337),
)

val LocalShellKitSemanticColors = staticCompositionLocalOf { DarkSemanticColors }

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
    surfaceContainerLowest = Color(0xFF0A0F15),
    surfaceContainerLow = Color(0xFF131B24),
    surfaceContainer = ShellKitColors.Surface,
    surfaceContainerHigh = ShellKitColors.SurfaceElevated,
    surfaceContainerHighest = Color(0xFF223042),
    outline = ShellKitColors.Border,
    outlineVariant = Color(0xFF223042),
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
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF2F6FA),
    surfaceContainer = Color(0xFFECF2F7),
    surfaceContainerHigh = Color(0xFFE3ECF3),
    surfaceContainerHighest = Color(0xFFD9E4EE),
    outline = Color(0xFFCBD5E1),
    outlineVariant = Color(0xFFE2E8F0),
    error = Color(0xFFDC2626),
    onError = Color.White,
    errorContainer = Color(0xFFFEE2E2),
    onErrorContainer = Color(0xFF7F1D1D),
)

@Composable
fun shellKitSuccessColor(): Color = LocalShellKitSemanticColors.current.success

@Composable
fun shellKitWarningColor(): Color = LocalShellKitSemanticColors.current.warning

@Composable
fun shellKitWarningSurface(): Color = LocalShellKitSemanticColors.current.warningSurface

@Composable
fun shellKitOnWarningSurface(): Color = LocalShellKitSemanticColors.current.onWarningSurface

@Composable
fun shellKitErrorAccent(): Color = LocalShellKitSemanticColors.current.errorAccent

@Composable
fun shellKitErrorSurface(): Color = LocalShellKitSemanticColors.current.errorSurface

@Composable
fun shellKitOnErrorSurface(): Color = LocalShellKitSemanticColors.current.onErrorSurface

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
    val semantics = if (darkTheme) DarkSemanticColors else LightSemanticColors

    CompositionLocalProvider(LocalShellKitSemanticColors provides semantics) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content,
        )
    }
}
