package dev.shellkit.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.shellkit.app.data.KeyVaultStatus
import dev.shellkit.app.data.formatBytes
import dev.shellkit.app.engine.nsz.NszCompressionMode
import dev.shellkit.app.engine.nsz.NszContainerType
import dev.shellkit.app.engine.nsz.NszOperation
import dev.shellkit.app.engine.nsz.NszOptions
import dev.shellkit.app.engine.nsz.NszProgress
import dev.shellkit.app.engine.nsz.NszResult
import dev.shellkit.app.ui.theme.shellKitSuccessColor
import kotlin.math.abs
import kotlin.math.roundToInt

data class CompressUiState(
    val selectedFile: SelectedDump? = null,
    val detectedFormat: NszContainerType = NszContainerType.UNKNOWN,
    val suggestedOutputName: String = "",
    val options: NszOptions = NszOptions(),
    val isRunning: Boolean = false,
    val progress: NszProgress? = null,
    val lastResult: NszResult? = null,
)

@Composable
fun CompressScreen(
    state: CompressUiState,
    keyStatus: KeyVaultStatus,
    onPickKeys: () -> Unit,
    onPickFile: () -> Unit,
    onClearFile: () -> Unit,
    onSelectMode: (NszCompressionMode) -> Unit,
    onLevelChange: (Int) -> Unit,
    onToggleVerify: (Boolean) -> Unit,
    onStart: () -> Unit,
    onCancel: () -> Unit,
    onShareOutput: (String) -> Unit,
    onShareLog: () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val successColor = shellKitSuccessColor()
    val isCompressing = !state.detectedFormat.isCompressed
    val needsKeys = state.selectedFile != null && isCompressing && !keyStatus.isReady

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "Switch Game Compressor",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onBackground,
                )
                Text(
                    text = "Compress .nsp/.xci to .nsz/.xcz or decompress back. Original files are never modified.",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
        }

        // File Picker Card
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = cs.surface,
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.5f)),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "1. Pick Game File",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (state.selectedFile != null && !state.isRunning) {
                            OutlinedButton(
                                onClick = onClearFile,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Clear", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }

                    if (state.selectedFile == null) {
                        Button(
                            onClick = onPickFile,
                            enabled = !state.isRunning,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Select .nsp, .xci, .nsz, or .xcz")
                        }
                        Text(
                            text = "Auto-detects whether to compress or decompress. Decompressing .nsz/.xcz works even without prod.keys.",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    } else {
                        val fmt = state.detectedFormat
                        val targetFmt = fmt.targetFormat
                        val badgeText = if (fmt != NszContainerType.UNKNOWN) {
                            "${if (fmt.isCompressed) "Decompress" else "Compress"} · ${fmt.label} → ${targetFmt.label}"
                        } else {
                            "Unsupported file format"
                        }

                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = cs.surfaceVariant.copy(alpha = 0.45f),
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = state.selectedFile.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${formatBytes(state.selectedFile.sizeBytes)} · $badgeText",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (fmt == NszContainerType.UNKNOWN) cs.error else cs.primary,
                                )
                                if (state.suggestedOutputName.isNotBlank()) {
                                    Text(
                                        text = "Saves to: Downloads/ShellKit_Compressed/${state.suggestedOutputName}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }

                        OutlinedButton(
                            onClick = onPickFile,
                            enabled = !state.isRunning,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Choose Different File")
                        }
                    }
                }
            }
        }

        // Missing prod.keys warning (only needed for compressing NSP/XCI)
        if (needsKeys) {
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = cs.errorContainer.copy(alpha = 0.55f),
                    border = BorderStroke(1.dp, cs.error.copy(alpha = 0.45f)),
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(Icons.Rounded.Key, contentDescription = null, tint = cs.error)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "prod.keys required to compress",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onErrorContainer,
                            )
                            Text(
                                text = "Switch games are encrypted; prod.keys is needed to decrypt sections before zstd compression.",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onErrorContainer.copy(alpha = 0.85f),
                            )
                        }
                        Button(onClick = onPickKeys) {
                            Text("Import")
                        }
                    }
                }
            }
        }

        // Options Card
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = cs.surface,
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.5f)),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "2. Settings",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )

                    if (state.selectedFile == null || isCompressing) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "Compression Format",
                                style = MaterialTheme.typography.labelLarge,
                                color = cs.onSurface,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                NszCompressionMode.entries.forEach { mode ->
                                    FilterChip(
                                        selected = state.options.mode == mode,
                                        onClick = { onSelectMode(mode) },
                                        enabled = !state.isRunning,
                                        label = {
                                            Text(
                                                text = if (mode == NszCompressionMode.SOLID) "Solid" else "Block",
                                                maxLines = 1,
                                            )
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                            Text(
                                text = state.options.mode.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            val lvl = state.options.clampedLevel
                            val tier = when {
                                lvl <= 2 -> "Fastest"
                                lvl <= 5 -> "Fast & Balanced"
                                lvl <= 12 -> "Smaller (Slower)"
                                else -> "Ultra (Very Slow)"
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "Zstd Level",
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(
                                    text = "Level $lvl · $tier",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.primary,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Slider(
                                value = lvl.toFloat(),
                                onValueChange = { onLevelChange(it.roundToInt()) },
                                valueRange = 1f..18f,
                                steps = 16,
                                enabled = !state.isRunning,
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(
                                text = "Verify output integrity (SHA-256)",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "Checks every NCA hash so the output is guaranteed 100% lossless.",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = state.options.verifyOutput,
                            onCheckedChange = onToggleVerify,
                            enabled = !state.isRunning,
                        )
                    }
                }
            }
        }

        // Start / Cancel Action Button
        item {
            val canStart = state.selectedFile != null &&
                state.detectedFormat != NszContainerType.UNKNOWN &&
                !needsKeys &&
                !state.isRunning

            if (state.isRunning) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.error),
                    border = BorderStroke(1.dp, cs.error.copy(alpha = 0.6f)),
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Cancel Operation", fontWeight = FontWeight.SemiBold)
                }
            } else {
                val actionLabel = when (state.detectedFormat) {
                    NszContainerType.NSP -> "Compress NSP → NSZ"
                    NszContainerType.NSZ -> "Decompress NSZ → NSP"
                    NszContainerType.XCI -> "Compress XCI → XCZ"
                    NszContainerType.XCZ -> "Decompress XCZ → XCI"
                    NszContainerType.UNKNOWN -> "Pick a Switch Game to Start"
                }
                Button(
                    onClick = onStart,
                    enabled = canStart,
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                ) {
                    Icon(Icons.Rounded.Compress, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(actionLabel, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // Live Progress Card
        if (state.isRunning && state.progress != null) {
            item {
                val p = state.progress
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = cs.primaryContainer.copy(alpha = 0.35f),
                    border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.4f)),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "${p.phase} (${(p.fraction * 100f).roundToInt()}%)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.primary,
                            )
                            if (p.speedBytesPerSec > 0L) {
                                Text(
                                    text = "${formatBytes(p.speedBytesPerSec)}/s",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = FontFamily.Monospace,
                                    color = cs.onSurface,
                                )
                            }
                        }

                        LinearProgressIndicator(
                            progress = { p.fraction },
                            modifier = Modifier.fillMaxWidth(),
                        )

                        if (p.currentEntry.isNotBlank()) {
                            Text(
                                text = if (p.entryCount > 0) "${p.entryIndex}/${p.entryCount} · ${p.currentEntry}" else p.currentEntry,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        Text(
                            text = "Read ${formatBytes(p.bytesProcessed)} / ${formatBytes(p.totalBytes)} · Written ${formatBytes(p.outputBytesWritten)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // Result Card
        val res = state.lastResult
        if (!state.isRunning && res != null) {
            item {
                val accent = if (res.success) successColor else cs.error
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = cs.surface,
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.5f)),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = if (res.success) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = accent,
                            )
                            Text(
                                text = if (res.success) "${res.operation.label} Complete" else "${res.operation.label} Failed",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = accent,
                            )
                        }

                        if (res.success) {
                            val elapsedMs = res.elapsedMs.coerceAtLeast(0L)
                            val totalTenths = (elapsedMs + 50L) / 100L
                            val mins = totalTenths / 600L
                            val remSec = (totalTenths % 600L) / 10.0
                            val secStr = if (mins > 0L) {
                                String.format(java.util.Locale.US, "%dm %.1fs", mins, remSec)
                            } else {
                                String.format(java.util.Locale.US, "%.1fs", remSec)
                            }
                            val deltaStr = if (res.operation == NszOperation.COMPRESS && res.savedBytes > 0L) {
                                "Saved ${formatBytes(res.savedBytes)} (${String.format(java.util.Locale.US, "%.1f%%", abs(res.savedPercent))} smaller)"
                            } else {
                                "Output size: ${formatBytes(res.outputBytes)}"
                            }
                            Text(
                                text = "${formatBytes(res.inputBytes)} → ${formatBytes(res.outputBytes)} · $deltaStr",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "${res.message} Finished in $secStr.",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                            if (res.verifiedNcaCount > 0) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.VerifiedUser,
                                        contentDescription = null,
                                        tint = successColor,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Text(
                                        text = "Verified ${res.verifiedNcaCount} NCA(s) with SHA-256 — 100% lossless",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = successColor,
                                    )
                                }
                            }
                            res.outputPath?.let { path ->
                                Text(
                                    text = path,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Button(
                                        onClick = { onShareOutput(path) },
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("Share Output")
                                    }
                                    OutlinedButton(
                                        onClick = onShareLog,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Text("Share Log")
                                    }
                                }
                            }
                        } else {
                            Text(
                                text = res.error ?: "Unknown error",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.error,
                            )
                            Text(
                                text = "Your original game file was not modified.",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                            OutlinedButton(
                                onClick = onShareLog,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Share Compression Log")
                            }
                        }
                    }
                }
            }
        }
    }
}
