package dev.shellkit.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Share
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.shellkit.app.data.PipelineRunState
import dev.shellkit.app.data.PipelineStepState
import dev.shellkit.app.data.StepStatus
import dev.shellkit.app.data.SupportReporter
import dev.shellkit.app.data.UnsupportedReportInput
import dev.shellkit.app.ui.theme.shellKitSuccessColor

@Composable
fun AnimatedPipelineDeck(
    state: PipelineRunState,
    onShareLogs: () -> Unit,
    onCopyLogs: () -> Unit,
    onRequestSupport: (UnsupportedReportInput) -> Unit,
    onCopyReport: (UnsupportedReportInput) -> Unit,
    onShareCompletedPnk: (String) -> Unit,
    onOpenHistory: () -> Unit,
    onPickNextGame: () -> Unit,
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
            state.completedPnkName?.let { pnkName ->
                CompletedKitCard(
                    fileName = pnkName,
                    onShare = { onShareCompletedPnk(pnkName) },
                    onOpenHistory = onOpenHistory,
                    onPickNextGame = onPickNextGame,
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
                )
            }
        }
    }
}

@Composable
private fun CompletedKitCard(
    fileName: String,
    onShare: () -> Unit,
    onOpenHistory: () -> Unit,
    onPickNextGame: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val successColor = shellKitSuccessColor()

    Surface(
        color = cs.surfaceVariant,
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
                    text = "Verified .pnk Kit Ready",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = "$fileName saved to History. Workspace cleared and ready for another game.",
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onShare,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = cs.primary,
                        contentColor = cs.onPrimary,
                    ),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Open / Share", fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(onClick = onOpenHistory, shape = RoundedCornerShape(10.dp)) {
                    Icon(Icons.Rounded.History, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("History")
                }
                OutlinedButton(onClick = onPickNextGame, shape = RoundedCornerShape(10.dp)) {
                    Icon(Icons.Rounded.AddCircleOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Next Game")
                }
            }
        }
    }
}

@Composable
private fun FailureLogPromptCard(
    errorMessage: String,
    onShareLogs: () -> Unit,
    onCopyLogs: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        color = cs.errorContainer,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, cs.error.copy(alpha = 0.75f)),
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = cs.error,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Step Failed",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onErrorContainer,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = cs.onErrorContainer.copy(alpha = 0.9f),
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onShareLogs,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = cs.error,
                        contentColor = cs.onError,
                    ),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Share Error Log", fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(onClick = onCopyLogs, shape = RoundedCornerShape(10.dp)) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Copy Log")
                }
            }
        }
    }
}

@Composable
private fun StepDepthCard(stepNumber: Int, step: PipelineStepState) {
    val cs = MaterialTheme.colorScheme
    val successColor = shellKitSuccessColor()
    val isActive = step.status == StepStatus.RUNNING
    val isPending = step.status == StepStatus.PENDING
    val isErrorState = step.status == StepStatus.FAILED || step.status == StepStatus.UNSUPPORTED

    val elevation by animateDpAsState(
        targetValue = when (step.status) {
            StepStatus.RUNNING -> 12.dp
            StepStatus.FAILED, StepStatus.UNSUPPORTED -> 8.dp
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
            StepStatus.FAILED, StepStatus.UNSUPPORTED -> 1.01f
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
        StepStatus.UNSUPPORTED, StepStatus.FAILED -> cs.error.copy(alpha = 0.8f)
        StepStatus.PENDING -> cs.outline.copy(alpha = 0.5f)
    }
    val containerColor = when (step.status) {
        StepStatus.RUNNING -> cs.surfaceVariant
        StepStatus.UNSUPPORTED, StepStatus.FAILED -> cs.errorContainer.copy(alpha = 0.45f)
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
        StepStatus.UNSUPPORTED, StepStatus.FAILED -> cs.error
        StepStatus.PENDING -> cs.onSurfaceVariant
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .scale(scale)
            .alpha(alpha),
        elevation = CardDefaults.cardElevation(defaultElevation = elevation),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(if (isActive || isErrorState) 1.5.dp else 1.dp, borderColor),
        shape = RoundedCornerShape(14.dp),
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
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "$stepNumber. ${step.id.title}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                        color = cs.onSurface,
                    )
                    if (isActive || isErrorState) {
                        Text(
                            text = step.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isErrorState) cs.onErrorContainer else cs.onSurfaceVariant,
                        )
                    }
                }
                step.durationMs?.let { ms ->
                    Text(
                        text = String.format("%.1fs", ms / 1000.0),
                        style = MaterialTheme.typography.labelSmall,
                        color = cs.onSurfaceVariant,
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
) {
    val cs = MaterialTheme.colorScheme
    val allowed = SupportReporter.canRequestSupport(report)

    Surface(
        color = cs.errorContainer,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.5.dp, cs.error.copy(alpha = 0.8f)),
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = cs.error,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Not Supported Yet",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onErrorContainer,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = report.reason,
                style = MaterialTheme.typography.bodySmall,
                color = cs.onErrorContainer.copy(alpha = 0.9f),
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onRequestSupport,
                    enabled = allowed,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = cs.error,
                        contentColor = cs.onError,
                    ),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Rounded.BugReport, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Request Support", fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(onClick = onShareLogs, shape = RoundedCornerShape(10.dp)) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Share Log")
                }
                OutlinedButton(onClick = onCopyReport, enabled = allowed, shape = RoundedCornerShape(10.dp)) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Copy")
                }
            }
        }
    }
}
