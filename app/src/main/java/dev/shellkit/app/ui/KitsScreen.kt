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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.shellkit.app.data.formatBytes
import dev.shellkit.app.engine.DiscoveredProfile
import dev.shellkit.app.engine.ExportedKitItem
import dev.shellkit.app.engine.KitExportOptions
import dev.shellkit.app.engine.KitFormat
import dev.shellkit.app.engine.KitVerifyReport
import dev.shellkit.app.ui.theme.shellKitErrorAccent
import dev.shellkit.app.ui.theme.shellKitSuccessColor

@Composable
fun KitsScreen(
    profiles: List<DiscoveredProfile>,
    exportedKits: List<ExportedKitItem>,
    isBusy: Boolean,
    lastResultMessage: String?,
    verifyReport: KitVerifyReport?,
    onRefresh: () -> Unit,
    onExportBuildKit: (DiscoveredProfile, KitExportOptions) -> Unit,
    onExportPnkKit: (DiscoveredProfile, KitExportOptions) -> Unit,
    onExportBoth: (DiscoveredProfile, KitExportOptions) -> Unit,
    onVerifyKit: (ExportedKitItem) -> Unit,
    onShareKit: (ExportedKitItem) -> Unit,
    onDeleteKit: (ExportedKitItem) -> Unit,
    onDismissVerifyReport: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val successColor = shellKitSuccessColor()
    val errorAccent = shellKitErrorAccent()

    var selectedTitleId by remember(profiles) {
        mutableStateOf(profiles.firstOrNull()?.titleId)
    }
    val selectedProfile = profiles.firstOrNull { it.titleId == selectedTitleId } ?: profiles.firstOrNull()

    var kitVersion by remember { mutableStateOf("1.0.0") }
    var sourceLabel by remember { mutableStateOf("ShellKit local unsigned kit") }
    var engineOverride by remember { mutableStateOf("auto") }
    var indexColumnCount by remember { mutableIntStateOf(57) }
    var showAdvanced by remember { mutableStateOf(false) }

    val options = KitExportOptions(
        kitVersion = kitVersion.trim().ifEmpty { "1.0.0" },
        sourceLabel = sourceLabel.trim().ifEmpty { "ShellKit local unsigned kit" },
        engineOverride = engineOverride,
        indexColumnCount = indexColumnCount,
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Build Kits & .pnk Kits",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "Package any extracted profile for Peanuts Native (Build Kit .zip) or Mistel / core-v2 (.pnk v1).",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onRefresh, enabled = !isBusy) {
                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh profiles & kits")
                }
            }
        }

        if (isBusy) {
            item {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }

        if (!lastResultMessage.isNullOrBlank()) {
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = cs.secondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = lastResultMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSecondaryContainer,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }

        if (verifyReport != null) {
            item {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (verifyReport.ok) cs.surfaceVariant else cs.errorContainer
                    ),
                    border = BorderStroke(1.dp, if (verifyReport.ok) successColor else errorAccent),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = if (verifyReport.ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = if (verifyReport.ok) successColor else errorAccent,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "${verifyReport.format.label} Verification",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            TextButton(onClick = onDismissVerifyReport) {
                                Text("Dismiss")
                            }
                        }
                        Text(
                            text = verifyReport.summary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        verifyReport.errors.forEach { err ->
                            Text(
                                text = "• $err",
                                style = MaterialTheme.typography.bodySmall,
                                color = errorAccent,
                            )
                        }
                        verifyReport.warnings.forEach { warn ->
                            Text(
                                text = "• Note: $warn",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        // 1. Profile selector
        item {
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = cs.surfaceVariant.copy(alpha = 0.45f)),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "1. Select Extracted Profile (${profiles.size} found)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (profiles.isEmpty()) {
                        Text(
                            text = "No extracted profiles found in Download/ShellKit_Profiles/ yet. Run an extraction in the Extract tab first, then tap Refresh.",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    } else {
                        profiles.forEach { prof ->
                            val isSelected = selectedProfile?.titleId == prof.titleId
                            Surface(
                                onClick = { selectedTitleId = prof.titleId },
                                shape = RoundedCornerShape(10.dp),
                                color = if (isSelected) cs.primaryContainer else cs.surface,
                                border = BorderStroke(
                                    width = if (isSelected) 1.5.dp else 1.dp,
                                    color = if (isSelected) cs.primary else cs.outlineVariant,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = prof.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "${prof.titleId} · ${prof.shaderCount} shaders · engine: ${prof.detectedEngine} · ${formatBytes(prof.totalBytes)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = cs.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Export controls + Advanced options
        if (selectedProfile != null) {
            item {
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = cs.surfaceVariant.copy(alpha = 0.45f)),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "2. Export Format",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            TextButton(onClick = { showAdvanced = !showAdvanced }) {
                                Text(if (showAdvanced) "Hide Options" else "Kit Options")
                            }
                        }

                        if (showAdvanced) {
                            OutlinedTextField(
                                value = kitVersion,
                                onValueChange = { kitVersion = it },
                                label = { Text("Kit Version (e.g. 1.0.0)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = sourceLabel,
                                onValueChange = { sourceLabel = it },
                                label = { Text("Source Label") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                text = "Build Kit index width (match your Peanuts Native build)",
                                style = MaterialTheme.typography.labelMedium,
                                color = cs.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = indexColumnCount == 57,
                                    onClick = { indexColumnCount = 57 },
                                    label = { Text("57 cols (dev)") },
                                )
                                FilterChip(
                                    selected = indexColumnCount == 54,
                                    onClick = { indexColumnCount = 54 },
                                    label = { Text("54 cols (0.2.x)") },
                                )
                            }
                            Text(
                                text = ".pnk Engine Tag",
                                style = MaterialTheme.typography.labelMedium,
                                color = cs.onSurfaceVariant,
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                            ) {
                                listOf("auto", "ue4", "ue5", "unity", "nintendo", "custom").forEach { eng ->
                                    FilterChip(
                                        selected = engineOverride == eng,
                                        onClick = { engineOverride = eng },
                                        label = { Text(eng) },
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = { onExportBuildKit(selectedProfile, options) },
                                enabled = !isBusy,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Build Kit (.zip)", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            FilledTonalButton(
                                onClick = { onExportPnkKit(selectedProfile, options) },
                                enabled = !isBusy,
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(".pnk Kit (v1)", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        OutlinedButton(
                            onClick = { onExportBoth(selectedProfile, options) },
                            enabled = !isBusy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Rounded.Inventory2, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Export Both (Build Kit + .pnk v1)")
                        }
                        Text(
                            text = "How to import Build Kit in Peanuts Native: Settings › App › Build kits › turn on Allow unsigned build kits › tap Use a kit file… and pick kit-<TID>-unsigned.zip from Download/ShellKit_Kits/build-kits/.",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        // 3. Exported kits list
        item {
            Text(
                text = "Exported Kits (${exportedKits.size})",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
        }

        if (exportedKits.isEmpty()) {
            item {
                Text(
                    text = "No kits exported yet. Select a profile above and export a Build Kit (.zip) or .pnk Kit.",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
        } else {
            items(exportedKits, key = { it.file.absolutePath }) { item ->
                Card(
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = cs.surface),
                    border = BorderStroke(1.dp, cs.outlineVariant),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.file.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${item.format.label} · ${item.titleId} · ${formatBytes(item.sizeBytes)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                                if (!item.publicPath.isNullOrBlank()) {
                                    Text(
                                        text = item.publicPath,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = { onVerifyKit(item) },
                                enabled = !isBusy,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Rounded.VerifiedUser, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Verify")
                            }
                            FilledTonalButton(
                                onClick = { onShareKit(item) },
                                enabled = !isBusy,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Share")
                            }
                            IconButton(
                                onClick = { onDeleteKit(item) },
                                enabled = !isBusy,
                            ) {
                                Icon(
                                    Icons.Rounded.DeleteOutline,
                                    contentDescription = "Delete kit",
                                    tint = errorAccent,
                                )
                            }
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}
