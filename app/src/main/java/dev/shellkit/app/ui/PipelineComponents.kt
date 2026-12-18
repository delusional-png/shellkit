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
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.ReportProblem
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.shellkit.app.data.PipelineRunState
import dev.shellkit.app.data.PipelineStepState
import dev.shellkit.app.data.StepStatus
import dev.shellkit.app.data.SupportReporter
import dev.shellkit.app.data.UnsupportedReportInput
import dev.shellkit.app.ui.theme.ShellKitColors

@Composable
fun AnimatedPipelineDeck(
    state: PipelineRunState,
    onOpenLogs: () -> Unit,
    onRequestSupport: (UnsupportedReportInput) -> Unit,
    onCopyReport: (UnsupportedReportInput) -> Unit,
    onShareCompletedPnk: (String) -> Unit = {},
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
                    onOpenLogs = onOpenLogs,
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
                    onOpenLogs = onOpenLogs,
                )
            }
        }
    }
}

@Composable
private fun CompletedKitCard(
    fileName: String,
    onShare: () -> Unit,
    onOpenLogs: () -> Unit,
) {
    Surface(
        color = Color(0xFF10281E),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, ShellKitColors.Success.copy(alpha = 0.65f)),
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Inventory2,
                    contentDescription = null,
                    tint = ShellKitColors.Success,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Verified .pnk Kit Ready",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = ShellKitColors.TextPrimary,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = fileName,
                style = MaterialTheme.typography.bodySmall,
                color = ShellKitColors.TextSecondary,
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onShare,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ShellKitColors.Success,
                        contentColor = Color(0xFF04140B),
                    ),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Open / Share .pnk", fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(onClick = onOpenLogs, shape = RoundedCornerShape(10.dp)) {
                    Text("View Logs")
                }
            }
        }
    }
}

@Composable
private fun StepDepthCard(stepNumber: Int, step: PipelineStepState) {
    val isActive = step.status == StepStatus.RUNNING
    val isPending = step.status == StepStatus.PENDING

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
        StepStatus.RUNNING -> ShellKitColors.Accent
        StepStatus.COMPLETED -> ShellKitColors.Success.copy(alpha = 0.45f)
        StepStatus.UNSUPPORTED -> ShellKitColors.Warning.copy(alpha = 0.7f)
        StepStatus.FAILED -> ShellKitColors.Error.copy(alpha = 0.7f)
        StepStatus.PENDING -> ShellKitColors.Border
    }
    val containerColor = when (step.status) {
        StepStatus.RUNNING -> ShellKitColors.SurfaceElevated
        else -> ShellKitColors.Surface
    }
    val statusIcon = when (step.status) {
        StepStatus.COMPLETED -> Icons.Rounded.CheckCircle
        StepStatus.RUNNING -> Icons.Rounded.Sync
        StepStatus.UNSUPPORTED -> Icons.Rounded.ReportProblem
        StepStatus.FAILED -> Icons.Rounded.ErrorOutline
        StepStatus.PENDING -> Icons.Rounded.RadioButtonUnchecked
    }
    val iconTint = when (step.status) {
        StepStatus.COMPLETED -> ShellKitColors.Success
        StepStatus.RUNNING -> ShellKitColors.Accent
        StepStatus.UNSUPPORTED -> ShellKitColors.Warning
        StepStatus.FAILED -> ShellKitColors.Error
        StepStatus.PENDING -> ShellKitColors.TextSecondary
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .scale(scale)
            .alpha(alpha),
        elevation = CardDefaults.cardElevation(defaultElevation = elevation),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(if (isActive) 1.5.dp else 1.dp, borderColor),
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
                        color = ShellKitColors.TextPrimary,
                    )
                    if (isActive || step.status == StepStatus.FAILED || step.status == StepStatus.UNSUPPORTED) {
                        Text(
                            text = step.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = ShellKitColors.TextSecondary,
                        )
                    }
                }
                step.durationMs?.let { ms ->
                    Text(
                        text = String.format("%.1fs", ms / 1000.0),
                        style = MaterialTheme.typography.labelSmall,
                        color = ShellKitColors.TextSecondary,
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
                            color = ShellKitColors.Accent,
                            trackColor = ShellKitColors.Background,
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = ShellKitColors.Accent,
                            trackColor = ShellKitColors.Background,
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
    onOpenLogs: () -> Unit,
) {
    val allowed = SupportReporter.canRequestSupport(report)
    Surface(
        color = Color(0xFF261D12),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, ShellKitColors.Warning.copy(alpha = 0.65f)),
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.ReportProblem,
                    contentDescription = null,
                    tint = ShellKitColors.Warning,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Not Supported Yet",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = ShellKitColors.TextPrimary,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = report.reason,
                style = MaterialTheme.typography.bodySmall,
                color = ShellKitColors.TextSecondary,
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onRequestSupport,
                    enabled = allowed,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ShellKitColors.Warning,
                        contentColor = Color(0xFF140D04),
                    ),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Rounded.BugReport, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Request Support for This Title", fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(onClick = onCopyReport, enabled = allowed, shape = RoundedCornerShape(10.dp)) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Copy")
                }
                OutlinedButton(onClick = onOpenLogs, shape = RoundedCornerShape(10.dp)) {
                    Text("Logs")
                }
            }
        }
    }
}
