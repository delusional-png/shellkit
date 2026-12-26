package dev.shellkit.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import dev.shellkit.app.BuildConfig
import dev.shellkit.app.data.PipelineRunState
import dev.shellkit.app.data.PipelineStepState
import dev.shellkit.app.data.StepStatus
import dev.shellkit.app.data.SupportReporter
import dev.shellkit.app.data.UnsupportedReportInput
import dev.shellkit.app.ui.theme.ShellKitDimens
import dev.shellkit.app.ui.theme.shellKitErrorAccent
import dev.shellkit.app.ui.theme.shellKitErrorSurface
import dev.shellkit.app.ui.theme.shellKitOnErrorSurface
import dev.shellkit.app.ui.theme.shellKitOnWarningSurface
import dev.shellkit.app.ui.theme.shellKitSuccessColor
import dev.shellkit.app.ui.theme.shellKitWarningColor
import dev.shellkit.app.ui.theme.shellKitWarningSurface

@Composable
fun AnimatedPipelineDeck(
    state: PipelineRunState,
    onShareLogs: () -> Unit,
    onCopyLogs: () -> Unit,
    onRequestSupport: (UnsupportedReportInput) -> Unit,
    onCopyReport: (UnsupportedReportInput) -> Unit,
    onShareCompletedPnk: (String) -> Unit,
    onSaveCompletedPnk: (String) -> Unit = {},
    onOpenInPeanutsNative: (String) -> Unit = {},
    onOpenHistory: () -> Unit,
    onPickNextGame: () -> Unit,
    onReportGameIssue: () -> Unit = {},
    onPushInTermux: (String, String?) -> Unit = { _, _ -> },
    onCopyAiFixPrompt: () -> Unit = {},
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        state.steps.forEachIndexed { index, step ->
            StepDepthCard(stepNumber = index + 1, step = step)
        }

        AnimatedVisibility(
            visible = state.completedPnkName != null,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            state.completedPnkName?.let { profileName ->
                val resolvedTid = state.completedTitleId ?: profileName.substringBefore("-")
                CompletedKitCard(
                    fileName = profileName,
                    titleId = state.completedTitleId,
                    exportDir = state.completedExportDir,
                    runtimeWarning = state.runtimeWarning,
                    onShare = { onShareCompletedPnk(profileName) },
                    onSavePnk = { onSaveCompletedPnk(resolvedTid) },
                    onPushInTermux = {
                        onPushInTermux(resolvedTid, state.completedExportDir)
                    },
                    onOpenHistory = onOpenHistory,
                    onPickNextGame = onPickNextGame,
                    onReportGameIssue = onReportGameIssue,
                )
            }
        }

        AnimatedVisibility(
            visible = state.errorSummary != null && state.unsupportedReport == null,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            state.errorSummary?.let { err ->
                FailureLogPromptCard(
                    errorMessage = err,
                    onShareLogs = onShareLogs,
                    onCopyLogs = onCopyLogs,
                    onReportGameIssue = onReportGameIssue,
                    onCopyAiFixPrompt = onCopyAiFixPrompt,
                )
            }
        }

        AnimatedVisibility(
            visible = state.unsupportedReport != null,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically(),
        ) {
            state.unsupportedReport?.let { report ->
                UnsupportedTitleCard(
                    report = report,
                    onRequestSupport = { onRequestSupport(report) },
                    onCopyReport = { onCopyReport(report) },
                    onShareLogs = onShareLogs,
                    onCopyAiFixPrompt = onCopyAiFixPrompt,
                )
            }
        }
    }
}

@Composable
private fun CompletedKitCard(
    fileName: String,
    titleId: String?,
    exportDir: String?,
    runtimeWarning: String? = null,
    onShare: () -> Unit,
    onSavePnk: () -> Unit = {},
    onPushInTermux: () -> Unit,
    onOpenHistory: () -> Unit,
    onPickNextGame: () -> Unit,
    onReportGameIssue: () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val successColor = shellKitSuccessColor()

    Surface(
        color = cs.surface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.5.dp, successColor.copy(alpha = 0.7f)),
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Inventory2,
                    contentDescription = null,
                    tint = successColor,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Verified Game Profile Ready",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (BuildConfig.PNK_ONLY) {
                    "Profile ready for ${titleId ?: fileName.substringBefore("-")}. Tap Save / Export .pnk below, or manage all new & earlier profiles in the PNK tab."
                } else if (!exportDir.isNullOrBlank()) {
                    "$fileName saved. Flat TSVs exported to $exportDir"
                } else {
                    "$fileName saved to History."
                },
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
            if (!runtimeWarning.isNullOrBlank()) {
                val warnColor = shellKitWarningColor()
                val warnSurface = shellKitWarningSurface()
                val onWarnSurface = shellKitOnWarningSurface()
                Spacer(Modifier.height(10.dp))
                Surface(
                    color = warnSurface,
                    shape = RoundedCornerShape(ShellKitDimens.ControlRadius),
                    border = BorderStroke(1.dp, warnColor.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = warnColor,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = runtimeWarning,
                            style = MaterialTheme.typography.bodySmall,
                            color = onWarnSurface,
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Surface(
                color = cs.background,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, cs.outline.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = "What to do next:",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurface,
                    )
                    if (BuildConfig.PNK_ONLY) {
                        Text(
                            text = "1. Tap Save / Export .pnk below to generate and save your .pnk v1 kit.",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                        Text(
                            text = "2. Open the PNK tab anytime to view and export this or any earlier extracted profile.",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    } else {
                        Text(
                            text = "1. Push in Termux: copies dm/games/${titleId ?: "<TID>"}/ to your Peanuts Native fork and pushes a branch to GitHub (triggers CI APK build or PR).",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                        Text(
                            text = "2. Or Share .zip: send the profile to a PC or attach it to a GitHub PR.",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                        Text(
                            text = "3. Install the updated Peanuts Native APK and build the game normally.",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (BuildConfig.PNK_ONLY) {
                    Button(
                        onClick = onSavePnk,
                        modifier = Modifier.fillMaxWidth().height(46.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = cs.primary,
                            contentColor = cs.onPrimary,
                        ),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Rounded.Inventory2, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Save / Export .pnk", fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                } else {
                    Button(
                        onClick = onPushInTermux,
                        modifier = Modifier.weight(1.15f).height(44.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = cs.primary,
                            contentColor = cs.onPrimary,
                        ),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Rounded.Terminal, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Push in Termux", fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onShare,
                        modifier = Modifier.weight(0.85f).height(44.dp),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Share .zip", maxLines = 1)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onOpenHistory,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Rounded.History, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("History")
                }
                OutlinedButton(
                    onClick = onPickNextGame,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Rounded.AddCircleOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Next Game")
                }
            }

            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onReportGameIssue,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
            ) {
                Icon(Icons.Rounded.BugReport, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Game glitches or won't boot? Report Issue on GitHub")
            }
        }
    }
}

@Composable
private fun FailureLogPromptCard(
    errorMessage: String,
    onShareLogs: () -> Unit,
    onCopyLogs: () -> Unit,
    onReportGameIssue: () -> Unit = {},
    onCopyAiFixPrompt: () -> Unit = {},
) {
    val errAccent = shellKitErrorAccent()
    val errSurface = shellKitErrorSurface()
    val onErrSurface = shellKitOnErrorSurface()

    Surface(
        color = errSurface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.2.dp, errAccent.copy(alpha = 0.7f)),
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = errAccent,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Step Failed",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = onErrSurface,
                )
            }
            Spacer(Modifier.height(6.dp))
            val filteredLines = errorMessage.lines().filter { !it.trim().startsWith("progress:") }
            val compactMsg = if (filteredLines.size > 12) {
                filteredLines.take(12).joinToString("\n") + "\n... (tap Share Error Log or Copy Log for full details)"
            } else {
                filteredLines.joinToString("\n")
            }
            Text(
                text = compactMsg,
                style = MaterialTheme.typography.bodySmall,
                color = onErrSurface.copy(alpha = 0.9f),
            )
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onShareLogs,
                    modifier = Modifier.weight(1f).height(44.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = errAccent,
                        contentColor = Color.White,
                    ),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Share Log", fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = onCopyLogs,
                    modifier = Modifier.weight(1f).height(44.dp),
                    border = BorderStroke(1.dp, errAccent.copy(alpha = 0.7f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = onErrSurface),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Copy Log", fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onReportGameIssue,
                modifier = Modifier.fillMaxWidth().height(42.dp),
                border = BorderStroke(1.dp, errAccent.copy(alpha = 0.65f)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = onErrSurface),
                shape = RoundedCornerShape(10.dp),
            ) {
                Icon(Icons.Rounded.BugReport, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Report Failure & Request Fix on GitHub", fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun StepDepthCard(stepNumber: Int, step: PipelineStepState) {
    val cs = MaterialTheme.colorScheme
    val successColor = shellKitSuccessColor()
    val errAccent = shellKitErrorAccent()
    val errSurface = shellKitErrorSurface()
    val onErrSurface = shellKitOnErrorSurface()
    val isActive = step.status == StepStatus.RUNNING
    val isPending = step.status == StepStatus.PENDING
    val isErrorState = step.status == StepStatus.FAILED || step.status == StepStatus.UNSUPPORTED

    val elevation by animateDpAsState(
        targetValue = when (step.status) {
            StepStatus.RUNNING -> 12.dp
            StepStatus.FAILED, StepStatus.UNSUPPORTED -> 6.dp
            StepStatus.COMPLETED -> 2.dp
            StepStatus.PENDING -> 0.dp
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "stepElevation",
    )
    val scale by animateFloatAsState(
        targetValue = when (step.status) {
            StepStatus.RUNNING -> 1.018f
            StepStatus.COMPLETED -> 0.988f
            StepStatus.PENDING -> 0.975f
            StepStatus.FAILED, StepStatus.UNSUPPORTED -> 1.006f
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "stepScale",
    )
    val alpha by animateFloatAsState(
        targetValue = if (isPending) 0.58f else 1f,
        label = "stepAlpha",
    )

    val borderColor = when (step.status) {
        StepStatus.RUNNING -> cs.primary
        StepStatus.COMPLETED -> successColor.copy(alpha = 0.5f)
        StepStatus.UNSUPPORTED, StepStatus.FAILED -> errAccent.copy(alpha = 0.72f)
        StepStatus.PENDING -> cs.outline.copy(alpha = 0.5f)
    }
    val containerColor = when (step.status) {
        StepStatus.RUNNING -> cs.surfaceVariant
        StepStatus.UNSUPPORTED, StepStatus.FAILED -> errSurface
        else -> cs.surface
    }
    val statusIcon = when (step.status) {
        StepStatus.COMPLETED -> Icons.Rounded.CheckCircle
        StepStatus.RUNNING -> Icons.Rounded.Sync
        StepStatus.UNSUPPORTED, StepStatus.FAILED -> Icons.Rounded.ErrorOutline
        StepStatus.PENDING -> Icons.Rounded.RadioButtonUnchecked
    }
    val iconTint = when (step.status) {
        StepStatus.COMPLETED -> successColor
        StepStatus.RUNNING -> cs.primary
        StepStatus.UNSUPPORTED, StepStatus.FAILED -> errAccent
        StepStatus.PENDING -> cs.onSurfaceVariant
    }

    val spinAngle = if (isActive) {
        val spinTransition = rememberInfiniteTransition(label = "stepIconSpin")
        val angle by spinTransition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "syncRotation",
        )
        angle
    } else {
        0f
    }
    var liveElapsedMs by remember(step.id, isActive, step.startedAtMs) {
        mutableLongStateOf(
            if (isActive && step.startedAtMs > 0L) (System.currentTimeMillis() - step.startedAtMs).coerceAtLeast(0L) else 0L
        )
    }
    LaunchedEffect(step.id, isActive, step.startedAtMs) {
        if (isActive) {
            val startMs = if (step.startedAtMs > 0L) step.startedAtMs else System.currentTimeMillis()
            while (true) {
                liveElapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                delay(500L)
            }
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .scale(scale)
            .alpha(alpha),
        elevation = CardDefaults.cardElevation(defaultElevation = elevation),
        colors = CardDefaults.cardColors(containerColor = if (isActive) cs.surfaceContainerHigh else containerColor),
        border = BorderStroke(if (isActive || isErrorState) 1.5.dp else 1.dp, borderColor),
        shape = RoundedCornerShape(ShellKitDimens.CardRadius),
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = if (isActive) 14.dp else 11.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = statusIcon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier
                        .size(20.dp)
                        .graphicsLayer {
                            if (isActive) rotationZ = -spinAngle
                        },
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "$stepNumber. ${step.id.title}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isErrorState) onErrSurface else cs.onSurface,
                    )
                    if (isActive || isErrorState) {
                        Text(
                            text = step.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isErrorState) onErrSurface.copy(alpha = 0.88f) else cs.onSurfaceVariant,
                        )
                    }
                }
                val rightLabel = when {
                    step.durationMs != null -> String.format("%.1fs", step.durationMs / 1000.0)
                    isActive -> {
                        val secs = (liveElapsedMs / 1000L).coerceAtLeast(0L)
                        val timeText = if (secs >= 60L) "${secs / 60L}m ${secs % 60L}s" else "${secs}s"
                        val pct = step.progress?.let { "${(it * 100f).toInt().coerceIn(0, 100)}%" }
                        if (pct != null) "$pct · $timeText" else timeText
                    }
                    else -> null
                }
                rightLabel?.let { label ->
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = when {
                            isErrorState -> onErrSurface.copy(alpha = 0.75f)
                            isActive -> cs.primary
                            else -> cs.onSurfaceVariant
                        },
                    )
                }
            }

            AnimatedVisibility(visible = isActive) {
                Column {
                    Spacer(Modifier.height(10.dp))
                    if (step.progress != null) {
                        LinearProgressIndicator(
                            progress = { step.progress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = cs.primary,
                            trackColor = cs.background,
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = cs.primary,
                            trackColor = cs.background,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UnsupportedTitleCard(
    report: UnsupportedReportInput,
    onRequestSupport: () -> Unit,
    onCopyReport: () -> Unit,
    onShareLogs: () -> Unit,
    onCopyAiFixPrompt: () -> Unit = {},
) {
    val errAccent = shellKitErrorAccent()
    val errSurface = shellKitErrorSurface()
    val onErrSurface = shellKitOnErrorSurface()
    val allowed = SupportReporter.canRequestSupport(report)

    Surface(
        color = errSurface,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.2.dp, errAccent.copy(alpha = 0.75f)),
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = errAccent,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Not Supported Yet",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = onErrSurface,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = report.reason,
                style = MaterialTheme.typography.bodySmall,
                color = onErrSurface.copy(alpha = 0.9f),
            )
            Spacer(Modifier.height(14.dp))
            Button(
                onClick = onRequestSupport,
                enabled = allowed,
                modifier = Modifier.fillMaxWidth().height(44.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = errAccent,
                    contentColor = Color.White,
                ),
                shape = RoundedCornerShape(10.dp),
            ) {
                Icon(Icons.Rounded.BugReport, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Request Support", fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onShareLogs,
                    modifier = Modifier.weight(1f).height(44.dp),
                    border = BorderStroke(1.dp, errAccent.copy(alpha = 0.7f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = onErrSurface),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Share Log", fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = onCopyReport,
                    enabled = allowed,
                    modifier = Modifier.weight(1f).height(44.dp),
                    border = BorderStroke(1.dp, errAccent.copy(alpha = 0.7f)),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = onErrSurface),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Copy Log", fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}
