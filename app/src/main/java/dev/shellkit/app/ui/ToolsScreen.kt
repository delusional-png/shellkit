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
import androidx.compose.material.icons.rounded.Analytics
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.shellkit.app.data.PeanutsPrChecklist
import dev.shellkit.app.data.PlaytestLogSummary
import dev.shellkit.app.data.PrewarmKeysInfo
import dev.shellkit.app.data.ProfileInspectReport
import dev.shellkit.app.data.SupportReporter
import dev.shellkit.app.data.UpstreamSearchResult
import dev.shellkit.app.ui.theme.shellKitSuccessColor

@Composable
fun ToolsScreen(
    upstreamQuery: String,
    upstreamSearching: Boolean,
    upstreamResult: UpstreamSearchResult?,
    onUpstreamQueryChange: (String) -> Unit,
    onSearchUpstream: (Boolean) -> Unit,
    onLoadUpstreamProfile: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    playtestLogSummary: PlaytestLogSummary?,
    onPickPlaytestLog: () -> Unit,
    onCopyPrSummary: (String) -> Unit,
    prewarmKeysInfo: PrewarmKeysInfo?,
    onPickPrewarmKeys: () -> Unit,
    onShareZippedKeys: () -> Unit,
    profileInspectReport: ProfileInspectReport?,
    onPickProfileZip: () -> Unit,
    onOpenGameIssueReport: () -> Unit,
    onShareDebugLogs: () -> Unit,
    onCopyAiFixPrompt: () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val okColor = shellKitSuccessColor()
    val checklistState = remember { mutableStateMapOf<Int, Boolean>() }
    var showChecklist by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Upstream Game & PR Search
        item {
            ToolCard(
                icon = Icons.Rounded.Search,
                title = "Upstream Profile & PR Search",
                subtitle = "Search igawa6/peanuts-native (dev) to check if a game already has a profile or open PR, or load its existing game.tsv to update it.",
            ) {
                OutlinedTextField(
                    value = upstreamQuery,
                    onValueChange = onUpstreamQueryChange,
                    label = { Text("Game name or Title ID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { onSearchUpstream(false) },
                        enabled = !upstreamSearching,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = cs.primary,
                            contentColor = cs.onPrimary,
                        ),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        if (upstreamSearching) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = cs.onPrimary,
                            )
                        } else {
                            Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text("Search", fontWeight = FontWeight.SemiBold)
                        }
                    }
                    OutlinedButton(
                        onClick = { onSearchUpstream(true) },
                        enabled = !upstreamSearching,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text("Unreleased List")
                    }
                }

                upstreamResult?.let { res ->
                    Spacer(Modifier.height(10.dp))
                    if (!res.error.isNullOrBlank()) {
                        Text(
                            text = res.error,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.error,
                        )
                    } else {
                        if (res.games.isEmpty() && res.prs.isEmpty()) {
                            Text(
                                text = "No matching profiles or open PRs found on igawa6/peanuts-native.",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        res.games.take(8).forEach { match ->
                            Surface(
                                color = cs.surface,
                                shape = RoundedCornerShape(10.dp),
                                border = BorderStroke(1.dp, cs.outlineVariant),
                                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = match.label,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${match.titleId} | ${if (match.released) "Released" else "Unreleased (dev)"}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = if (match.released) cs.onSurfaceVariant else okColor,
                                        )
                                    }
                                    Spacer(Modifier.width(6.dp))
                                    OutlinedButton(
                                        onClick = { onLoadUpstreamProfile(match.titleId) },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        shape = RoundedCornerShape(8.dp),
                                    ) {
                                        Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Update", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                        if (res.prs.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "Open Upstream PRs",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.primary,
                            )
                            res.prs.take(5).forEach { pr ->
                                OutlinedButton(
                                    onClick = { onOpenUrl(pr.url) },
                                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                    shape = RoundedCornerShape(8.dp),
                                ) {
                                    Icon(Icons.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "#${pr.number} ${pr.title}",
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Playtest Log Analyzer & PR Summary
        item {
            ToolCard(
                icon = Icons.Rounded.Analytics,
                title = "Playtest Log Analyzer & PR Summary",
                subtitle = "Analyze a Peanuts Native .log file for FPS, peak RAM, audio underruns, memory leaks, or crashes, and generate PR Markdown.",
            ) {
                Button(
                    onClick = onPickPlaytestLog,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = cs.primary,
                        contentColor = cs.onPrimary,
                    ),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Rounded.Analytics, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Pick Playtest .log File", fontWeight = FontWeight.SemiBold)
                }

                playtestLogSummary?.let { log ->
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        color = cs.surface,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(
                            1.dp,
                            if (log.isHealthy) okColor.copy(alpha = 0.65f) else cs.error.copy(alpha = 0.65f),
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "${log.fileName} (${log.verdict})",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = if (log.isHealthy) okColor else cs.error,
                            )
                            Text(
                                text = "Driver: ${log.driver} | ~${log.minutes} min (${log.frames} frames)",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                text = "FPS: ${log.medianFps} median (${log.minFps}-${log.maxFps}) | Slowest: ${log.slowestMs} ms",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                text = "Peak RAM: ${log.peakMib} MiB (${log.peakGib} GiB) | Dropped: ${log.droppedText} | Saves: ${log.saveCommits}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            if (log.leakDetected) {
                                Text(
                                    text = "CPU Map Leak detected: ${log.leakRange}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.error,
                                )
                            }
                            if (log.crashInfo.isNotEmpty()) {
                                Text(
                                    text = "Crash: ${log.crashInfo}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.error,
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Button(
                                onClick = { onCopyPrSummary(log.prMarkdown) },
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = cs.primary,
                                    contentColor = cs.onPrimary,
                                ),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Copy PR Summary Markdown", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }

        // 3. Prewarm .keys Inspector & Zipper
        item {
            ToolCard(
                icon = Icons.Rounded.Key,
                title = "Prewarm .keys Inspector & Zipper",
                subtitle = "Validate vk_pipelines.keys (NXVKPW2 header + key count) and zip it for GitHub PR attachment.",
            ) {
                Button(
                    onClick = onPickPrewarmKeys,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = cs.primary,
                        contentColor = cs.onPrimary,
                    ),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Rounded.FolderZip, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Inspect & Zip .keys File", fontWeight = FontWeight.SemiBold)
                }

                prewarmKeysInfo?.let { k ->
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        color = cs.surface,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, if (k.valid) okColor.copy(alpha = 0.6f) else cs.error.copy(alpha = 0.6f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = if (k.valid) "${k.fileName}: Valid NXVKPW2 (${k.keyCount} keys)" else "${k.fileName}: Invalid .keys header (${k.magic})",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = if (k.valid) okColor else cs.error,
                            )
                            if (k.valid && k.zippedFile != null) {
                                Spacer(Modifier.height(6.dp))
                                OutlinedButton(
                                    onClick = onShareZippedKeys,
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Share ${k.zippedFile.name}")
                                }
                            }
                        }
                    }
                }
            }
        }

        // 4. Profile Inspector
        item {
            ToolCard(
                icon = Icons.Rounded.VerifiedUser,
                title = "Profile Inspector (.zip)",
                subtitle = "Verify any extracted dm/games/<TID> profile zip: shader count, pairs, compute facts, shader_files.tsv, and game.tsv.",
            ) {
                Button(
                    onClick = onPickProfileZip,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = cs.primary,
                        contentColor = cs.onPrimary,
                    ),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Rounded.VerifiedUser, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Inspect Profile .zip", fontWeight = FontWeight.SemiBold)
                }

                profileInspectReport?.let { rep ->
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        color = cs.surface,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, if (rep.valid) okColor.copy(alpha = 0.6f) else cs.error.copy(alpha = 0.6f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "${rep.gameName} (${rep.titleId})",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = if (rep.valid) okColor else cs.error,
                            )
                            Text(text = rep.summary, style = MaterialTheme.typography.bodySmall)
                            if (rep.gameTsvPreview.isNotBlank()) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = rep.gameTsvPreview,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 5. PR Submission Checklist
        item {
            ToolCard(
                icon = Icons.Rounded.Checklist,
                title = "Peanuts Native PR Checklist",
                subtitle = "Quick pre-submission checks for igawa6/peanuts-native dev-branch PRs.",
            ) {
                OutlinedButton(
                    onClick = { showChecklist = !showChecklist },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (showChecklist) "Hide Checklist" else "Show PR Checklist (${PeanutsPrChecklist.items.size} items)")
                }
                if (showChecklist) {
                    Spacer(Modifier.height(8.dp))
                    PeanutsPrChecklist.items.forEachIndexed { idx, label ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                        ) {
                            Checkbox(
                                checked = checklistState[idx] == true,
                                onCheckedChange = { checklistState[idx] = it },
                            )
                            Text(
                                text = label,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurface,
                            )
                        }
                    }
                }
            }
        }

        // 6. Report Unsupported Game / Request Fix
        item {
            ToolCard(
                icon = Icons.Rounded.BugReport,
                title = "Report Unsupported Format or Bug",
                subtitle = SupportReporter.gameIssueGuideText(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = onOpenGameIssueReport,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = cs.primary,
                            contentColor = cs.onPrimary,
                        ),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Rounded.BugReport, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Report Issue", fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedButton(
                        onClick = onShareDebugLogs,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Share Logs")
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = onCopyAiFixPrompt,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Rounded.AutoFixHigh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Copy AI Fix Prompt (Make Fix .zip)")
                }
            }
        }
    }
}

@Composable
private fun ToolCard(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    content: @Composable () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Surface(
        color = cs.surfaceVariant,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, cs.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, contentDescription = null, tint = cs.primary, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}
