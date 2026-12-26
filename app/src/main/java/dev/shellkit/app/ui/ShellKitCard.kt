package dev.shellkit.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.shellkit.app.ui.theme.ShellKitDimens

/**
 * Unified Material 3 tonal card used across ShellKit screens for consistent corner radii,
 * padding, tonal depth, and subtle border hierarchy.
 */
@Composable
fun ShellKitCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLow,
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f),
    borderWidth: Dp = 1.dp,
    tonalElevation: Dp = 1.dp,
    contentPadding: Dp = ShellKitDimens.CardPadding,
    animateSize: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .then(if (animateSize) Modifier.animateContentSize() else Modifier),
        shape = RoundedCornerShape(ShellKitDimens.CardRadius),
        color = containerColor,
        tonalElevation = tonalElevation,
        border = BorderStroke(borderWidth, borderColor),
    ) {
        Column(modifier = Modifier.padding(contentPadding), content = content)
    }
}
