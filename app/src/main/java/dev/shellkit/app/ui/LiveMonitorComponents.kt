package dev.shellkit.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.shellkit.app.data.PipelineRunState
import dev.shellkit.app.data.StepStatus
import dev.shellkit.app.data.SystemMonitor
import dev.shellkit.app.ui.theme.shellKitErrorAccent
import dev.shellkit.app.ui.theme.shellKitSuccessColor

private val ConsoleBg = Color(0xFF0D1117)
private val ConsoleBorder = Color(0xFF263040)
private val ConsoleTextNormal = Color(0xFFE2E8F0)
private val ConsoleTextAccent = Color(0xFF38BDF8)
private val ConsoleTextError = Color(0xFFF87171)
private val ConsoleTextMuted = Color(0xFF94A3B8)

private fun consoleLineColor(line: String): Color = when {
    line.contains("[RED]") || line.contains("[ERROR]") || line.contains("failed", ignoreCase = true) -> ConsoleTextError
    line.contains("stage:") || line.contains("progress:") || line.contains("shaders:") -> ConsoleTextAccent
    else -> ConsoleTextNormal
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveActivityConsoleCard(
    state: PipelineRunState,
    canUsePip: Boolean = false,
    pipAutoEnterEnabled: Boolean = true,
    onTogglePipAutoEnter: (Boolean) -> Unit = {},
    onEnterPip: () -> Unit = {},
) {
    if (!state.isRunning && state.liveLogLines.isEmpty()) return

    val cs = MaterialTheme.colorScheme
    val successColor = shellKitSuccessColor()
    val errorColor = shellKitErrorAccent()
    var consoleExpanded by rememberSaveable { mutableStateOf(true) }

    val pulseAlpha = if (state.isRunning) {
        val transition = rememberInfiniteTransition(label = "live_dot")
        transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 850),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "live_dot_alpha",
        ).value
    } else {
        1f
    }

    val dotColor = when {
        state.isRunning -> cs.primary
        state.errorSummary != null || state.unsupportedReport != null -> errorColor
        else -> successColor
    }

    val activeStep = state.steps.firstOrNull { it.status == StepStatus.RUNNING }
    val overallPct = SystemMonitor.computeOverallPercent(state.steps)
    val telemetry = state.telemetry
    val listState = rememberLazyListState()

    LaunchedEffect(state.liveLogLines.size, consoleExpanded) {
        if (consoleExpanded && state.liveLogLines.isNotEmpty()) {
            listState.scrollToItem(state.liveLogLines.lastIndex)
        }
    }

    Surface(
        color = cs.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(
            width = if (state.isRunning) 1.5.dp else 1.dp,
            color = if (state.isRunning) cs.primary.copy(alpha = 0.55f) else cs.outline.copy(alpha = 0.45f),
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .size(9.dp)
                        .alpha(pulseAlpha)
                        .clip(CircleShape)
                        .background(dotColor),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (state.isRunning) "Live Activity" else "Run Activity",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                )
                if (telemetry != null) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = SystemMonitor.formatElapsed(telemetry.elapsedSec),
                        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                        color = cs.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.weight(1f))
                if (state.isRunning && canUsePip) {
                    Surface(
                        color = cs.primaryContainer.copy(alpha = 0.7f),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(onClick = onEnterPip),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PictureInPictureAlt,
                                contentDescription = "Pop out mini monitor",
                                tint = cs.onPrimaryContainer,
                                modifier = Modifier.size(14.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Pop Out",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onPrimaryContainer,
                            )
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                }
                Surface(
                    color = cs.surfaceVariant.copy(alpha = 0.7f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { consoleExpanded = !consoleExpanded },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp),
                    ) {
                        Icon(
                            imageVector = if (consoleExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = if (consoleExpanded) "Hide console" else "Show console",
                            tint = cs.onSurfaceVariant,
                            modifier = Modifier.size(15.dp),
                        )
                        Text(
                            text = if (consoleExpanded) "Hide" else "Console",
                            style = MaterialTheme.typography.labelSmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
            }

            if (state.isRunning) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { (overallPct / 100f).coerceIn(0.02f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp)),
                )
                if (activeStep != null) {
                    Spacer(Modifier.height(5.dp))
                    Text(
                        text = "${activeStep.id.title}: ${activeStep.detail}",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (telemetry != null || canUsePip) {
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    telemetry?.cpuPercent?.let { cpu ->
                        TelemetryPill(label = "CPU $cpu%")
                    }
                    if (telemetry != null && telemetry.ramTotalMb > 0L) {
                        TelemetryPill(label = "RAM ${SystemMonitor.formatRamGb(telemetry.ramUsedMb, telemetry.ramTotalMb)}")
                    }
                    if (telemetry != null && telemetry.appRamMb > 0L) {
                        TelemetryPill(label = "App ${telemetry.appRamMb} MB")
                    }
                    if (canUsePip) {
                        Surface(
                            color = if (pipAutoEnterEnabled) {
                                cs.secondaryContainer.copy(alpha = 0.85f)
                            } else {
                                cs.surfaceVariant.copy(alpha = 0.65f)
                            },
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onTogglePipAutoEnter(!pipAutoEnterEnabled) },
                        ) {
                            Text(
                                text = if (pipAutoEnterEnabled) "Auto PiP: On" else "Auto PiP: Off",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = if (pipAutoEnterEnabled) cs.onSecondaryContainer else cs.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = consoleExpanded,
                enter = fadeIn() + expandVertically(),
                exit = fadeOut() + shrinkVertically(),
            ) {
                Column {
                    Spacer(Modifier.height(8.dp))
                    Surface(
                        color = ConsoleBg,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, ConsoleBorder),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (state.liveLogLines.isEmpty()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Terminal,
                                    contentDescription = null,
                                    tint = ConsoleTextMuted,
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "Waiting for pipeline activity...",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.5.sp,
                                    color = ConsoleTextMuted,
                                )
                            }
                        } else {
                            LazyColumn(
                                state = listState,
                                userScrollEnabled = false,
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 84.dp, max = 148.dp)
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                            ) {
                                items(state.liveLogLines) { line ->
                                    Text(
                                        text = line,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 10.5.sp,
                                        lineHeight = 14.sp,
                                        color = consoleLineColor(line),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TelemetryPill(label: String) {
    val cs = MaterialTheme.colorScheme
    Surface(
        color = cs.surfaceVariant.copy(alpha = 0.7f),
        shape = RoundedCornerShape(8.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = cs.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
fun PipMonitorOverlay(state: PipelineRunState) {
    val successColor = shellKitSuccessColor()
    val errorColor = shellKitErrorAccent()
    val overallPct = SystemMonitor.computeOverallPercent(state.steps)
    val activeStep = state.steps.firstOrNull { it.status == StepStatus.RUNNING }
    val telemetry = state.telemetry
    val title = state.targetLabel.ifBlank { "ShellKit" }

    val statusColor = when {
        state.isRunning -> ConsoleTextAccent
        state.errorSummary != null || state.unsupportedReport != null -> errorColor
        else -> successColor
    }
    val statusText = when {
        state.isRunning -> activeStep?.detail?.ifBlank { activeStep.id.title } ?: "Working..."
        state.completedPnkName != null -> "Done: ${state.completedPnkName}"
        state.errorSummary != null -> "Failed — tap to view log"
        state.unsupportedReport != null -> "Unsupported title"
        else -> "Ready"
    }

    Surface(
        color = ConsoleBg,
        modifier = Modifier.fillMaxSize(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(statusColor),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = title,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ConsoleTextNormal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (telemetry != null) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = SystemMonitor.formatElapsed(telemetry.elapsedSec),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = ConsoleTextAccent,
                    )
                }
            }

            LinearProgressIndicator(
                progress = { if (state.isRunning) (overallPct / 100f).coerceIn(0.03f, 1f) else 1f },
                color = statusColor,
                trackColor = ConsoleBorder,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp)),
            )

            Text(
                text = statusText,
                fontSize = 9.5.sp,
                color = ConsoleTextNormal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            if (telemetry != null) {
                Text(
                    text = SystemMonitor.formatTelemetrySummary(telemetry),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                    color = ConsoleTextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val tail = state.liveLogLines.takeLast(4)
            if (tail.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                    tail.forEach { line ->
                        Text(
                            text = line,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 8.5.sp,
                            lineHeight = 11.sp,
                            color = consoleLineColor(line),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
