package dev.shellkit.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.shellkit.app.data.GameProfileRecipe
import dev.shellkit.app.data.KeyVaultStatus
import dev.shellkit.app.data.ToolPackInfo
import dev.shellkit.app.data.ToolPackManager
import dev.shellkit.app.data.formatBytes
import dev.shellkit.app.engine.PnkInspectionReport
import dev.shellkit.app.ui.theme.shellKitErrorAccent
import dev.shellkit.app.ui.theme.shellKitSuccessColor

@Composable
fun ToolsScreen(
    keyStatus: KeyVaultStatus,
    packs: List<ToolPackInfo>,
    recipes: List<GameProfileRecipe>,
    extractorStatus: String,
    unoodleStatus: String,
    isUpdatingExtractor: Boolean,
    onPickKeys: () -> Unit,
    onImportToolPack: () -> Unit,
    onImportRecipe: () -> Unit,
    onUpdateExtractorFromGithub: (String, String) -> Unit,
    onTogglePack: (String, Boolean) -> Unit,
    onDeletePack: (String) -> Unit,
    onDeleteRecipe: (String) -> Unit,
    onResetToBuiltIn: () -> Unit,
    pnkInspection: PnkInspectionReport?,
    onInspectPnk: () -> Unit,
    onDismissPnkInspection: () -> Unit,
    onReportGameIssue: () -> Unit = {},
    onCopyIssueTemplate: () -> Unit = {},
    onReplayTour: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val successColor = shellKitSuccessColor()
    var showUpdateDialog by remember { mutableStateOf(false) }
    var repoInput by remember { mutableStateOf(ToolPackManager.DEFAULT_UPSTREAM_REPO) }
    var branchInput by remember { mutableStateOf(ToolPackManager.DEFAULT_UPSTREAM_BRANCH) }

    if (showUpdateDialog) {
        AlertDialog(
            onDismissRequest = { if (!isUpdatingExtractor) showUpdateDialog = false },
            title = { Text("Update Shader Extractor", fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Downloads the latest Peanuts Native shader_split and archive readers directly from GitHub so future games work without rebuilding ShellKit.",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = {
                                repoInput = "davdxpx/peanuts-native"
                                branchInput = "core-v2"
                            },
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Text("davdxpx core-v2")
                        }
                        FilledTonalButton(
                            onClick = {
                                repoInput = "igawa6/peanuts-native"
                                branchInput = "dev"
                            },
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Text("igawa6 dev")
                        }
                    }
                    OutlinedTextField(
                        value = repoInput,
                        onValueChange = { repoInput = it },
                        label = { Text("GitHub Repository (owner/repo)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = branchInput,
                        onValueChange = { branchInput = it },
                        label = { Text("Branch") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showUpdateDialog = false
                        onUpdateExtractorFromGithub(repoInput, branchInput)
                    },
                    enabled = repoInput.isNotBlank() && !isUpdatingExtractor,
                ) {
                    Text("Download & Enable")
                }
            },
            dismissButton = {
                TextButton(onClick = { showUpdateDialog = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    pnkInspection?.let { rep ->
        val errAccent = shellKitErrorAccent()
        AlertDialog(
            onDismissRequest = onDismissPnkInspection,
            title = { Text("Kit Inspector: ${rep.fileName}", fontWeight = FontWeight.SemiBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = rep.summary,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = if (rep.fastOozSplitReady) successColor else errAccent,
                    )
                    Text("Game: ${rep.gameName}", style = MaterialTheme.typography.bodySmall, color = cs.onSurface)
                    Text("Title ID: ${rep.titleId}  |  Version: ${rep.gameVersion}", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    Text("Engine: ${rep.engineFamily}  |  Files: ${rep.entryCount}", style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant)
                    Text("Shaders indexed: ${rep.shaderRowCount}", style = MaterialTheme.typography.bodySmall, color = cs.onSurface)
                    Text(
                        text = "Modules: ${if (rep.exefsModules.isEmpty()) "None" else rep.exefsModules.joinToString(", ")}",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                    Text(
                        text = "Tables: shader_map=${if (rep.hasProfileShaderMap) "Yes" else "No"}, facts=${if (rep.hasShaderFacts) "Yes" else "No"}, pairs=${if (rep.hasShaderPairs) "Yes" else "No"}, pso=${if (rep.hasPsoPairs) "Yes" else "No"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                Button(onClick = onDismissPnkInspection) {
                    Text("Close")
                }
            },
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = cs.surface),
                border = BorderStroke(1.dp, cs.outline.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (keyStatus.isReady) Icons.Rounded.Key else Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = if (keyStatus.isReady) successColor else cs.error,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (keyStatus.isReady) "Switch Keys Installed (${keyStatus.validKeyCount})" else "Switch Keys Missing",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                        )
                        Text(
                            text = "Stored privately on device for reading .nsp and .xci dumps. Never included in .pnk kits.",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Button(
                        onClick = onPickKeys,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = cs.primary,
                            contentColor = cs.onPrimary,
                        ),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text(if (keyStatus.isReady) "Replace" else "Import", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = cs.surface),
                border = BorderStroke(1.dp, cs.outline.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(16.dp),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = successColor,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Shader Extractor & Oodle Engine",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSurface,
                            )
                            Text(
                                text = "$extractorStatus  |  Oodle: $unoodleStatus",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = { showUpdateDialog = true },
                            enabled = !isUpdatingExtractor,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = cs.primary,
                                contentColor = cs.onPrimary,
                            ),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            if (isUpdatingExtractor) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = cs.onPrimary,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("Updating...", fontWeight = FontWeight.SemiBold)
                            } else {
                                Icon(Icons.Rounded.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Update from GitHub", fontWeight = FontWeight.SemiBold)
                            }
                        }
                        Button(
                            onClick = onImportToolPack,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = cs.primary,
                                contentColor = cs.onPrimary,
                            ),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Icon(Icons.Rounded.AddCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Add Shader Support", fontWeight = FontWeight.SemiBold)
                        }
                        Button(
                            onClick = onImportRecipe,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = cs.primary,
                                contentColor = cs.onPrimary,
                            ),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Add Game Profile", fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(
                            onClick = onResetToBuiltIn,
                            enabled = packs.isNotEmpty() && !isUpdatingExtractor,
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Reset")
                        }
                    }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = cs.surface),
                border = BorderStroke(1.dp, cs.outline.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = ".pnk File Inspector",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                        )
                        Text(
                            text = "Open any .pnk file to verify shader count, modules, and Peanuts Native fast-split readiness.",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Button(
                        onClick = onInspectPnk,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = cs.primary,
                            contentColor = cs.onPrimary,
                        ),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text("Inspect", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }


        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = cs.surface),
                border = BorderStroke(1.dp, cs.outline.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(16.dp),
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.BugReport,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = "Report Game Bugs & Request Fixes",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "How to report a failed .pnk build or a game that crashes, glitches, or runs slowly in Peanuts Native:",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "1. If .pnk build failed: tap Copy Log on the Build screen first.\n" +
                            "2. If the game crashes, glitches, or has low FPS in Peanuts Native: note the Game Name, Title ID, and your device.\n" +
                            "3. Open a GitHub issue below and paste your details (never upload ROM files or prod.keys).",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurface,
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = onReportGameIssue,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = cs.primary,
                                contentColor = cs.onPrimary,
                            ),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Icon(Icons.Rounded.BugReport, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Report on GitHub", fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(
                            onClick = onCopyIssueTemplate,
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Copy Template")
                        }
                    }
                }
            }
        }

        item {
            Text(
                text = "Game Profile Recipes (${recipes.size})",
                style = MaterialTheme.typography.titleSmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        items(recipes, key = { it.id }) { recipe ->
            Card(
                colors = CardDefaults.cardColors(containerColor = cs.surface),
                border = BorderStroke(
                    1.dp,
                    if (!recipe.isBuiltIn) cs.primary.copy(alpha = 0.55f) else cs.outline.copy(alpha = 0.45f)
                ),
                shape = RoundedCornerShape(14.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = if (!recipe.isBuiltIn) cs.primary else cs.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = recipe.name,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                        )
                        val desc = buildString {
                            append("Engine: ${recipe.engineFamily}")
                            if (recipe.titleId.isNotBlank()) append("  |  ${recipe.titleId}")
                            if (recipe.matchMarkers.isNotEmpty()) append("  |  ${recipe.matchMarkers.joinToString(", ")}")
                        }
                        Text(
                            text = desc,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    if (recipe.isBuiltIn) {
                        Surface(
                            color = cs.secondaryContainer,
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Text(
                                text = "Built-in",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    } else {
                        IconButton(onClick = { onDeleteRecipe(recipe.id) }) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "Remove ${recipe.name}",
                                tint = cs.error,
                            )
                        }
                    }
                }
            }
        }

        item {
            Text(
                text = "Custom Tool Packs & Readers (${packs.size})",
                style = MaterialTheme.typography.titleSmall,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        if (packs.isEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = cs.surface),
                    border = BorderStroke(1.dp, cs.outline.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Extension,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(24.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "Update directly from GitHub or drop in a .py archive reader or .sktool.zip bundle anytime to add support for new games without rebuilding the APK. Active packs load ahead of built-in scripts.",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            items(packs, key = { it.id }) { pack ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = cs.surface),
                    border = BorderStroke(
                        1.dp,
                        if (pack.enabled) cs.primary.copy(alpha = 0.6f) else cs.outline.copy(alpha = 0.5f)
                    ),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Extension,
                            contentDescription = null,
                            tint = if (pack.enabled) cs.primary else cs.onSurfaceVariant,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = pack.name,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                                color = cs.onSurface,
                            )
                            Text(
                                text = "${pack.kind.label}  |  ${formatBytes(pack.sizeBytes)}  |  ${pack.entryCount} file(s)",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = pack.enabled,
                            onCheckedChange = { onTogglePack(pack.id, it) },
                        )
                        IconButton(onClick = { onDeletePack(pack.id) }) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "Remove ${pack.name}",
                                tint = cs.error,
                            )
                        }
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(6.dp))
            OutlinedButton(
                onClick = onReplayTour,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.HelpOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Replay First-Time Feature Tour")
            }
        }
    }
}
