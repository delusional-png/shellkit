package dev.shellkit.app.ui

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.PauseCircleOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Queue
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.shellkit.app.data.AppUpdateInfo
import dev.shellkit.app.data.BuildHistoryEntry
import dev.shellkit.app.data.SavedBuildLog
import dev.shellkit.app.data.CacheCategory
import dev.shellkit.app.data.CategoryUsage
import dev.shellkit.app.data.GameProfileRecipe
import dev.shellkit.app.data.KeyVaultStatus
import dev.shellkit.app.data.PipelineCheckpoint
import dev.shellkit.app.data.PlaytestLogSummary
import dev.shellkit.app.data.PrewarmKeysInfo
import dev.shellkit.app.data.ProfileInspectReport
import dev.shellkit.app.data.UpstreamSearchResult
import dev.shellkit.app.data.PipelineRunState
import dev.shellkit.app.data.StorageSnapshot
import dev.shellkit.app.data.ToolPackInfo
import dev.shellkit.app.data.UnsupportedReportInput
import dev.shellkit.app.data.formatBytes
import dev.shellkit.app.engine.DumpInspector
import dev.shellkit.app.engine.PnkInspectionReport
import dev.shellkit.app.engine.DiscoveredProfile
import dev.shellkit.app.BuildConfig
import dev.shellkit.app.engine.ExportedKitItem
import dev.shellkit.app.engine.KitExportOptions
import dev.shellkit.app.engine.KitVerifyReport
import dev.shellkit.app.ui.theme.ShellKitDimens
import dev.shellkit.app.ui.theme.shellKitErrorAccent
import dev.shellkit.app.ui.theme.shellKitSuccessColor
import dev.shellkit.app.ui.theme.shellKitWarningColor

enum class AppTab(val label: String, val icon: ImageVector) {
    BUILD("Extract", Icons.Rounded.Build),
    HISTORY("History", Icons.Rounded.History),
    SHADERS("Shaders", Icons.Rounded.AutoAwesome),
    KITS("Kits", Icons.Rounded.Inventory2),
    TOOLS("Tools", Icons.Rounded.Extension),
    STORAGE("Storage", Icons.Rounded.Storage),
}

data class SelectedDump(
    val uri: Uri,
    val displayName: String,
    val sizeBytes: Long,
)

enum class QueueItemStatus(val label: String) {
    QUEUED("Queued"),
    RUNNING("Building..."),
    BUILT("Built"),
    UNSUPPORTED("Not Supported"),
    FAILED("Failed"),
}

data class BatchQueueItem(
    val dump: SelectedDump,
    val status: QueueItemStatus = QueueItemStatus.QUEUED,
    val note: String = "",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShellKitApp(
    keyStatus: KeyVaultStatus,
    storage: StorageSnapshot,
    pipeline: PipelineRunState,
    hasLogs: Boolean,
    historyEntries: List<BuildHistoryEntry>,
    pendingCheckpoint: PipelineCheckpoint?,
    batchQueue: List<BatchQueueItem>,
    toolPacks: List<ToolPackInfo>,
    recipes: List<GameProfileRecipe>,
    baseDump: SelectedDump?,
    updateDump: SelectedDump?,
    isBaseAlreadyVerified: Boolean,
    autoCleanCache: Boolean,
    showTour: Boolean,
    statusBanner: String?,
    onFinishTour: () -> Unit,
    onReplayTour: () -> Unit,
    onToggleAutoClean: (Boolean) -> Unit,
    onPickKeys: () -> Unit,
    onPickBaseDump: () -> Unit,
    onPickUpdateDump: () -> Unit,
    onClearUpdateDump: () -> Unit,
    onPickBatchQueue: () -> Unit,
    onRunBatchQueue: () -> Unit,
    onClearBatchQueue: () -> Unit,
    onRefreshStorage: () -> Unit,
    onClearCategory: (CacheCategory) -> Unit,
    onClearAllCache: () -> Unit,
    onStartPipeline: () -> Unit,
    onVerifyDumpOnly: () -> Unit,
    onStopPipeline: () -> Unit,
    onResumeCheckpoint: () -> Unit,
    onDiscardCheckpoint: () -> Unit,
    onImportToolPack: () -> Unit,
    onImportRecipe: () -> Unit,
    onToggleToolPack: (String, Boolean) -> Unit,
    onDeleteToolPack: (String) -> Unit,
    onDeleteRecipe: (String) -> Unit,
    extractorStatus: String = "Built-in Peanuts Native packer",
    unoodleStatus: String = "arm64-v8a NEON",
    isUpdatingExtractor: Boolean = false,
    onUpdateExtractorFromGithub: (String, String) -> Unit = { _, _ -> },
    onResetToolPacks: () -> Unit,
    onCopyLogs: () -> Unit,
    onShareLogs: () -> Unit,
    onRequestSupport: (UnsupportedReportInput) -> Unit,
    onCopyReport: (UnsupportedReportInput) -> Unit,
    onShareCompletedPnk: (String) -> Unit,
    onSaveCompletedPnk: (String) -> Unit = {},
    onOpenInPeanutsNative: (String) -> Unit = {},
    onReportGameIssue: () -> Unit = {},
    onCopyIssueTemplate: () -> Unit = {},
    pnkInspection: PnkInspectionReport?,
    onInspectPnk: () -> Unit,
    onDismissPnkInspection: () -> Unit,
    onDeleteHistoryEntry: (BuildHistoryEntry) -> Unit,
    workerCount: Int = 2,
    onSelectWorkerCount: (Int) -> Unit = {},
    upstreamProfileStatus: String? = null,
    onClearUpstreamProfile: () -> Unit = {},
    forkRepo: String = "delusional-png/peanuts-native-stray",
    onForkRepoChange: (String) -> Unit = {},
    onPushInTermux: (String, String?) -> Unit = { _, _ -> },
    onPushHistoryInTermux: (BuildHistoryEntry) -> Unit = {},
    upstreamQuery: String = "",
    upstreamSearching: Boolean = false,
    upstreamResult: UpstreamSearchResult? = null,
    onUpstreamQueryChange: (String) -> Unit = {},
    onSearchUpstream: (Boolean) -> Unit = {},
    onLoadUpstreamProfile: (String) -> Unit = {},
    onOpenUrl: (String) -> Unit = {},
    playtestLogSummary: PlaytestLogSummary? = null,
    onPickPlaytestLog: () -> Unit = {},
    onCopyPrSummary: (String) -> Unit = {},
    prewarmKeysInfo: PrewarmKeysInfo? = null,
    onPickPrewarmKeys: () -> Unit = {},
    onShareZippedKeys: () -> Unit = {},
    profileInspectReport: ProfileInspectReport? = null,
    onPickProfileZip: () -> Unit = {},
    onCopyAiFixPrompt: () -> Unit = {},
    verifyIntegrityBeforeExtract: Boolean = true,
    onToggleVerifyIntegrity: (Boolean) -> Unit = {},
    autoBuildTestApk: Boolean = true,
    onToggleAutoBuildTestApk: (Boolean) -> Unit = {},
    savedBuildLogs: List<SavedBuildLog> = emptyList(),
    onCopySavedLog: (String) -> Unit = {},
    onShareSavedLog: (String) -> Unit = {},
    onDeleteSavedLog: (String) -> Unit = {},
    onDeleteAllSavedLogs: () -> Unit = {},
    discoveredProfiles: List<DiscoveredProfile> = emptyList(),
    exportedKits: List<ExportedKitItem> = emptyList(),
    kitExportBusy: Boolean = false,
    lastKitResultMessage: String? = null,
    kitVerifyReport: KitVerifyReport? = null,
    onRefreshKits: () -> Unit = {},
    onExportBuildKit: (DiscoveredProfile, KitExportOptions) -> Unit = { _, _ -> },
    onExportPnkKit: (DiscoveredProfile, KitExportOptions) -> Unit = { _, _ -> },
    onExportBothKits: (DiscoveredProfile, KitExportOptions) -> Unit = { _, _ -> },
    onConvertPnkFileToBuildKit: (KitExportOptions) -> Unit = {},
    onConvertExportedPnkToBuildKit: (ExportedKitItem, KitExportOptions) -> Unit = { _, _ -> },
    onVerifyKit: (ExportedKitItem) -> Unit = {},
    onShareKit: (ExportedKitItem) -> Unit = {},
    onDeleteKit: (ExportedKitItem) -> Unit = {},
    onDismissKitVerifyReport: () -> Unit = {},
    availableUpdate: AppUpdateInfo? = null,
    showUpdateBanner: Boolean = false,
    showUpdateDialog: Boolean = false,
    isCheckingUpdate: Boolean = false,
    updateDownloadProgress: Float? = null,
    updateDownloadLabel: String? = null,
    onCheckForUpdate: () -> Unit = {},
    onOpenUpdateDialog: () -> Unit = {},
    onDismissUpdateBanner: () -> Unit = {},
    onDownloadAndInstallUpdate: () -> Unit = {},
    onDismissUpdateDialog: () -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    var selectedTab by rememberSaveable { mutableStateOf(AppTab.BUILD) }
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val visibleNavTabs = remember {
        if (BuildConfig.PNK_ONLY) {
            AppTab.entries.filter { it != AppTab.TOOLS && it != AppTab.STORAGE }
        } else {
            AppTab.entries.filter { it != AppTab.STORAGE }
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(cs.background)) {
        val isWide = maxWidth >= 840.dp

        Scaffold(
            modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
            containerColor = cs.background,
            topBar = {
                TopAppBar(
                    scrollBehavior = scrollBehavior,
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = cs.background,
                        scrolledContainerColor = cs.surfaceContainer,
                        titleContentColor = cs.onBackground,
                    ),
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.Memory,
                                contentDescription = null,
                                tint = cs.primary,
                                modifier = Modifier.size(24.dp),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = if (BuildConfig.PNK_ONLY) "ShellKit PNK" else "ShellKit",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                selectedTab = if (selectedTab == AppTab.STORAGE) AppTab.BUILD else AppTab.STORAGE
                                if (selectedTab == AppTab.STORAGE) onRefreshStorage()
                            },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Storage,
                                contentDescription = "Storage & cache",
                                tint = if (selectedTab == AppTab.STORAGE) cs.primary else cs.onSurfaceVariant,
                            )
                        }
                        IconButton(
                            onClick = onCheckForUpdate,
                            enabled = !isCheckingUpdate,
                        ) {
                            if (isCheckingUpdate) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp,
                                    color = cs.primary,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.SystemUpdate,
                                    contentDescription = "Check for app updates",
                                    tint = if (availableUpdate != null) shellKitSuccessColor() else cs.primary,
                                )
                            }
                        }
                        if (hasLogs) {
                            IconButton(onClick = onShareLogs) {
                                Icon(
                                    imageVector = Icons.Rounded.Share,
                                    contentDescription = "Share background build logs",
                                    tint = cs.primary,
                                )
                            }
                        }
                    }
                )
            },
            bottomBar = {
                if (!isWide) {
                    NavigationBar(containerColor = cs.surfaceContainer) {
                        visibleNavTabs.forEach { tab ->
                            val tabLabel = if (BuildConfig.PNK_ONLY && tab == AppTab.KITS) "PNK" else tab.label
                            NavigationBarItem(
                                selected = selectedTab == tab,
                                onClick = {
                                    selectedTab = tab
                                    if (tab == AppTab.KITS) onRefreshKits()
                                },
                                icon = { Icon(tab.icon, contentDescription = tabLabel) },
                                label = { Text(tabLabel, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) },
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
                    NavigationRail(containerColor = cs.surfaceContainer) {
                        Spacer(Modifier.height(12.dp))
                        visibleNavTabs.forEach { tab ->
                            val tabLabel = if (BuildConfig.PNK_ONLY && tab == AppTab.KITS) "PNK" else tab.label
                            NavigationRailItem(
                                selected = selectedTab == tab,
                                onClick = {
                                    selectedTab = tab
                                    if (tab == AppTab.KITS) onRefreshKits()
                                },
                                icon = { Icon(tab.icon, contentDescription = tabLabel) },
                                label = { Text(tabLabel, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                }

                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    if (showUpdateBanner && availableUpdate != null) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(onClick = onOpenUpdateDialog),
                            color = cs.primaryContainer.copy(alpha = 0.55f),
                            border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.35f)),
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.SystemUpdate,
                                    contentDescription = null,
                                    tint = shellKitSuccessColor(),
                                    modifier = Modifier.size(20.dp),
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Update available · v${availableUpdate.displayVersion}",
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        color = cs.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = "Tap to see what's new & install",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    text = "Update",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cs.primary,
                                )
                                IconButton(
                                    onClick = onDismissUpdateBanner,
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Dismiss update notice",
                                        tint = cs.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }

                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        Crossfade(
                            targetState = selectedTab,
                            animationSpec = tween(durationMillis = 180),
                            label = "tabCrossfade",
                        ) { activeTab ->
                        when (activeTab) {
                        AppTab.BUILD -> BuildScreen(
                            isWide = isWide,
                            keyStatus = keyStatus,
                            storage = storage,
                            pipeline = pipeline,
                            pendingCheckpoint = pendingCheckpoint,
                            batchQueue = batchQueue,
                            baseDump = baseDump,
                            updateDump = updateDump,
                            isBaseAlreadyVerified = isBaseAlreadyVerified,
                            statusBanner = statusBanner,
                            onPickKeys = onPickKeys,
                            onPickBaseDump = onPickBaseDump,
                            onPickUpdateDump = onPickUpdateDump,
                            onClearUpdateDump = onClearUpdateDump,
                            onPickBatchQueue = onPickBatchQueue,
                            onRunBatchQueue = onRunBatchQueue,
                            onClearBatchQueue = onClearBatchQueue,
                            onOpenStorage = { selectedTab = AppTab.STORAGE },
                            onOpenHistory = { selectedTab = AppTab.HISTORY },
                            onVerifyDump = onVerifyDumpOnly,
                            onStartBuild = onStartPipeline,
                            onStopBuild = onStopPipeline,
                            onResumeCheckpoint = onResumeCheckpoint,
                            onDiscardCheckpoint = onDiscardCheckpoint,
                            onShareLogs = onShareLogs,
                            onCopyLogs = onCopyLogs,
                            onRequestSupport = onRequestSupport,
                            onCopyReport = onCopyReport,
                            onShareCompletedPnk = onShareCompletedPnk,
                            onSaveCompletedPnk = onSaveCompletedPnk,
                            onOpenInPeanutsNative = onOpenInPeanutsNative,
                            onReportGameIssue = onReportGameIssue,
                            workerCount = workerCount,
                            onSelectWorkerCount = onSelectWorkerCount,
                            upstreamProfileStatus = upstreamProfileStatus,
                            onClearUpstreamProfile = onClearUpstreamProfile,
                            onPushInTermux = onPushInTermux,
                            onCopyAiFixPrompt = onCopyAiFixPrompt,
                            verifyIntegrityBeforeExtract = verifyIntegrityBeforeExtract,
                            onToggleVerifyIntegrity = onToggleVerifyIntegrity,
                        )
                        AppTab.HISTORY -> HistoryScreen(
                            entries = historyEntries,
                            onSharePnk = onShareCompletedPnk,
                            onExportPnk = { entry -> onSaveCompletedPnk(entry.titleId) },
                            onDeleteEntry = onDeleteHistoryEntry,
                            onPushInTermux = onPushHistoryInTermux,
                            savedLogs = savedBuildLogs,
                            onCopySavedLog = onCopySavedLog,
                            onShareSavedLog = onShareSavedLog,
                            onDeleteSavedLog = onDeleteSavedLog,
                            onDeleteAllSavedLogs = onDeleteAllSavedLogs,
                        )
                        AppTab.SHADERS -> SupportedShadersScreen(
                            activeToolPacks = toolPacks,
                            recipes = recipes,
                            onAddShaderSupport = onImportToolPack,
                            onToggleToolPack = onToggleToolPack,
                            onDeleteToolPack = onDeleteToolPack,
                        )
                        AppTab.TOOLS -> ToolsScreen(
                            upstreamQuery = upstreamQuery,
                            upstreamSearching = upstreamSearching,
                            upstreamResult = upstreamResult,
                            onUpstreamQueryChange = onUpstreamQueryChange,
                            onSearchUpstream = onSearchUpstream,
                            onLoadUpstreamProfile = onLoadUpstreamProfile,
                            onOpenUrl = onOpenUrl,
                            playtestLogSummary = playtestLogSummary,
                            onPickPlaytestLog = onPickPlaytestLog,
                            onCopyPrSummary = onCopyPrSummary,
                            prewarmKeysInfo = prewarmKeysInfo,
                            onPickPrewarmKeys = onPickPrewarmKeys,
                            onShareZippedKeys = onShareZippedKeys,
                            profileInspectReport = profileInspectReport,
                            onPickProfileZip = onPickProfileZip,
                            onOpenGameIssueReport = onReportGameIssue,
                            onShareDebugLogs = onShareLogs,
                            onCopyAiFixPrompt = onCopyAiFixPrompt,
                        )
                        AppTab.KITS -> KitsScreen(
                            profiles = discoveredProfiles,
                            exportedKits = exportedKits,
                            isBusy = kitExportBusy,
                            lastResultMessage = lastKitResultMessage,
                            verifyReport = kitVerifyReport,
                            onRefresh = onRefreshKits,
                            onExportBuildKit = onExportBuildKit,
                            onExportPnkKit = onExportPnkKit,
                            onExportBoth = onExportBothKits,
                            onConvertPnkFileToBuildKit = onConvertPnkFileToBuildKit,
                            onConvertExportedPnkToBuildKit = onConvertExportedPnkToBuildKit,
                            onVerifyKit = onVerifyKit,
                            onShareKit = onShareKit,
                            onDeleteKit = onDeleteKit,
                            onDismissVerifyReport = onDismissKitVerifyReport,
                        )
                        AppTab.STORAGE -> StorageScreen(
                            storage = storage,
                            autoCleanCache = autoCleanCache,
                            onToggleAutoClean = onToggleAutoClean,
                            onRefresh = onRefreshStorage,
                            onClearCategory = onClearCategory,
                            onClearAllCache = onClearAllCache,
                            forkRepo = forkRepo,
                            onForkRepoChange = onForkRepoChange,
                            autoBuildTestApk = autoBuildTestApk,
                            onToggleAutoBuildTestApk = onToggleAutoBuildTestApk,
                        )
                    }
                        }
                    }
                }
            }
        }

        if (showTour) {
            GuidedTourOverlay(onFinish = onFinishTour)
        }

        if (showUpdateDialog && availableUpdate != null) {
            val downloading = updateDownloadProgress != null
            AlertDialog(
                onDismissRequest = { if (!downloading) onDismissUpdateDialog() },
                containerColor = cs.surface,
                title = {
                    Text(
                        text = "Update Available (${availableUpdate.displayVersion})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "Installed: v${BuildConfig.VERSION_NAME}  →  New: v${availableUpdate.displayVersion}",
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.primary,
                        )
                        val changelogLines = remember(availableUpdate.releaseNotes) {
                            formatReleaseNotes(availableUpdate.releaseNotes)
                        }
                        if (changelogLines.isNotEmpty()) {
                            if (!changelogLines.first().first) {
                                Text(
                                    text = "What's New",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cs.onSurface,
                                )
                            }
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp, max = 220.dp)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                changelogLines.forEach { (isHeading, lineText) ->
                                    Text(
                                        text = lineText,
                                        style = if (isHeading) {
                                            MaterialTheme.typography.labelMedium
                                        } else {
                                            MaterialTheme.typography.bodySmall
                                        },
                                        fontWeight = if (isHeading) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (isHeading) cs.onSurface else cs.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        if (downloading) {
                            val pct = (updateDownloadProgress ?: 0f).coerceIn(0f, 1f)
                            LinearProgressIndicator(
                                progress = { pct },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                text = updateDownloadLabel ?: "Downloading update...",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = onDownloadAndInstallUpdate,
                        enabled = !downloading,
                    ) {
                        Text(if (downloading) "Downloading..." else "Download & Install")
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = onDismissUpdateDialog,
                        enabled = !downloading,
                    ) {
                        Text("Later")
                    }
                },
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
    pendingCheckpoint: PipelineCheckpoint?,
    batchQueue: List<BatchQueueItem>,
    baseDump: SelectedDump?,
    updateDump: SelectedDump?,
    isBaseAlreadyVerified: Boolean,
    statusBanner: String?,
    onPickKeys: () -> Unit,
    onPickBaseDump: () -> Unit,
    onPickUpdateDump: () -> Unit,
    onClearUpdateDump: () -> Unit,
    onPickBatchQueue: () -> Unit,
    onRunBatchQueue: () -> Unit,
    onClearBatchQueue: () -> Unit,
    onOpenStorage: () -> Unit,
    onOpenHistory: () -> Unit,
    onVerifyDump: () -> Unit,
    onStartBuild: () -> Unit,
    onStopBuild: () -> Unit,
    onResumeCheckpoint: () -> Unit,
    onDiscardCheckpoint: () -> Unit,
    onShareLogs: () -> Unit,
    onCopyLogs: () -> Unit,
    onRequestSupport: (UnsupportedReportInput) -> Unit,
    onCopyReport: (UnsupportedReportInput) -> Unit,
    onShareCompletedPnk: (String) -> Unit,
    onSaveCompletedPnk: (String) -> Unit = {},
    onOpenInPeanutsNative: (String) -> Unit = {},
    onReportGameIssue: () -> Unit = {},
    workerCount: Int = 2,
    onSelectWorkerCount: (Int) -> Unit = {},
    upstreamProfileStatus: String? = null,
    onClearUpstreamProfile: () -> Unit = {},
    onPushInTermux: (String, String?) -> Unit = { _, _ -> },
    onCopyAiFixPrompt: () -> Unit = {},
    verifyIntegrityBeforeExtract: Boolean = true,
    onToggleVerifyIntegrity: (Boolean) -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (pendingCheckpoint != null && !pipeline.isRunning) {
            item {
                ResumeCheckpointBanner(
                    checkpoint = pendingCheckpoint,
                    onResume = onResumeCheckpoint,
                    onDiscard = onDiscardCheckpoint,
                )
            }
        }

        if (statusBanner != null) {
            item {
                Surface(
                    color = cs.surfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = statusBanner,
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp),
                    )
                }
            }
        }

        if (!keyStatus.isReady) {
            item {
                val warnColor = shellKitWarningColor()
                ShellKitCard(
                    containerColor = cs.surfaceContainerLow,
                    borderColor = warnColor.copy(alpha = 0.55f),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Key,
                            contentDescription = null,
                            tint = warnColor,
                            modifier = Modifier.size(28.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Import prod.keys to unlock builds",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSurface,
                            )
                            Text(
                                text = "Stored privately on device. Never exported into profiles or logs.",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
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
            val updateMatchNote: Pair<String, Boolean>? = if (baseDump != null && updateDump != null) {
                val baseTid = DumpInspector.extractTitleIdFromText(baseDump.displayName)
                val updTid = DumpInspector.extractTitleIdFromText(updateDump.displayName)
                when {
                    baseTid != null && updTid != null && baseTid.take(13) == updTid.take(13) ->
                        "Matched to Base Title ID ($baseTid)" to true
                    baseTid != null && updTid != null ->
                        "Title ID mismatch: Base $baseTid vs Update $updTid" to false
                    else -> null
                }
            } else null

            var showInputsWhileRunning by remember(pipeline.isRunning) { mutableStateOf(false) }

            if (pipeline.isRunning && !showInputsWhileRunning) {
                ShellKitCard(
                    containerColor = cs.surfaceContainerHigh,
                    borderColor = cs.primary.copy(alpha = 0.45f),
                    contentPadding = ShellKitDimens.CompactPadding,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Memory,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Building: ${pipeline.targetLabel.ifBlank { baseDump?.displayName ?: "Game Dump" }}",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sub = buildString {
                                if (updateDump != null) append("+ Update attached")
                                if (batchQueue.isNotEmpty()) {
                                    if (isNotEmpty()) append(" · ")
                                    append("Queue: ${batchQueue.size}")
                                }
                            }.ifEmpty { "Extraction running in place" }
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(onClick = { showInputsWhileRunning = true }) {
                            Text("Show Files")
                        }
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (pipeline.isRunning) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(onClick = { showInputsWhileRunning = false }) {
                                Text("Collapse Files")
                            }
                        }
                    }
                    if (isWide) {
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            DumpPickerCard(
                                modifier = Modifier.weight(1f),
                                title = "Base Game Dump",
                                subtitle = ".nsp, .xci, or existing .nup (read in place)",
                                selected = baseDump,
                                onPick = onPickBaseDump,
                                onClear = null,
                                secondaryLabel = "Batch Queue",
                                onSecondary = onPickBatchQueue,
                            )
                            DumpPickerCard(
                                modifier = Modifier.weight(1f),
                                title = "Update File (Optional)",
                                subtitle = "Auto-matched to Base Title ID",
                                selected = updateDump,
                                onPick = onPickUpdateDump,
                                onClear = if (updateDump != null) onClearUpdateDump else null,
                                matchNote = updateMatchNote,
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
                                secondaryLabel = "Batch Queue",
                                onSecondary = onPickBatchQueue,
                            )
                            DumpPickerCard(
                                modifier = Modifier.fillMaxWidth(),
                                title = "Update File (Optional)",
                                subtitle = "Auto-matched to Base Title ID",
                                selected = updateDump,
                                onPick = onPickUpdateDump,
                                onClear = if (updateDump != null) onClearUpdateDump else null,
                                matchNote = updateMatchNote,
                            )
                        }
                    }
                }
            }
        }

        if (batchQueue.isNotEmpty() && !pipeline.isRunning) {
            item {
                BatchQueueCard(
                    items = batchQueue,
                    isRunning = pipeline.isRunning,
                    keysReady = keyStatus.isReady,
                    onRunQueue = onRunBatchQueue,
                    onClearQueue = onClearBatchQueue,
                )
            }
        }

        item {
            if (pipeline.isRunning) {
                OutlinedButton(
                    onClick = onStopBuild,
                    border = BorderStroke(1.dp, cs.error),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.error),
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Icon(Icons.Rounded.PauseCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Pause / Stop Build (Can Resume Later)", fontWeight = FontWeight.SemiBold)
                }
            } else {
                Column(modifier = Modifier.fillMaxWidth()) {
            if (upstreamProfileStatus != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = cs.primaryContainer.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Update Existing Profile Mode",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.primary,
                            )
                            Text(
                                upstreamProfileStatus,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        TextButton(onClick = onClearUpstreamProfile) {
                            Text("Clear")
                        }
                    }
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = cs.surface),
                border = BorderStroke(1.dp, cs.outline.copy(alpha = 0.45f)),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            "Verify ROM Integrity (Recommended)",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                        )
                        Text(
                            if (verifyIntegrityBeforeExtract) "Checks NCA SHA-256 before extracting to catch corrupt dumps." else "Skipped during extraction (faster on large trusted dumps).",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = verifyIntegrityBeforeExtract,
                        onCheckedChange = onToggleVerifyIntegrity,
                        enabled = !pipeline.isRunning,
                    )
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = cs.surface),
                border = BorderStroke(1.dp, cs.outline.copy(alpha = 0.45f)),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Speed, contentDescription = null, tint = cs.primary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "Extraction Speed (Workers)",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val modes = listOf(
                            Triple(1, "Safe (J=1)", "Low RAM"),
                            Triple(2, "Balanced (J=2)", "Recommended"),
                            Triple(4, "Fast (J=4)", "High speed"),
                        )
                        modes.forEach { (jVal, label, sub) ->
                            val selected = workerCount == jVal
                            if (selected) {
                                Button(
                                    onClick = { onSelectWorkerCount(jVal) },
                                    enabled = !pipeline.isRunning,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = cs.primary,
                                        contentColor = cs.onPrimary,
                                    ),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(sub, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { onSelectWorkerCount(jVal) },
                                    enabled = !pipeline.isRunning,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(sub, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
            }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(
                        onClick = onVerifyDump,
                        enabled = baseDump != null && keyStatus.isReady,
                        modifier = Modifier.weight(1f).height(50.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Rounded.VerifiedUser, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (isBaseAlreadyVerified) "Verified" else "Verify Dump")
                    }
                    Button(
                        onClick = onStartBuild,
                        enabled = baseDump != null && keyStatus.isReady,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = cs.primary,
                            contentColor = cs.onPrimary,
                        ),
                        modifier = Modifier.weight(1f).height(50.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(Icons.Rounded.Memory, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Extract Profile", fontWeight = FontWeight.SemiBold)
                    }
                }
                }
            }
        }

        item {
            Text(
                text = "Profile Extraction Pipeline",
                style = MaterialTheme.typography.titleSmall,
                color = cs.onSurfaceVariant,
            )
            Spacer(Modifier.height(6.dp))
            AnimatedPipelineDeck(
                state = pipeline,
                onShareLogs = onShareLogs,
                onCopyLogs = onCopyLogs,
                onRequestSupport = onRequestSupport,
                onCopyReport = onCopyReport,
                onShareCompletedPnk = onShareCompletedPnk,
                onSaveCompletedPnk = onSaveCompletedPnk,
                onOpenInPeanutsNative = onOpenInPeanutsNative,
                onOpenHistory = onOpenHistory,
                onPickNextGame = onPickBaseDump,
                onReportGameIssue = onReportGameIssue,
                onPushInTermux = onPushInTermux,
                onCopyAiFixPrompt = onCopyAiFixPrompt,
            )
        }

        item {
            Card(
                onClick = onOpenStorage,
                colors = CardDefaults.cardColors(containerColor = cs.surface),
                border = BorderStroke(1.dp, cs.outline.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Storage,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(24.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Cache Tracker",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                        )
                        Text(
                            text = "Temp cache: ${formatBytes(storage.totalCacheBytes)}  |  Free: ${formatBytes(storage.freeDeviceBytes)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = "Manage",
                        style = MaterialTheme.typography.labelLarge,
                        color = cs.primary,
                    )
                }
            }
        }
    }
}

@Composable
private fun BatchQueueCard(
    items: List<BatchQueueItem>,
    isRunning: Boolean,
    keysReady: Boolean,
    onRunQueue: () -> Unit,
    onClearQueue: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val successColor = shellKitSuccessColor()

    Card(
        colors = CardDefaults.cardColors(containerColor = cs.surface),
        border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.55f)),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Queue, contentDescription = null, tint = cs.primary, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Batch Queue (${items.size} games)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurface,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onRunQueue,
                        enabled = !isRunning && keysReady && items.any { it.status == QueueItemStatus.QUEUED },
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Run Queue")
                    }
                    OutlinedButton(
                        onClick = onClearQueue,
                        enabled = !isRunning,
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Text("Clear")
                    }
                }
            }

            items.forEach { item ->
                val statusColor = when (item.status) {
                    QueueItemStatus.BUILT -> successColor
                    QueueItemStatus.RUNNING -> cs.primary
                    QueueItemStatus.UNSUPPORTED, QueueItemStatus.FAILED -> cs.error
                    QueueItemStatus.QUEUED -> cs.onSurfaceVariant
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = item.dump.displayName,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = item.status.label,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = statusColor,
                    )
                }
            }
        }
    }
}

@Composable
private fun ResumeCheckpointBanner(
    checkpoint: PipelineCheckpoint,
    onResume: () -> Unit,
    onDiscard: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    Card(
        colors = CardDefaults.cardColors(containerColor = cs.surface),
        border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.6f)),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Interrupted Build Found",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = cs.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "${checkpoint.dumpDisplayName} stopped after step ${checkpoint.completedStepIndex + 1} of 6.",
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onResume,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = cs.primary,
                        contentColor = cs.onPrimary,
                    ),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Resume Build", fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = onDiscard,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = cs.onSurface),
                    border = BorderStroke(1.dp, cs.outline),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text("Discard")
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
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
    matchNote: Pair<String, Boolean>? = null,
) {
    val cs = MaterialTheme.colorScheme
    val successColor = shellKitSuccessColor()

    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = cs.surface),
        border = BorderStroke(
            1.dp,
            if (selected != null) cs.primary.copy(alpha = 0.6f) else cs.outline.copy(alpha = 0.5f)
        ),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (selected != null) Icons.Rounded.CheckCircle else Icons.Rounded.FolderOpen,
                    contentDescription = null,
                    tint = if (selected != null) successColor else cs.primary,
                    modifier = Modifier.size(22.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = selected?.let { "${it.displayName} (${formatBytes(it.sizeBytes)})" } ?: subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = if (selected != null) cs.onSurface else cs.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (matchNote != null) {
                val (noteText, isMatch) = matchNote
                Spacer(Modifier.height(4.dp))
                Text(
                    text = noteText,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = if (isMatch) successColor else shellKitErrorAccent(),
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = onPick,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = cs.primary,
                        contentColor = cs.onPrimary,
                    ),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (selected != null) "Change File" else "Select File", fontWeight = FontWeight.SemiBold)
                }
                if (secondaryLabel != null && onSecondary != null) {
                    OutlinedButton(onClick = onSecondary, shape = RoundedCornerShape(10.dp)) {
                        Icon(Icons.Rounded.Queue, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(secondaryLabel)
                    }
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
    forkRepo: String = "delusional-png/peanuts-native-stray",
    onForkRepoChange: (String) -> Unit = {},
    autoBuildTestApk: Boolean = true,
    onToggleAutoBuildTestApk: (Boolean) -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val shellkitUsedBytes = storage.totalCacheBytes + storage.totalExportedBytes
    val availablePoolBytes = (storage.freeDeviceBytes + shellkitUsedBytes).coerceAtLeast(1L)
    val usedRatio = (shellkitUsedBytes.toFloat() / availablePoolBytes.toFloat()).coerceIn(0f, 1f)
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
        if (!BuildConfig.PNK_ONLY) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = cs.surface),
                    border = BorderStroke(1.dp, cs.outline.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Terminal, contentDescription = null, tint = cs.primary, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "Termux Git Fork Repo",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSurface,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Used by one-click Push in Termux to push dm/games/<TID>/ to your fork without Ubuntu.",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = forkRepo,
                            onValueChange = onForkRepoChange,
                            singleLine = true,
                            label = { Text("owner/repo") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Auto-trigger Peanuts Test APK build",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cs.onSurface,
                                )
                                Text(
                                    "Runs build-test-apk.yml on apk-builder right after Termux pushes your branch.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = autoBuildTestApk,
                                onCheckedChange = onToggleAutoBuildTestApk,
                            )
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
                                color = cs.onSurfaceVariant,
                            )
                            Text(
                                text = formatBytes(storage.totalCacheBytes),
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.Bold,
                                color = cs.onSurface,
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
                                    containerColor = cs.primary,
                                    contentColor = cs.onPrimary,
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
                        color = cs.primary,
                        trackColor = cs.surfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "ShellKit used: ${formatBytes(shellkitUsedBytes)} of ${formatBytes(storage.freeDeviceBytes)} available  |  Exported profiles: ${formatBytes(storage.totalExportedBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )

                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Auto-clean cache after profile export",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = cs.onSurface,
                            )
                            Text(
                                text = "Deletes temp .nup, survey heads, and shader scratch once verified.",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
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
    val cs = MaterialTheme.colorScheme
    Card(
        colors = CardDefaults.cardColors(containerColor = cs.surface),
        border = BorderStroke(1.dp, cs.outline.copy(alpha = 0.5f)),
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
                    color = cs.onSurface,
                )
                Text(
                    text = "${usage.fileCount} files  |  ${if (usage.category.isTemporary) "Temporary cache" else "Kept on Clear Cache"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
            Text(
                text = formatBytes(usage.bytes),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (usage.bytes > 0L) cs.onSurface else cs.onSurfaceVariant,
            )
            Spacer(Modifier.width(8.dp))
            IconButton(
                onClick = onClear,
                enabled = usage.bytes > 0L,
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Clear ${usage.category.label}",
                    tint = if (usage.bytes > 0L) cs.error else cs.onSurfaceVariant.copy(alpha = 0.4f),
                )
            }
        }
    }
}

private fun formatReleaseNotes(raw: String): List<Pair<Boolean, String>> {
    if (raw.isBlank()) return emptyList()
    val result = mutableListOf<Pair<Boolean, String>>()
    raw.lineSequence().forEach { line ->
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return@forEach
        if (trimmed.startsWith("**Full Changelog**", ignoreCase = true) ||
            trimmed.startsWith("Full Changelog:", ignoreCase = true)
        ) {
            return@forEach
        }
        val isHeading = trimmed.startsWith("#")
        var cleaned = trimmed
            .replace(Regex("^#+\\s*"), "")
            .replace(Regex("^>\\s*"), "")
            .replace("**", "")
            .replace("__", "")
            .replace("`", "")
            .trim()
        if (!isHeading && (cleaned.startsWith("- ") || cleaned.startsWith("* "))) {
            cleaned = "• " + cleaned.drop(2).trim()
        }
        if (cleaned.isNotEmpty()) {
            result += Pair(isHeading, cleaned)
        }
    }
    return result
}
