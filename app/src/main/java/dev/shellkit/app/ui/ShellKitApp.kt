package dev.shellkit.app.ui

import android.net.Uri
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.shellkit.app.data.CacheCategory
import dev.shellkit.app.data.CategoryUsage
import dev.shellkit.app.data.KeyVaultStatus
import dev.shellkit.app.data.LogEntry
import dev.shellkit.app.data.PipelineRunState
import dev.shellkit.app.data.StorageSnapshot
import dev.shellkit.app.data.ToolPackInfo
import dev.shellkit.app.data.UnsupportedReportInput
import dev.shellkit.app.data.formatBytes
import dev.shellkit.app.ui.theme.ShellKitColors

enum class AppTab(val label: String, val icon: ImageVector) {
    BUILD("Build", Icons.Rounded.Build),
    STORAGE("Storage", Icons.Rounded.Storage),
    TOOLS("Tools", Icons.Rounded.Extension),
    LOGS("Logs", Icons.Rounded.Terminal),
}

data class SelectedDump(
    val uri: Uri,
    val displayName: String,
    val sizeBytes: Long,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShellKitApp(
    keyStatus: KeyVaultStatus,
    storage: StorageSnapshot,
    pipeline: PipelineRunState,
    logEntries: List<LogEntry>,
    toolPacks: List<ToolPackInfo>,
    baseDump: SelectedDump?,
    updateDump: SelectedDump?,
    soundMuted: Boolean,
    autoCleanCache: Boolean,
    showTour: Boolean,
    statusBanner: String?,
    onFinishTour: () -> Unit,
    onReplayTour: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleAutoClean: (Boolean) -> Unit,
    onPickKeys: () -> Unit,
    onPickBaseDump: () -> Unit,
    onPickUpdateDump: () -> Unit,
    onClearUpdateDump: () -> Unit,
    onRefreshStorage: () -> Unit,
    onClearCategory: (CacheCategory) -> Unit,
    onClearAllCache: () -> Unit,
    onStartPipeline: (simulateUnsupported: Boolean) -> Unit,
    onVerifyDumpOnly: () -> Unit,
    onImportToolPack: () -> Unit,
    onToggleToolPack: (String, Boolean) -> Unit,
    onDeleteToolPack: (String) -> Unit,
    onResetToolPacks: () -> Unit,
    onCopyLogs: (String) -> Unit,
    onShareLogs: (String) -> Unit,
    onRequestSupport: (UnsupportedReportInput) -> Unit,
    onCopyReport: (UnsupportedReportInput) -> Unit,
    onShareCompletedPnk: (String) -> Unit = {},
) {
    var selectedTab by remember { mutableStateOf(AppTab.BUILD) }

    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(ShellKitColors.Background)) {
        val isWide = maxWidth >= 840.dp

        Scaffold(
            containerColor = ShellKitColors.Background,
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = ShellKitColors.Background,
                        titleContentColor = ShellKitColors.TextPrimary,
                    ),
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.Inventory2,
                                contentDescription = null,
                                tint = ShellKitColors.Accent,
                                modifier = Modifier.size(24.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = "ShellKit",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    },
                    actions = {
                        KeyStatusChip(status = keyStatus, onClick = onPickKeys)
                        Spacer(Modifier.width(6.dp))
                        IconButton(onClick = onToggleMute) {
                            Icon(
                                imageVector = if (soundMuted) Icons.Rounded.VolumeOff else Icons.Rounded.VolumeUp,
                                contentDescription = if (soundMuted) "Unmute UI sounds" else "Mute UI sounds",
                                tint = if (soundMuted) ShellKitColors.TextSecondary else ShellKitColors.Accent,
                            )
                        }
                    }
                )
            },
            bottomBar = {
                if (!isWide) {
                    NavigationBar(containerColor = ShellKitColors.Surface) {
                        AppTab.entries.forEach { tab ->
                            NavigationBarItem(
                                selected = selectedTab == tab,
                                onClick = { selectedTab = tab },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) },
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (isWide) {
                    NavigationRail(containerColor = ShellKitColors.Surface) {
                        Spacer(Modifier.height(12.dp))
                        AppTab.entries.forEach { tab ->
                            NavigationRailItem(
                                selected = selectedTab == tab,
                                onClick = { selectedTab = tab },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) },
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    when (selectedTab) {
                        AppTab.BUILD -> BuildScreen(
                            isWide = isWide,
                            keyStatus = keyStatus,
                            storage = storage,
                            pipeline = pipeline,
                            baseDump = baseDump,
                            updateDump = updateDump,
                            statusBanner = statusBanner,
                            onPickKeys = onPickKeys,
                            onPickBaseDump = onPickBaseDump,
                            onPickUpdateDump = onPickUpdateDump,
                            onClearUpdateDump = onClearUpdateDump,
                            onOpenStorage = { selectedTab = AppTab.STORAGE },
                            onOpenLogs = { selectedTab = AppTab.LOGS },
                            onVerifyDump = onVerifyDumpOnly,
                            onStartBuild = { onStartPipeline(false) },
                            onRequestSupport = onRequestSupport,
                            onCopyReport = onCopyReport,
                            onShareCompletedPnk = onShareCompletedPnk,
                        )
                        AppTab.STORAGE -> StorageScreen(
                            storage = storage,
                            autoCleanCache = autoCleanCache,
                            onToggleAutoClean = onToggleAutoClean,
                            onRefresh = onRefreshStorage,
                            onClearCategory = onClearCategory,
                            onClearAllCache = onClearAllCache,
                        )
                        AppTab.TOOLS -> ToolsScreen(
                            packs = toolPacks,
                            onImportToolPack = onImportToolPack,
                            onTogglePack = onToggleToolPack,
                            onDeletePack = onDeleteToolPack,
                            onResetToBuiltIn = onResetToolPacks,
                            onReplayTour = onReplayTour,
                        )
                        AppTab.LOGS -> LogsScreen(
                            entries = logEntries,
                            onCopyLogs = onCopyLogs,
                            onShareLogs = onShareLogs,
                        )
                    }
                }
            }
        }

        if (showTour) {
            GuidedTourOverlay(onFinish = onFinishTour)
        }
    }
}

@Composable
private fun KeyStatusChip(status: KeyVaultStatus, onClick: () -> Unit) {
    val bg = if (status.isReady) ShellKitColors.AccentMuted else Color(0xFF3A2512)
    val tint = if (status.isReady) ShellKitColors.Accent else ShellKitColors.Warning
    val text = if (status.isReady) "Keys Ready (${status.validKeyCount})" else "Import prod.keys"

    Surface(
        onClick = onClick,
        color = bg,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (status.isReady) Icons.Rounded.Key else Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = text,
                style = MaterialTheme.typography.labelMedium,
                color = ShellKitColors.TextPrimary,
            )
        }
    }
}

@Composable
private fun BuildScreen(
    isWide: Boolean,
    keyStatus: KeyVaultStatus,
    storage: StorageSnapshot,
    pipeline: PipelineRunState,
    baseDump: SelectedDump?,
    updateDump: SelectedDump?,
    statusBanner: String?,
    onPickKeys: () -> Unit,
    onPickBaseDump: () -> Unit,
    onPickUpdateDump: () -> Unit,
    onClearUpdateDump: () -> Unit,
    onOpenStorage: () -> Unit,
    onOpenLogs: () -> Unit,
    onVerifyDump: () -> Unit,
    onStartBuild: () -> Unit,
    onRequestSupport: (UnsupportedReportInput) -> Unit,
    onCopyReport: (UnsupportedReportInput) -> Unit,
    onShareCompletedPnk: (String) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (statusBanner != null) {
            item {
                Surface(
                    color = ShellKitColors.SurfaceElevated,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, ShellKitColors.Accent.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = statusBanner,
                        style = MaterialTheme.typography.bodyMedium,
                        color = ShellKitColors.TextPrimary,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }
        }

        if (!keyStatus.isReady) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = ShellKitColors.Surface),
                    border = BorderStroke(1.dp, ShellKitColors.Warning.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Key,
                            contentDescription = null,
                            tint = ShellKitColors.Warning,
                            modifier = Modifier.size(28.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Import prod.keys to unlock builds",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "Stored privately on device. Never packed into .pnk kits or logs.",
                                style = MaterialTheme.typography.bodySmall,
                                color = ShellKitColors.TextSecondary,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        FilledTonalButton(onClick = onPickKeys) {
                            Text("Import")
                        }
                    }
                }
            }
        }

        item {
            if (isWide) {
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    DumpPickerCard(
                        modifier = Modifier.weight(1f),
                        title = "Base Game Dump",
                        subtitle = ".nsp, .xci, or existing .nup (read in place)",
                        selected = baseDump,
                        onPick = onPickBaseDump,
                        onClear = null,
                    )
                    DumpPickerCard(
                        modifier = Modifier.weight(1f),
                        title = "Update File (Optional)",
                        subtitle = "Auto-matched to Base Title ID",
                        selected = updateDump,
                        onPick = onPickUpdateDump,
                        onClear = if (updateDump != null) onClearUpdateDump else null,
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    DumpPickerCard(
                        modifier = Modifier.fillMaxWidth(),
                        title = "Base Game Dump",
                        subtitle = ".nsp, .xci, or existing .nup (read in place)",
                        selected = baseDump,
                        onPick = onPickBaseDump,
                        onClear = null,
                    )
                    DumpPickerCard(
                        modifier = Modifier.fillMaxWidth(),
                        title = "Update File (Optional)",
                        subtitle = "Auto-matched to Base Title ID",
                        selected = updateDump,
                        onPick = onPickUpdateDump,
                        onClear = if (updateDump != null) onClearUpdateDump else null,
                    )
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onVerifyDump,
                    enabled = baseDump != null && keyStatus.isReady && !pipeline.isRunning,
                    modifier = Modifier.weight(1f).height(50.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(Icons.Rounded.VerifiedUser, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Verify Dump")
                }
                Button(
                    onClick = onStartBuild,
                    enabled = baseDump != null && keyStatus.isReady && !pipeline.isRunning,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = ShellKitColors.Accent,
                        contentColor = Color(0xFF061319),
                    ),
                    modifier = Modifier.weight(1f).height(50.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(Icons.Rounded.Memory, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (pipeline.isRunning) "Building..." else "Build .pnk Kit",
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        item {
            Text(
                text = "Build Pipeline",
                style = MaterialTheme.typography.titleSmall,
                color = ShellKitColors.TextSecondary,
            )
            Spacer(Modifier.height(6.dp))
            AnimatedPipelineDeck(
                state = pipeline,
                onOpenLogs = onOpenLogs,
                onRequestSupport = onRequestSupport,
                onCopyReport = onCopyReport,
                onShareCompletedPnk = onShareCompletedPnk,
            )
        }

        item {
            Card(
                onClick = onOpenStorage,
                colors = CardDefaults.cardColors(containerColor = ShellKitColors.Surface),
                border = BorderStroke(1.dp, ShellKitColors.Border),
                shape = RoundedCornerShape(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Storage,
                        contentDescription = null,
                        tint = ShellKitColors.Accent,
                        modifier = Modifier.size(24.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Cache Tracker",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Temp cache: ${formatBytes(storage.totalCacheBytes)}  |  Free: ${formatBytes(storage.freeDeviceBytes)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = ShellKitColors.TextSecondary,
                        )
                    }
                    Text(
                        text = "Manage",
                        style = MaterialTheme.typography.labelLarge,
                        color = ShellKitColors.Accent,
                    )
                }
            }
        }
    }
}

@Composable
private fun DumpPickerCard(
    modifier: Modifier,
    title: String,
    subtitle: String,
    selected: SelectedDump?,
    onPick: () -> Unit,
    onClear: (() -> Unit)?,
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = ShellKitColors.Surface),
        border = BorderStroke(
            1.dp,
            if (selected != null) ShellKitColors.Accent.copy(alpha = 0.6f) else ShellKitColors.Border
        ),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (selected != null) Icons.Rounded.CheckCircle else Icons.Rounded.FolderOpen,
                    contentDescription = null,
                    tint = if (selected != null) ShellKitColors.Success else ShellKitColors.Accent,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = selected?.let { "${it.displayName} (${formatBytes(it.sizeBytes)})" } ?: subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = if (selected != null) ShellKitColors.TextPrimary else ShellKitColors.TextSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = onPick, shape = RoundedCornerShape(10.dp)) {
                    Text(if (selected != null) "Change File" else "Select File")
                }
                if (onClear != null) {
                    OutlinedButton(onClick = onClear, shape = RoundedCornerShape(10.dp)) {
                        Text("Remove")
                    }
                }
            }
        }
    }
}

@Composable
private fun StorageScreen(
    storage: StorageSnapshot,
    autoCleanCache: Boolean,
    onToggleAutoClean: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onClearCategory: (CacheCategory) -> Unit,
    onClearAllCache: () -> Unit,
) {
    val usedRatio = if (storage.totalDeviceBytes > 0L) {
        ((storage.totalDeviceBytes - storage.freeDeviceBytes).toFloat() / storage.totalDeviceBytes.toFloat())
            .coerceIn(0f, 1f)
    } else 0f
    val animatedRatio by animateFloatAsState(
        targetValue = usedRatio,
        animationSpec = tween(durationMillis = 450),
        label = "storageRatio",
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = ShellKitColors.Surface),
                border = BorderStroke(1.dp, ShellKitColors.Border),
                shape = RoundedCornerShape(16.dp),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column {
                            Text(
                                text = "Generated Cache",
                                style = MaterialTheme.typography.labelLarge,
                                color = ShellKitColors.TextSecondary,
                            )
                            Text(
                                text = formatBytes(storage.totalCacheBytes),
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.Bold,
                                color = ShellKitColors.TextPrimary,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            IconButton(onClick = onRefresh) {
                                Icon(Icons.Rounded.Refresh, contentDescription = "Refresh storage")
                            }
                            Button(
                                onClick = onClearAllCache,
                                enabled = storage.totalCacheBytes > 0L,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = ShellKitColors.Accent,
                                    contentColor = Color(0xFF061319),
                                ),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Clear Cache", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    LinearProgressIndicator(
                        progress = { animatedRatio },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(8.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = ShellKitColors.Accent,
                        trackColor = ShellKitColors.SurfaceElevated,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Device free: ${formatBytes(storage.freeDeviceBytes)}  |  Exported .pnk kits: ${formatBytes(storage.totalExportedBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = ShellKitColors.TextSecondary,
                    )

                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Auto-clean cache after .pnk export",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "Deletes temp .nup, survey heads, and shader scratch once verified.",
                                style = MaterialTheme.typography.bodySmall,
                                color = ShellKitColors.TextSecondary,
                            )
                        }
                        Switch(checked = autoCleanCache, onCheckedChange = onToggleAutoClean)
                    }
                }
            }
        }

        items(storage.categories, key = { it.category.name }) { usage ->
            CategoryRow(usage = usage, onClear = { onClearCategory(usage.category) })
        }
    }
}

@Composable
private fun CategoryRow(usage: CategoryUsage, onClear: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = ShellKitColors.Surface),
        border = BorderStroke(1.dp, ShellKitColors.Border),
        shape = RoundedCornerShape(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = usage.category.label,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = "${usage.fileCount} files  |  ${if (usage.category.isTemporary) "Temporary cache" else "Kept on Clear Cache"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = ShellKitColors.TextSecondary,
                )
            }
            Text(
                text = formatBytes(usage.bytes),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (usage.bytes > 0L) ShellKitColors.TextPrimary else ShellKitColors.TextSecondary,
            )
            Spacer(Modifier.width(8.dp))
            IconButton(
                onClick = onClear,
                enabled = usage.bytes > 0L,
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Clear ${usage.category.label}",
                    tint = if (usage.bytes > 0L) ShellKitColors.Error else ShellKitColors.TextSecondary.copy(alpha = 0.4f),
                )
            }
        }
    }
}
