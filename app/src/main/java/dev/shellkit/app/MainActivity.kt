package dev.shellkit.app

import android.Manifest
import android.app.ActivityManager
import android.app.PictureInPictureParams
import android.content.res.Configuration
import android.util.Rational
import android.app.ApplicationExitInfo
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import dev.shellkit.app.data.AppUpdateInfo
import dev.shellkit.app.data.AppUpdater
import dev.shellkit.app.data.BuildHistoryEntry
import dev.shellkit.app.data.BuildHistoryStore
import dev.shellkit.app.data.BuildLogger
import dev.shellkit.app.data.SavedBuildLog
import dev.shellkit.app.data.CacheCategory
import dev.shellkit.app.data.CacheTracker
import dev.shellkit.app.data.GameProfileRecipe
import dev.shellkit.app.data.KeyVault
import dev.shellkit.app.data.LogLevel
import dev.shellkit.app.data.PipelineCheckpoint
import dev.shellkit.app.data.PipelineCheckpointStore
import dev.shellkit.app.data.PlaytestLogAnalyzer
import dev.shellkit.app.data.PlaytestLogSummary
import dev.shellkit.app.data.PrewarmKeysInfo
import dev.shellkit.app.data.PrewarmKeysTool
import dev.shellkit.app.data.ProfileInspectReport
import dev.shellkit.app.data.ProfileInspector
import dev.shellkit.app.data.ShaderFormatPreflight
import dev.shellkit.app.data.TermuxHandoff
import dev.shellkit.app.data.UpstreamProfileClient
import dev.shellkit.app.data.UpstreamSearchResult
import dev.shellkit.app.data.PipelineRunState
import dev.shellkit.app.data.PipelineStepState
import dev.shellkit.app.data.ProfileRecipeManager
import dev.shellkit.app.data.StepId
import dev.shellkit.app.data.StepStatus
import dev.shellkit.app.data.SupportReporter
import dev.shellkit.app.data.SystemMonitor
import dev.shellkit.app.data.ToolPackInfo
import dev.shellkit.app.data.ToolPackManager
import dev.shellkit.app.data.UnsupportedReportInput
import dev.shellkit.app.data.formatBytes
import dev.shellkit.app.engine.ContainerSurveyData
import dev.shellkit.app.engine.DumpFormat
import dev.shellkit.app.engine.DumpInspector
import dev.shellkit.app.engine.IntegrityReport
import dev.shellkit.app.engine.NativeBridge
import dev.shellkit.app.engine.PnkBuildSpec
import dev.shellkit.app.engine.PnkInspectionReport
import dev.shellkit.app.engine.PnkInspector
import dev.shellkit.app.engine.PnkPacker
import dev.shellkit.app.engine.DiscoveredProfile
import dev.shellkit.app.engine.ExportedKitItem
import dev.shellkit.app.engine.KitExportOptions
import dev.shellkit.app.engine.KitExporter
import dev.shellkit.app.engine.KitFormat
import dev.shellkit.app.engine.KitFpsCapMode
import dev.shellkit.app.engine.KitVerifyReport
import dev.shellkit.app.engine.PythonBridge
import dev.shellkit.app.engine.ShaderExtractor
import dev.shellkit.app.engine.ShaderExtractResult
import dev.shellkit.app.engine.ShaderSplitProgressListener
import dev.shellkit.app.engine.SurveyResult
import dev.shellkit.app.engine.SwitchContainerReader
import dev.shellkit.app.engine.nsz.NszCodec
import dev.shellkit.app.engine.nsz.NszCompressionMode
import dev.shellkit.app.engine.nsz.NszContainerType
import dev.shellkit.app.engine.nsz.NszOperation
import dev.shellkit.app.engine.nsz.NszOptions
import dev.shellkit.app.engine.nsz.NszProgress
import dev.shellkit.app.engine.nsz.NszResult
import dev.shellkit.app.service.BuildForegroundService
import dev.shellkit.app.service.NotificationHelper
import dev.shellkit.app.ui.BatchQueueItem
import dev.shellkit.app.ui.CompressUiState
import dev.shellkit.app.ui.QueueItemStatus
import dev.shellkit.app.ui.SelectedDump
import dev.shellkit.app.ui.PipMonitorOverlay
import dev.shellkit.app.ui.ShellKitApp
import dev.shellkit.app.ui.theme.ShellKitTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.io.FileInputStream
import java.util.zip.ZipInputStream

class MainActivity : ComponentActivity() {

    private lateinit var keyVault: KeyVault
    private lateinit var cacheTracker: CacheTracker
    private lateinit var buildLogger: BuildLogger
    private lateinit var toolPackManager: ToolPackManager
    private lateinit var recipeManager: ProfileRecipeManager
    private lateinit var historyStore: BuildHistoryStore
    private lateinit var checkpointStore: PipelineCheckpointStore
    private lateinit var systemMonitor: SystemMonitor

    private var activeBuildJob: Job? = null
    private var liveMonitorJob: Job? = null
    private val activeBuildRunId = AtomicLong(0L)
    private val liveLogLock = Any()
    private val liveLogBuffer = ArrayDeque<String>(64)

    private var isInPipMode by mutableStateOf(false)
    private var pipAutoEnterEnabled by mutableStateOf(true)
    private val deviceSupportsPip: Boolean
        get() = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private var keyStatus by mutableStateOf(KeyVault(File("")).status())
    private var storageSnapshot by mutableStateOf(CacheTracker(File(""), File("")).scan())
    private var pipelineState by mutableStateOf(PipelineRunState(isPreviewMode = false))
    private var hasLogs by mutableStateOf(false)
    private var historyEntries by mutableStateOf<List<BuildHistoryEntry>>(emptyList())
    private var savedBuildLogs by mutableStateOf<List<SavedBuildLog>>(emptyList())
    private var pendingCheckpoint by mutableStateOf<PipelineCheckpoint?>(null)
    private var batchQueue by mutableStateOf<List<BatchQueueItem>>(emptyList())
    private var toolPacks by mutableStateOf<List<ToolPackInfo>>(emptyList())
    private var extractorStatus by mutableStateOf("Built-in Peanuts Native packer (88 modules)")
    private var unoodleStatus by mutableStateOf("Checking...")
    private var isUpdatingExtractor by mutableStateOf(false)
    private var recipes by mutableStateOf<List<GameProfileRecipe>>(emptyList())
    private var baseDump by mutableStateOf<SelectedDump?>(null)
    private var updateDump by mutableStateOf<SelectedDump?>(null)
    private var autoCleanCache by mutableStateOf(true)
    private var showTour by mutableStateOf(false)
    private var statusBanner by mutableStateOf<String?>(null)
    private var pnkInspection by mutableStateOf<PnkInspectionReport?>(null)

    private var verifiedDumpKey by mutableStateOf<String?>(null)
    private var cachedVerifiedReport: IntegrityReport? = null
    private var lastBuiltDumpKey by mutableStateOf<String?>(null)
    private var workerCount by mutableStateOf(2)
    private var selectedFpsCapMode by mutableStateOf(KitFpsCapMode.GAME_OWNED)
    private var verifyIntegrityBeforeExtract by mutableStateOf(true)
    private var autoBuildTestApk by mutableStateOf(true)
    private var upstreamGameTsv by mutableStateOf<String?>(null)
    private var upstreamGameTid by mutableStateOf<String?>(null)
    private var upstreamProfileStatus by mutableStateOf<String?>(null)
    private var forkRepo by mutableStateOf(TermuxHandoff.DEFAULT_FORK_REPO)
    private var upstreamQuery by mutableStateOf("")
    private var upstreamSearching by mutableStateOf(false)
    private var upstreamResult by mutableStateOf<UpstreamSearchResult?>(null)
    private var playtestLogSummary by mutableStateOf<PlaytestLogSummary?>(null)
    private var prewarmKeysInfo by mutableStateOf<PrewarmKeysInfo?>(null)
    private var profileInspectReport by mutableStateOf<ProfileInspectReport?>(null)
    private var discoveredProfiles by mutableStateOf<List<DiscoveredProfile>>(emptyList())
    private var exportedKits by mutableStateOf<List<ExportedKitItem>>(emptyList())
    private var kitExportBusy by mutableStateOf(false)
    private var lastKitResultMessage by mutableStateOf<String?>(null)
    private var kitVerifyReport by mutableStateOf<KitVerifyReport?>(null)
    private var availableUpdate by mutableStateOf<AppUpdateInfo?>(null)
    private var showUpdateDialog by mutableStateOf(false)
    private var updateBannerDismissed by mutableStateOf(false)
    private var isCheckingUpdate by mutableStateOf(false)
    private var updateDownloadProgress by mutableStateOf<Float?>(null)
    private var updateDownloadLabel by mutableStateOf<String?>(null)
    private var downloadedUpdateApk: File? = null
    private var lastUpdateCheckElapsedMs: Long = 0L

    private var compressState by mutableStateOf(CompressUiState())
    private var activeCompressJob: Job? = null
    private val compressCancelFlag = AtomicBoolean(false)

    private val prefs by lazy { getSharedPreferences("shellkit_prefs", Context.MODE_PRIVATE) }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* optional permission */ }

    private val pickKeysLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
            val result = keyVault.importKeys(text)
            keyStatus = keyVault.status()
            statusBanner = if (result.isReady) {
                "Imported prod.keys (${result.validKeyCount} keys verified)."
            } else {
                result.errorMessage ?: "Could not validate prod.keys."
            }
        }
    }

    private val pickBaseLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            persistReadGrant(uri)
            baseDump = resolveDump(uri)
            updateDump = null
            verifiedDumpKey = null
            cachedVerifiedReport = null
            lastBuiltDumpKey = null
            pipelineState = PipelineRunState(isPreviewMode = false)
            statusBanner = null
        }
    }

    private val pickUpdateLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            updateDump = resolveDump(uri)
            lastBuiltDumpKey = null
            statusBanner = null
        }
    }

    private val pickCompressFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            persistReadGrant(uri)
            val dump = resolveDump(uri)
            compressState = compressState.copy(
                selectedFile = dump,
                detectedFormat = NszContainerType.UNKNOWN,
                suggestedOutputName = "",
                progress = null,
                lastResult = null,
            )
            lifecycleScope.launch {
                val fmt = withContext(Dispatchers.IO) {
                    runCatching {
                        contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                            FileInputStream(pfd.fileDescriptor).channel.use { ch ->
                                NszCodec.detectFormat(ch, dump.displayName)
                            }
                        } ?: NszContainerType.UNKNOWN
                    }.getOrDefault(NszContainerType.UNKNOWN)
                }
                val outName = if (fmt != NszContainerType.UNKNOWN) {
                    NszCodec.suggestedOutputName(dump.displayName, fmt)
                } else {
                    ""
                }
                compressState = compressState.copy(
                    detectedFormat = fmt,
                    suggestedOutputName = outName,
                )
            }
        }
    }

    private val pickBatchQueueLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            val queued = uris.map { uri ->
                persistReadGrant(uri)
                BatchQueueItem(dump = resolveDump(uri), status = QueueItemStatus.QUEUED)
            }
            batchQueue = queued
            statusBanner = "Added ${queued.size} game(s) to Batch Queue. Tap Run Queue to start."
        }
    }

    private var pendingConvertPnkOptions: KitExportOptions = KitExportOptions()

    private val pickPnkForBuildKitLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val doc = DocumentFile.fromSingleUri(this, uri)
            val name = (doc?.name ?: "picked.pnk").replace(Regex("[^A-Za-z0-9._-]"), "_")
            val tmpDir = File(cacheDir, "pnk_convert_in").apply { mkdirs() }
            val tmpFile = File(tmpDir, "${System.currentTimeMillis()}_$name")
            lifecycleScope.launch {
                val copied = withContext(Dispatchers.IO) {
                    runCatching {
                        contentResolver.openInputStream(uri)?.use { input ->
                            tmpFile.outputStream().use { out -> input.copyTo(out) }
                        } ?: error("Could not read selected PNK file.")
                    }
                }
                copied.onSuccess {
                    convertPnkFileToBuildKit(tmpFile, pendingConvertPnkOptions, deleteSourceAfter = true)
                }.onFailure { err ->
                    tmpFile.delete()
                    lastKitResultMessage = "Failed to read PNK: ${err.message ?: err.javaClass.simpleName}"
                    statusBanner = lastKitResultMessage
                }
            }
        }
    }

    private val pickToolPackLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val doc = DocumentFile.fromSingleUri(this, uri)
            val name = doc?.name ?: "custom_reader.py"
            val result = contentResolver.openInputStream(uri)?.use { stream ->
                toolPackManager.importPack(name, stream)
            } ?: Result.failure(IllegalStateException("Could not open selected file."))
            toolPacks = toolPackManager.listPacks()
            extractorStatus = toolPackManager.upstreamExtractorStatus()
            lastBuiltDumpKey = null
            val msg = result.fold(
                onSuccess = { "Shader support added: ${it.name} (${formatBytes(it.sizeBytes)})" },
                onFailure = { it.message ?: "Failed to import shader fix." }
            )
            statusBanner = msg
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
    }

    private val pickRecipeLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val doc = DocumentFile.fromSingleUri(this, uri)
            val name = doc?.name ?: "custom_game.skrecipe"
            val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
            val result = recipeManager.importRecipe(name, text)
            recipes = recipeManager.listRecipes()
            lastBuiltDumpKey = null
            val msg = result.fold(
                onSuccess = { "Game profile added: ${it.name}" },
                onFailure = { it.message ?: "Failed to import game profile." }
            )
            statusBanner = msg
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
    }

    private val pickPnkInspectLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val doc = DocumentFile.fromSingleUri(this, uri)
            val name = doc?.name ?: (uri.lastPathSegment ?: "selected.pnk")
            lifecycleScope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        contentResolver.openInputStream(uri)?.use { stream ->
                            PnkInspector.inspect(name, stream)
                        } ?: throw IllegalStateException("Could not open selected PNK file.")
                    }
                }
                res.fold(
                    onSuccess = { report -> pnkInspection = report },
                    onFailure = { err -> statusBanner = "Could not inspect $name: ${err.message ?: "invalid archive"}" }
                )
            }
        }
    }

    private val pickPlaytestLogLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                val doc = DocumentFile.fromSingleUri(this@MainActivity, uri)
                val name = doc?.name ?: "playtest.log"
                val summary = withContext(Dispatchers.IO) {
                    runCatching {
                        contentResolver.openInputStream(uri)?.use { input ->
                            PlaytestLogAnalyzer.analyze(name, input)
                        }
                    }.getOrNull()
                }
                if (summary != null) {
                    playtestLogSummary = summary
                    statusBanner = "Analyzed $name (${summary.frames} frames, median ${"%.1f".format(summary.medianFps)} fps)."
                } else {
                    statusBanner = "Could not read playtest log: $name"
                }
            }
        }
    }

    private val pickPrewarmKeysLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                val doc = DocumentFile.fromSingleUri(this@MainActivity, uri)
                val name = doc?.name ?: "run.keys"
                val outDir = cacheTracker.dirFor(CacheCategory.EXPORTED_PNK)
                val info = withContext(Dispatchers.IO) {
                    runCatching {
                        contentResolver.openInputStream(uri)?.use { input ->
                            PrewarmKeysTool.inspectAndZip(name, input, outDir)
                        }
                    }.getOrNull()
                }
                if (info != null) {
                    prewarmKeysInfo = info
                    statusBanner = if (info.valid) "Valid ${info.magic}: ${info.keyCount} pipeline keys zipped." else "Invalid prewarm .keys file (${info.magic})."
                } else {
                    statusBanner = "Could not read .keys file: $name"
                }
            }
        }
    }

    private val pickProfileZipLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                val doc = DocumentFile.fromSingleUri(this@MainActivity, uri)
                val name = doc?.name ?: "profile.zip"
                val report = withContext(Dispatchers.IO) {
                    runCatching {
                        contentResolver.openInputStream(uri)?.use { input ->
                            ProfileInspector.inspect(name, input)
                        }
                    }.getOrNull()
                }
                if (report != null) {
                    profileInspectReport = report
                    statusBanner = report.summary
                } else {
                    statusBanner = "Could not inspect profile zip: $name"
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val pyReady = PythonBridge.ensureStarted(this)
        unoodleStatus = if (pyReady) PythonBridge.unoodleLabel(this) else "python-unavailable" 

        keyVault = KeyVault(File(filesDir, "vault"))
        cacheTracker = CacheTracker(
            cacheRoot = File(filesDir, "shellkit_work"),
            filesRoot = File(filesDir, "shellkit_store"),
            freeSpaceProvider = {
                val stat = StatFs(filesDir.absolutePath)
                stat.availableBytes to stat.totalBytes
            }
        )
        buildLogger = BuildLogger(cacheTracker.dirFor(CacheCategory.BUILD_LOGS))
        installCrashHandler()
        checkPreviousCrashAndExitReasons()
        toolPackManager = ToolPackManager(
            packsDir = File(filesDir, "shellkit_store/tool_packs"),
            loadEnabledIds = { prefs.getStringSet("enabled_tool_packs", emptySet()) ?: emptySet() },
            saveEnabledIds = { set -> prefs.edit().putStringSet("enabled_tool_packs", set).apply() },
        )
        // Auto-disable older imported shader fixes once when upgrading to a newer ShellKit built-in packer
        val currentPackerRevision = 17
        val prevPackerRevision = prefs.getInt("last_packer_revision", 0)
        if (prevPackerRevision in 1 until currentPackerRevision) {
            val activeOld = toolPackManager.activePacks()
            if (activeOld.isNotEmpty()) {
                activeOld.forEach { toolPackManager.setEnabled(it.id, false) }
                val note = "ShellKit updated — disabled ${activeOld.size} older shader fix(es) now built-in. Re-enable anytime on Shaders."
                statusBanner = note
            }
        }
        if (prevPackerRevision != currentPackerRevision) {
            prefs.edit().putInt("last_packer_revision", currentPackerRevision).apply()
        }
        recipeManager = ProfileRecipeManager(File(filesDir, "shellkit_store/recipes"))
        historyStore = BuildHistoryStore(File(filesDir, "shellkit_store/build_history.tsv"))
        checkpointStore = PipelineCheckpointStore(File(filesDir, "shellkit_store/pipeline_checkpoint.properties"))

        systemMonitor = SystemMonitor(this)
        autoCleanCache = prefs.getBoolean("auto_clean_cache", true)
        pipAutoEnterEnabled = prefs.getBoolean("pip_monitor_enabled", true)
        workerCount = prefs.getInt("worker_count", 2).coerceIn(1, 4)
        verifyIntegrityBeforeExtract = prefs.getBoolean("verify_integrity_before_extract", true)
        autoBuildTestApk = prefs.getBoolean("auto_build_test_apk", true)
        forkRepo = prefs.getString("fork_repo", TermuxHandoff.DEFAULT_FORK_REPO)?.trim().orEmpty().ifEmpty { TermuxHandoff.DEFAULT_FORK_REPO }
        showTour = !prefs.getBoolean("tour_completed", false)
        keyStatus = keyVault.status()
        storageSnapshot = cacheTracker.scan()
        toolPacks = toolPackManager.listPacks()
        extractorStatus = toolPackManager.upstreamExtractorStatus()
        recipes = recipeManager.listRecipes()
        historyEntries = historyStore.listEntries()
        refreshSavedLogs()
        refreshKitsState()
        pendingCheckpoint = checkpointStore.load()

        requestNotificationPermissionIfNeeded()
        checkForAppUpdate(manual = false)

        setContent {
            ShellKitTheme {
                if (isInPipMode) {
                    PipMonitorOverlay(state = pipelineState)
                } else {
                ShellKitApp(
                    keyStatus = keyStatus,
                    storage = storageSnapshot,
                    pipeline = pipelineState,
                    hasLogs = hasLogs,
                    historyEntries = historyEntries,
                    pendingCheckpoint = pendingCheckpoint,
                    batchQueue = batchQueue,
                    toolPacks = toolPacks,
                    recipes = recipes,
                    baseDump = baseDump,
                    updateDump = updateDump,
                    isBaseAlreadyVerified = baseDump != null && verifiedDumpKey == dumpFingerprint(baseDump!!),
                    autoCleanCache = autoCleanCache,
                    showTour = showTour,
                    statusBanner = statusBanner,
                    onFinishTour = {
                        showTour = false
                        prefs.edit().putBoolean("tour_completed", true).apply()
                    },
                    onReplayTour = { showTour = true },
                    onToggleAutoClean = { enabled ->
                        autoCleanCache = enabled
                        prefs.edit().putBoolean("auto_clean_cache", enabled).apply()
                    },
                    onPickKeys = { pickKeysLauncher.launch(arrayOf("*/*")) },
                    onPickBaseDump = { pickBaseLauncher.launch(arrayOf("*/*")) },
                    onPickUpdateDump = { pickUpdateLauncher.launch(arrayOf("*/*")) },
                    onClearUpdateDump = {
                        updateDump = null
                        lastBuiltDumpKey = null
                    },
                    onPickBatchQueue = { pickBatchQueueLauncher.launch(arrayOf("*/*")) },
                    onRunBatchQueue = { runBatchQueue() },
                    onClearBatchQueue = {
                        batchQueue = emptyList()
                        statusBanner = "Cleared batch queue."
                    },
                    onRefreshStorage = { storageSnapshot = cacheTracker.scan() },
                    onClearCategory = { category ->
                        val freed = cacheTracker.clearCategory(category)
                        storageSnapshot = cacheTracker.scan()
                        statusBanner = "Cleared ${category.label} (${formatBytes(freed)} freed)."
                    },
                    onClearAllCache = {
                        val freed = cacheTracker.clearAllCache()
                        storageSnapshot = cacheTracker.scan()
                        statusBanner = "Cleared temporary cache (${formatBytes(freed)} freed)."
                    },
                    onStartPipeline = {
                        val dump = baseDump ?: return@ShellKitApp
                        activeBuildJob = lifecycleScope.launch {
                            executeSingleBuild(dump, verifyOnly = false, resumeFrom = null, suppressNotification = false)
                        }
                    },
                    onVerifyDumpOnly = {
                        val dump = baseDump ?: return@ShellKitApp
                        activeBuildJob = lifecycleScope.launch {
                            executeSingleBuild(dump, verifyOnly = true, resumeFrom = null, suppressNotification = true)
                        }
                    },
                    onStopPipeline = { stopActiveBuild() },
                    onResumeCheckpoint = { resumeInterruptedBuild() },
                    onDiscardCheckpoint = {
                        checkpointStore.clear()
                        pendingCheckpoint = null
                        if (!pipelineState.isRunning) {
                            pipelineState = PipelineRunState(isPreviewMode = pipelineState.isPreviewMode)
                        }
                        statusBanner = "Discarded saved build checkpoint."
                    },
                    onImportToolPack = { pickToolPackLauncher.launch(arrayOf("*/*")) },
                    onImportRecipe = { pickRecipeLauncher.launch(arrayOf("*/*")) },
                    onToggleToolPack = { id, enabled ->
                        toolPackManager.setEnabled(id, enabled)
                        toolPacks = toolPackManager.listPacks()
                        lastBuiltDumpKey = null
                    },
                    onDeleteToolPack = { id ->
                        toolPackManager.deletePack(id)
                        toolPacks = toolPackManager.listPacks()
                        lastBuiltDumpKey = null
                        statusBanner = "Removed tool pack: $id"
                    },
                    onDeleteRecipe = { id ->
                        recipeManager.deleteCustomRecipe(id)
                        recipes = recipeManager.listRecipes()
                        lastBuiltDumpKey = null
                        statusBanner = "Removed game recipe: $id"
                    },
                    extractorStatus = extractorStatus,
                    unoodleStatus = unoodleStatus,
                    isUpdatingExtractor = isUpdatingExtractor,
                    onUpdateExtractorFromGithub = { repo, branch ->
                        if (!isUpdatingExtractor) {
                            isUpdatingExtractor = true
                            statusBanner = "Updating shader extractor from $repo@$branch..."
                            appendLog(LogLevel.INFO, "tools", "Downloading extractor update from $repo@$branch")
                            lifecycleScope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    toolPackManager.updateExtractorFromGithub(repo, branch) { msg ->
                                        runOnUiThread { statusBanner = msg }
                                    }
                                }
                                isUpdatingExtractor = false
                                toolPacks = toolPackManager.listPacks()
                                extractorStatus = toolPackManager.upstreamExtractorStatus()
                                storageSnapshot = cacheTracker.scan()
                                if (res.isSuccess) {
                                    val info = res.getOrThrow()
                                    val okMsg = "Updated extractor (${info.entryCount} files from $repo@$branch)."
                                    statusBanner = okMsg
                                    appendLog(LogLevel.INFO, "tools", okMsg)
                                } else {
                                    val err = res.exceptionOrNull()?.message ?: "GitHub update failed."
                                    statusBanner = "Extractor update failed: $err"
                                    appendLog(LogLevel.ERROR, "tools", "Extractor update failed: $err")
                                }
                            }
                        }
                    },
                    onResetToolPacks = {
                        val removed = toolPackManager.resetToBuiltIn()
                        toolPacks = toolPackManager.listPacks()
                        lastBuiltDumpKey = null
                        statusBanner = "Reset to built-in tools ($removed custom pack(s) removed)."
                    },
                    onCopyLogs = { copyToClipboard("ShellKit Logs", buildLogger.exportText()) },
                    onSaveLogs = { saveLogToDownloads(defaultLogFileName(), buildLogger.exportText()) },
                    onShareLogs = { shareLogAsTxtFile("ShellKit Build Log", defaultLogFileName(), buildLogger.exportText()) },
                    onRequestSupport = { report ->
                        val url = SupportReporter.buildIssueUrl(report)
                        runCatching {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        }.onFailure {
                            copyToClipboard("ShellKit Support URL", url)
                            statusBanner = "No browser found — copied support link to clipboard."
                        }
                    },
                    onCopyReport = { report ->
                        copyToClipboard("ShellKit Support Report", SupportReporter.buildSanitizedBody(report))
                    },
                    onShareCompletedPnk = { fileName -> shareExportedPnk(fileName) },
                    onSaveCompletedPnk = { tid -> exportAndSavePnkByTitleId(tid, shareAfter = true) },
                    onOpenInPeanutsNative = { fileName -> openInPeanutsNative(fileName) },
                    onReportGameIssue = { openGameIssueReport() },
                    onCopyIssueTemplate = { copyGameIssueTemplate() },
                    pnkInspection = pnkInspection,
                    onInspectPnk = { pickPnkInspectLauncher.launch(arrayOf("*/*")) },
                    onDismissPnkInspection = { pnkInspection = null },
                    onDeleteHistoryEntry = { entry -> deleteHistoryEntry(entry) },
                    workerCount = workerCount,
                    onSelectWorkerCount = { j ->
                        workerCount = j.coerceIn(1, 4)
                        prefs.edit().putInt("worker_count", workerCount).apply()
                        statusBanner = "Extraction speed set to J=$workerCount workers."
                    },
                    fpsCapMode = selectedFpsCapMode,
                    onSelectFpsCapMode = { mode ->
                        selectedFpsCapMode = mode
                    },
                    upstreamProfileStatus = upstreamProfileStatus,
                    onClearUpstreamProfile = {
                        upstreamGameTsv = null
                        upstreamGameTid = null
                        upstreamProfileStatus = null
                    },
                    forkRepo = forkRepo,
                    onForkRepoChange = { repo ->
                        forkRepo = repo
                        prefs.edit().putString("fork_repo", repo.trim()).apply()
                    },
                    onPushInTermux = { tid, exportDir -> pushProfileInTermux(tid, exportDir) },
                    onPushHistoryInTermux = { entry ->
                        val flatDir = resolvePublicProfileDir(entry.titleId)
                        pushProfileInTermux(entry.titleId, flatDir.absolutePath)
                    },
                    upstreamQuery = upstreamQuery,
                    upstreamSearching = upstreamSearching,
                    upstreamResult = upstreamResult,
                    onUpstreamQueryChange = { upstreamQuery = it },
                    onSearchUpstream = { onlyUnreleased ->
                        if (!upstreamSearching) {
                            upstreamSearching = true
                            val q = upstreamQuery
                            lifecycleScope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    UpstreamProfileClient.searchGamesAndPrs(q, onlyUnreleased)
                                }
                                upstreamResult = res
                                upstreamSearching = false
                                if (res.error != null) {
                                    statusBanner = "Upstream search failed: ${res.error}"
                                }
                            }
                        }
                    },
                    onLoadUpstreamProfile = { tid ->
                        lifecycleScope.launch {
                            statusBanner = "Fetching upstream game.tsv for $tid..."
                            val tsv = withContext(Dispatchers.IO) {
                                UpstreamProfileClient.fetchExistingGameTsv(tid)
                            }
                            if (tsv != null) {
                                upstreamGameTsv = tsv
                                upstreamGameTid = tid.uppercase()
                                upstreamProfileStatus = "Loaded upstream game.tsv for ${tid.uppercase()} — will preserve upstream flags on next extraction."
                                statusBanner = "Loaded upstream profile for ${tid.uppercase()}."
                            } else {
                                statusBanner = "No upstream game.tsv found for ${tid.uppercase()} on dev branch."
                            }
                        }
                    },
                    onOpenUrl = { url ->
                        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                    },
                    playtestLogSummary = playtestLogSummary,
                    onPickPlaytestLog = { pickPlaytestLogLauncher.launch(arrayOf("*/*")) },
                    onCopyPrSummary = { md ->
                        copyToClipboard("Peanuts Native PR Summary", md)
                        statusBanner = "Copied ## Checked PR summary to clipboard."
                    },
                    prewarmKeysInfo = prewarmKeysInfo,
                    onPickPrewarmKeys = { pickPrewarmKeysLauncher.launch(arrayOf("*/*")) },
                    onShareZippedKeys = {
                        val zipFile = prewarmKeysInfo?.zippedFile
                        if (zipFile != null) {
                            shareExportedFile(zipFile, "Share Prewarm Keys (.zip)")
                        }
                    },
                    profileInspectReport = profileInspectReport,
                    onPickProfileZip = { pickProfileZipLauncher.launch(arrayOf("*/*")) },
                    onCopyAiFixPrompt = { copyAiFixPrompt() },
                    canUsePip = deviceSupportsPip,
                    pipAutoEnterEnabled = pipAutoEnterEnabled,
                    onTogglePipAutoEnter = { enabled ->
                        pipAutoEnterEnabled = enabled
                        prefs.edit().putBoolean("pip_monitor_enabled", enabled).apply()
                        syncPipParams(pipelineState.isRunning)
                    },
                    onEnterPip = { enterPipMonitor() },
                    verifyIntegrityBeforeExtract = verifyIntegrityBeforeExtract,
                    onToggleVerifyIntegrity = { enabled ->
                        verifyIntegrityBeforeExtract = enabled
                        prefs.edit().putBoolean("verify_integrity_before_extract", enabled).apply()
                    },
                    autoBuildTestApk = autoBuildTestApk,
                    onToggleAutoBuildTestApk = { enabled ->
                        autoBuildTestApk = enabled
                        prefs.edit().putBoolean("auto_build_test_apk", enabled).apply()
                    },
                    savedBuildLogs = savedBuildLogs,
                    onCopySavedLog = { fileName ->
                        val text = buildLogger.readSavedLog(fileName)
                        if (text.isBlank()) {
                            statusBanner = "Saved log is empty: $fileName"
                        } else {
                            copyToClipboard(fileName, text)
                        }
                    },
                    onShareSavedLog = { fileName ->
                        val text = buildLogger.readSavedLog(fileName)
                        if (text.isBlank()) {
                            statusBanner = "Saved log is empty: $fileName"
                        } else {
                            shareLogAsTxtFile("ShellKit Log ($fileName)", fileName, text)
                        }
                    },
                    onDeleteSavedLog = { fileName ->
                        val ok = buildLogger.deleteSavedLog(fileName)
                        refreshSavedLogs()
                        storageSnapshot = cacheTracker.scan()
                        statusBanner = if (ok) "Deleted log $fileName." else "Could not delete $fileName."
                    },
                    onDeleteAllSavedLogs = {
                        val count = buildLogger.deleteAllSavedLogs()
                        refreshSavedLogs()
                        storageSnapshot = cacheTracker.scan()
                        statusBanner = "Deleted $count saved build log(s)."
                    },
                    discoveredProfiles = discoveredProfiles,
                    exportedKits = exportedKits,
                    kitExportBusy = kitExportBusy,
                    lastKitResultMessage = lastKitResultMessage,
                    kitVerifyReport = kitVerifyReport,
                    onRefreshKits = { refreshKitsState() },
                    onExportBuildKit = { prof, opts -> exportKitFromProfile(prof, opts, KitFormat.BUILD_KIT) },
                    onExportPnkKit = { prof, opts -> exportKitFromProfile(prof, opts, KitFormat.PNK_V1) },
                    onExportBothKits = { prof, opts -> exportBothKitsFromProfile(prof, opts) },
                    onConvertPnkFileToBuildKit = { opts ->
                        pendingConvertPnkOptions = opts
                        pickPnkForBuildKitLauncher.launch(arrayOf("*/*"))
                    },
                    onConvertExportedPnkToBuildKit = { item, opts ->
                        convertPnkFileToBuildKit(item.file, opts, deleteSourceAfter = false)
                    },
                    onVerifyKit = { item -> verifyExportedKit(item) },
                    onShareKit = { item ->
                        shareExportedFile(item.file, "Share ${item.format.label}")
                    },
                    onDeleteKit = { item -> deleteExportedKit(item) },
                    onDismissKitVerifyReport = { kitVerifyReport = null },
                    availableUpdate = availableUpdate,
                    showUpdateBanner = availableUpdate != null && !updateBannerDismissed,
                    showUpdateDialog = showUpdateDialog,
                    isCheckingUpdate = isCheckingUpdate,
                    updateDownloadProgress = updateDownloadProgress,
                    updateDownloadLabel = updateDownloadLabel,
                    onCheckForUpdate = { checkForAppUpdate(manual = true) },
                    onOpenUpdateDialog = {
                        if (availableUpdate != null && !isExtractionOrBuildBusy()) {
                            showUpdateDialog = true
                            // Silently refresh in background so the dialog always shows the newest release.
                            checkForAppUpdate(manual = false)
                        } else if (isExtractionOrBuildBusy()) {
                            statusBanner = "Finish or pause the active extraction/build before updating ShellKit."
                        }
                    },
                    onDismissUpdateBanner = { dismissUpdateBannerForCurrentVersion() },
                    onDownloadAndInstallUpdate = { downloadAndInstallAppUpdate() },
                    onDismissUpdateDialog = { showUpdateDialog = false },
                    compressState = compressState,
                    onPickCompressFile = { pickCompressFileLauncher.launch(arrayOf("*/*")) },
                    onClearCompressFile = {
                        if (!compressState.isRunning) {
                            compressState = CompressUiState(options = compressState.options)
                        }
                    },
                    onSelectCompressMode = { mode ->
                        compressState = compressState.copy(options = compressState.options.copy(mode = mode))
                    },
                    onCompressLevelChange = { lvl ->
                        compressState = compressState.copy(options = compressState.options.copy(zstdLevel = lvl))
                    },
                    onToggleCompressVerify = { enabled ->
                        compressState = compressState.copy(options = compressState.options.copy(verifyOutput = enabled))
                    },
                    onStartCompress = { startCompressJob() },
                    onCancelCompress = { cancelCompressJob() },
                    onShareCompressedOutput = { path ->
                        val uriStr = compressState.lastResult?.outputUri
                        if (!uriStr.isNullOrBlank()) {
                            runCatching {
                                val uri = Uri.parse(uriStr)
                                val intent = Intent(Intent.ACTION_SEND).apply {
                                    type = "application/octet-stream"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                startActivity(Intent.createChooser(intent, "Share ${File(path).name}"))
                            }.onFailure { err ->
                                statusBanner = "Could not share output: ${err.message ?: err.javaClass.simpleName}"
                            }
                        } else {
                            val f = File(path)
                            if (f.isFile) {
                                shareExportedFile(f, "Share ${f.name}", mimeType = "application/octet-stream")
                            } else {
                                statusBanner = "Output file not found at $path"
                            }
                        }
                    },
                )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val elapsed = android.os.SystemClock.elapsedRealtime() - lastUpdateCheckElapsedMs
        if (lastUpdateCheckElapsedMs > 0L && elapsed >= 15L * 60L * 1000L && !isExtractionOrBuildBusy()) {
            checkForAppUpdate(manual = false)
        }
    }

    private fun isExtractionOrBuildBusy(): Boolean = pipelineState.isRunning || kitExportBusy || compressState.isRunning

    private fun resolveCompressedOutputDir(): File {
        val publicDownloads = runCatching {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        }.getOrNull()
        val candidate = if (publicDownloads != null) {
            File(publicDownloads, "ShellKit_Compressed")
        } else {
            File(filesDir, "compressed")
        }
        return if (runCatching { candidate.mkdirs(); candidate.canWrite() }.getOrDefault(false)) {
            candidate
        } else {
            File(filesDir, "compressed").apply { mkdirs() }
        }
    }

    private fun publishCompressedToPublicDownloads(
        sourceFile: File,
        displayName: String,
        onCopyProgress: (Long) -> Unit,
    ): Pair<String, Uri>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val relPath = "${Environment.DIRECTORY_DOWNLOADS}/ShellKit_Compressed"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = runCatching {
            contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        }.getOrNull() ?: return null

        return try {
            val buf = ByteArray(4 * 1024 * 1024)
            var copied = 0L
            contentResolver.openOutputStream(uri, "w")?.use { out ->
                FileInputStream(sourceFile).use { inp ->
                    while (true) {
                        if (compressCancelFlag.get()) {
                            throw java.util.concurrent.CancellationException("Cancelled while saving to Downloads")
                        }
                        val n = inp.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        copied += n
                        onCopyProgress(copied)
                    }
                }
                out.flush()
            } ?: error("Could not open MediaStore Downloads output stream.")

            val doneValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            contentResolver.update(uri, doneValues, null, null)

            val actualName = runCatching {
                contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull().orEmpty().ifBlank { displayName }

            runCatching { sourceFile.delete() }
            "Downloads/ShellKit_Compressed/$actualName" to uri
        } catch (e: Throwable) {
            runCatching { contentResolver.delete(uri, null, null) }
            buildLogger.log(LogLevel.WARN, "NSZ", "Could not publish to public Downloads/ShellKit_Compressed: ${e.message ?: e.javaClass.simpleName}")
            null
        }
    }

    private fun startCompressJob() {
        val selected = compressState.selectedFile ?: return
        val fmt = compressState.detectedFormat
        if (fmt == NszContainerType.UNKNOWN || compressState.isRunning) return

        val options = compressState.options
        val opTag = if (fmt.isCompressed) "decompress-${fmt.extension}" else "compress-${fmt.extension}"
        buildLogger.startNewRun(opTag)
        buildLogger.log(LogLevel.INFO, "NSZ", "=== ShellKit ${BuildConfig.VERSION_NAME} Switch Compressor ===")
        buildLogger.log(LogLevel.INFO, "NSZ", "Input: ${selected.displayName} (${formatBytes(selected.sizeBytes)}, format=${fmt.label})")

        compressCancelFlag.set(false)
        compressState = compressState.copy(isRunning = true, progress = null, lastResult = null)
        val opTitle = if (fmt.isCompressed) "Decompressing ${selected.displayName}" else "Compressing ${selected.displayName}"
        BuildForegroundService.updateProgress(this, opTitle, "Starting...", 0, 100)

        activeCompressJob = lifecycleScope.launch {
            val result: NszResult = withContext(Dispatchers.IO) {
                try {
                    val internalStagingDir = File(filesDir, "compressed")
                    val outDir = resolveCompressedOutputDir()
                    val isDirectPublicDir = outDir.absolutePath != internalStagingDir.absolutePath
                    val outName = compressState.suggestedOutputName.ifBlank {
                        NszCodec.suggestedOutputName(selected.displayName, fmt)
                    }
                    val outFile = File(outDir, outName)
                    val freeSpace = runCatching { StatFs(outDir.absolutePath).availableBytes }.getOrDefault(-1L)
                    buildLogger.log(LogLevel.INFO, "NSZ", "Output: ${outFile.absolutePath} (free=${if (freeSpace >= 0) formatBytes(freeSpace) else "unknown"})")

                    val keys = if (!fmt.isCompressed) keyVault.loadKeyMap() else emptyMap()
                    var lastUiMs = 0L
                    var lastNotifMs = 0L

                    val rawResult = contentResolver.openFileDescriptor(selected.uri, "r")?.use { pfd ->
                        FileInputStream(pfd.fileDescriptor).channel.use { ch ->
                            NszCodec.convertAuto(
                                inputChannel = ch,
                                inputFileName = selected.displayName,
                                outputFile = outFile,
                                keys = keys,
                                options = options,
                                cancelFlag = compressCancelFlag,
                                onProgress = { progress ->
                                    val now = System.currentTimeMillis()
                                    if (now - lastUiMs >= 150L || progress.fraction >= 0.999f) {
                                        lastUiMs = now
                                        runOnUiThread {
                                            compressState = compressState.copy(progress = progress)
                                        }
                                    }
                                    if (now - lastNotifMs >= 1000L) {
                                        lastNotifMs = now
                                        val pct = (progress.fraction * 100f).toInt().coerceIn(0, 100)
                                        val speedTxt = if (progress.speedBytesPerSec > 0L) " · ${formatBytes(progress.speedBytesPerSec)}/s" else ""
                                        BuildForegroundService.updateProgress(
                                            this@MainActivity,
                                            opTitle,
                                            "${progress.phase} ($pct%)$speedTxt",
                                            pct,
                                            100,
                                        )
                                    }
                                },
                                onLog = { msg -> buildLogger.log(LogLevel.INFO, "NSZ", msg) },
                            )
                        }
                    } ?: NszResult(
                        success = false,
                        operation = if (fmt.isCompressed) NszOperation.DECOMPRESS else NszOperation.COMPRESS,
                        inputFormat = fmt,
                        outputFormat = fmt.targetFormat,
                        inputBytes = selected.sizeBytes,
                        error = "Could not open selected file descriptor.",
                    )

                    if (rawResult.success && !rawResult.outputPath.isNullOrBlank()) {
                        val writtenFile = File(rawResult.outputPath)
                        if (isDirectPublicDir) {
                            runCatching {
                                MediaScannerConnection.scanFile(
                                    this@MainActivity,
                                    arrayOf(writtenFile.absolutePath),
                                    arrayOf("application/octet-stream"),
                                    null,
                                )
                            }
                            rawResult
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && writtenFile.isFile) {
                            val totalOut = writtenFile.length().coerceAtLeast(1L)
                            val copyStartMs = System.currentTimeMillis()
                            var lastCopyUiMs = 0L
                            runOnUiThread {
                                compressState = compressState.copy(
                                    progress = NszProgress(
                                        phase = "Saving to Downloads",
                                        currentEntry = outName,
                                        bytesProcessed = 0L,
                                        totalBytes = totalOut,
                                        outputBytesWritten = 0L,
                                    ),
                                )
                            }
                            BuildForegroundService.updateProgress(
                                this@MainActivity,
                                opTitle,
                                "Saving to Downloads/ShellKit_Compressed...",
                                99,
                                100,
                            )
                            val published = publishCompressedToPublicDownloads(writtenFile, outName) { copied ->
                                val now = System.currentTimeMillis()
                                if (now - lastCopyUiMs >= 150L || copied >= totalOut) {
                                    lastCopyUiMs = now
                                    val elapsed = (now - copyStartMs).coerceAtLeast(1L)
                                    val bps = (copied * 1000L) / elapsed
                                    runOnUiThread {
                                        compressState = compressState.copy(
                                            progress = NszProgress(
                                                phase = "Saving to Downloads",
                                                currentEntry = outName,
                                                bytesProcessed = copied,
                                                totalBytes = totalOut,
                                                outputBytesWritten = copied,
                                                speedBytesPerSec = bps,
                                            ),
                                        )
                                    }
                                }
                            }
                            if (published != null) {
                                val (publicLabel, publicUri) = published
                                buildLogger.log(LogLevel.INFO, "NSZ", "Published to public Downloads: $publicLabel")
                                rawResult.copy(
                                    outputPath = publicLabel,
                                    outputUri = publicUri.toString(),
                                )
                            } else {
                                rawResult
                            }
                        } else {
                            rawResult
                        }
                    } else {
                        rawResult
                    }
                } catch (e: Throwable) {
                    buildLogger.log(LogLevel.ERROR, "NSZ", "Unexpected error: ${e.message ?: e.javaClass.simpleName}")
                    NszResult(
                        success = false,
                        operation = if (fmt.isCompressed) NszOperation.DECOMPRESS else NszOperation.COMPRESS,
                        inputFormat = fmt,
                        outputFormat = fmt.targetFormat,
                        inputBytes = selected.sizeBytes,
                        error = e.message ?: e.javaClass.simpleName,
                    )
                }
            }

            BuildForegroundService.stop(this@MainActivity)
            refreshSavedLogs()
            compressState = compressState.copy(
                isRunning = false,
                progress = null,
                lastResult = result,
            )
            statusBanner = if (result.success) {
                "${result.operation.label} complete: ${File(result.outputPath ?: "").name}"
            } else {
                result.error
            }
        }
    }

    private fun cancelCompressJob() {
        compressCancelFlag.set(true)
        buildLogger.log(LogLevel.WARN, "NSZ", "Cancellation requested by user.")
    }

    private fun checkForAppUpdate(manual: Boolean) {
        if (isCheckingUpdate) return
        if (isExtractionOrBuildBusy()) {
            if (manual) {
                statusBanner = "Finish or pause the active extraction/build before updating ShellKit."
            }
            return
        }
        isCheckingUpdate = true
        if (manual) statusBanner = "Checking GitHub for updates..."
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                AppUpdater.checkForUpdate(BuildConfig.VERSION_NAME)
            }
            isCheckingUpdate = false
            lastUpdateCheckElapsedMs = android.os.SystemClock.elapsedRealtime()
            res.fold(
                onSuccess = { info ->
                    if (info != null) {
                        if (downloadedUpdateApk?.name != info.assetName) {
                            downloadedUpdateApk = null
                        }
                        availableUpdate = info
                        if (manual) {
                            prefs.edit().remove("dismissed_update_banner_tag").apply()
                            updateBannerDismissed = false
                            if (!isExtractionOrBuildBusy()) {
                                showUpdateDialog = true
                                statusBanner = "Update v${info.displayVersion} is available."
                            }
                        } else {
                            // Never pop up a dialog automatically; show a quiet banner instead.
                            updateBannerDismissed =
                                prefs.getString("dismissed_update_banner_tag", null) == info.tagName
                        }
                    } else {
                        availableUpdate = null
                        downloadedUpdateApk = null
                        updateBannerDismissed = false
                        if (manual) {
                            statusBanner = "You're on the latest version (v${BuildConfig.VERSION_NAME})."
                        }
                    }
                },
                onFailure = { err ->
                    if (manual) {
                        statusBanner = "Update check failed: ${err.message ?: "network error"}"
                    }
                },
            )
        }
    }

    private fun dismissUpdateBannerForCurrentVersion() {
        val info = availableUpdate ?: return
        prefs.edit().putString("dismissed_update_banner_tag", info.tagName).apply()
        updateBannerDismissed = true
    }

    private fun downloadAndInstallAppUpdate() {
        val info = availableUpdate ?: return
        if (updateDownloadProgress != null) return
        if (isExtractionOrBuildBusy()) {
            showUpdateDialog = false
            statusBanner = "Finish or pause the active extraction/build before installing the update."
            return
        }
        val safeAssetName = runCatching { AppUpdater.sanitizeApkAssetName(info.assetName) }.getOrNull()
        val existing = downloadedUpdateApk ?: safeAssetName?.let { File(File(cacheDir, "app_updates"), it) }
        val sizeMatches = info.assetSizeBytes <= 0L || (existing != null && existing.length() == info.assetSizeBytes)
        if (existing != null && safeAssetName != null && existing.exists() && existing.name == safeAssetName && existing.length() > 1024L && sizeMatches) {
            downloadedUpdateApk = existing
            val launched = AppUpdater.launchApkInstaller(this, existing)
            if (!launched) {
                statusBanner = "Allow 'Install unknown apps' for ShellKit, then tap Download & Install again."
            }
            return
        }
        updateDownloadProgress = 0f
        updateDownloadLabel = "Starting download..."
        lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                AppUpdater.downloadUpdateApk(this@MainActivity, info) { done, total ->
                    val pct = if (total > 0L) (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                    val label = if (total > 0L) {
                        "Downloading... ${formatBytes(done)} / ${formatBytes(total)}"
                    } else {
                        "Downloading... ${formatBytes(done)}"
                    }
                    runOnUiThread {
                        updateDownloadProgress = pct
                        updateDownloadLabel = label
                    }
                }
            }
            updateDownloadProgress = null
            updateDownloadLabel = null
            res.fold(
                onSuccess = { apkFile ->
                    downloadedUpdateApk = apkFile
                    if (isExtractionOrBuildBusy()) {
                        showUpdateDialog = false
                        statusBanner = "Update downloaded — finish or pause the active build, then tap Update to install."
                    } else {
                        val launched = AppUpdater.launchApkInstaller(this@MainActivity, apkFile)
                        if (launched) {
                            showUpdateDialog = false
                        } else {
                            statusBanner = "Allow 'Install unknown apps' for ShellKit, then tap Download & Install again."
                        }
                    }
                },
                onFailure = { err ->
                    statusBanner = "Update download failed: ${err.message ?: "error"}"
                },
            )
        }
    }

    private fun persistReadGrant(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
            // Non-persistable URI still works for the active session.
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun dumpFingerprint(dump: SelectedDump): String {
        val packSig = toolPackManager.activePacks().joinToString(",") { it.id }
        val recipeSig = recipeManager.listRecipes().size
        return "${dump.uri}|${dump.sizeBytes}|$packSig|$recipeSig"
    }

    private fun stopActiveBuild() {
        activeBuildRunId.incrementAndGet()
        PythonBridge.requestShaderSplitCancel(this)
        activeBuildJob?.cancel()
        activeBuildJob = null
        BuildForegroundService.stop(this)
        val now = System.currentTimeMillis()
        val stoppedSteps = pipelineState.steps.map { step ->
            if (step.status == StepStatus.RUNNING) {
                val elapsed = if (step.startedAtMs > 0L) (now - step.startedAtMs).coerceAtLeast(0L) else step.durationMs
                step.copy(
                    status = StepStatus.PENDING,
                    detail = "Paused",
                    progress = null,
                    durationMs = elapsed,
                    startedAtMs = 0L,
                )
            } else step
        }
        pipelineState = pipelineState.copy(isRunning = false, steps = stoppedSteps)
        pendingCheckpoint = checkpointStore.load()
        statusBanner = if (pendingCheckpoint != null) {
            "Build paused. Tap Resume Build when ready to continue."
        } else {
            "Build stopped."
        }
    }

    private fun resumeInterruptedBuild() {
        val cp = pendingCheckpoint ?: return
        val dump = SelectedDump(
            uri = Uri.parse(cp.dumpUriString),
            displayName = cp.dumpDisplayName,
            sizeBytes = cp.dumpSizeBytes,
        )
        baseDump = dump
        lastBuiltDumpKey = null
        activeBuildJob = lifecycleScope.launch {
            executeSingleBuild(dump, verifyOnly = false, resumeFrom = cp, suppressNotification = false)
        }
    }

    private fun runBatchQueue() {
        if (pipelineState.isRunning || batchQueue.isEmpty()) return
        activeBuildJob = lifecycleScope.launch {
            var builtCount = 0
            var skippedCount = 0
            val mutable = batchQueue.toMutableList()
            for (idx in mutable.indices) {
                if (mutable[idx].status != QueueItemStatus.QUEUED) continue
                mutable[idx] = mutable[idx].copy(status = QueueItemStatus.RUNNING)
                batchQueue = mutable.toList()
                baseDump = mutable[idx].dump
                val outcome = executeSingleBuild(
                    dump = mutable[idx].dump,
                    verifyOnly = false,
                    resumeFrom = null,
                    suppressNotification = true,
                )
                mutable[idx] = mutable[idx].copy(status = outcome)
                batchQueue = mutable.toList()
                if (outcome == QueueItemStatus.BUILT) builtCount += 1 else skippedCount += 1
            }
            val msg = "Batch finished: $builtCount built, $skippedCount unsupported/failed."
            statusBanner = msg
            NotificationHelper.showResultNotification(this@MainActivity, "ShellKit Batch Complete", msg)
        }
    }

    private suspend fun executeSingleBuild(
        dump: SelectedDump,
        verifyOnly: Boolean,
        resumeFrom: PipelineCheckpoint?,
        suppressNotification: Boolean,
    ): QueueItemStatus {
        if (pipelineState.isRunning) return QueueItemStatus.QUEUED
        val currentRunId = activeBuildRunId.incrementAndGet()

        val fp = dumpFingerprint(dump)
        if (verifyOnly && verifiedDumpKey == fp) {
            statusBanner = "This dump is already verified. Select a new ROM dump to verify again."
            return QueueItemStatus.BUILT
        }
        if (!verifyOnly && resumeFrom == null && lastBuiltDumpKey == fp) {
            statusBanner = "Already processed this dump. Select a new ROM dump or import a Tool Pack/Recipe to run again."
            return QueueItemStatus.BUILT
        }

        try {
            val dumpExt = dump.displayName.substringAfterLast('.', "dump")
                .lowercase()
                .takeIf { it in setOf("nsp", "xci", "nsz", "xcz", "nup") }
                ?: "dump"
            buildLogger.startNewRun(if (verifyOnly) "verify-$dumpExt" else "extract-$dumpExt")
            refreshSavedLogs()
            hasLogs = true
            appendLog(LogLevel.INFO, "engine", "Native backend: ${NativeBridge.backendLabel}")
            appendLog(LogLevel.INFO, "python", "Embedded runtime: ${PythonBridge.runtimeLabel()}")
            val activePackNames = toolPackManager.activePacks().map { it.id }
            if (activePackNames.isNotEmpty()) {
                appendLog(LogLevel.INFO, "tool-pack", "Active custom packs: ${activePackNames.joinToString(", ")}")
            }

            val steps = StepId.entries.map { PipelineStepState(it) }.toMutableList()
            val startAfter = resumeFrom?.completedStepIndex ?: -1
            if (startAfter >= 0) {
                appendLog(LogLevel.INFO, "resume", "Resuming build after step ${startAfter + 1}")
                for (i in 0..minOf(startAfter, steps.lastIndex)) {
                    steps[i] = steps[i].copy(status = StepStatus.COMPLETED, detail = "Restored from checkpoint")
                }
            }

            clearLiveConsole()
            val runStartedAtMs = System.currentTimeMillis()
            pipelineState = PipelineRunState(
                isRunning = true,
                isPreviewMode = false,
                targetLabel = dump.displayName,
                steps = steps.toList(),
                liveLogLines = emptyList(),
                telemetry = systemMonitor.sample(runStartedAtMs),
                startedAtMs = runStartedAtMs,
            )
            BuildForegroundService.updateProgress(
                this@MainActivity,
                "Building ${dump.displayName}",
                "Starting pipeline...",
                0,
                100,
            )
            startLiveMonitor(runStartedAtMs, dump.displayName)

            // Step 1: Streaming ROM dump integrity verification (never notifies on verifyOnly)
            var dumpFormat = when {
                dump.displayName.lowercase().endsWith(".nup") -> DumpFormat.NUP_ARCHIVE
                dump.displayName.lowercase().endsWith(".xci") -> DumpFormat.XCI_HEAD
                dump.displayName.lowercase().endsWith(".nsp") -> DumpFormat.NSP_PFS0
                else -> DumpFormat.UNKNOWN
            }
            var detectedTitleId: String? = resumeFrom?.titleId?.ifBlank { null }
            var ncaNames: List<String> = emptyList()

            val priorIntegrity = if (!verifyOnly && verifiedDumpKey == fp) cachedVerifiedReport else null
            if (startAfter < 0 && !verifyOnly && !verifyIntegrityBeforeExtract) {
                val skipMsg = "Skipped integrity check (optional setting)"
                steps[0] = steps[0].copy(status = StepStatus.COMPLETED, detail = skipMsg, progress = null, durationMs = 0L)
                appendLog(LogLevel.INFO, "integrity", skipMsg)
                pipelineState = pipelineState.copy(steps = steps.toList())
            } else if (startAfter < 0 && priorIntegrity != null) {
                dumpFormat = priorIntegrity.format
                detectedTitleId = priorIntegrity.detectedTitleId
                ncaNames = priorIntegrity.ncaResults.map { it.name }
                val reuseMsg = "Already verified (${priorIntegrity.summary})"
                steps[0] = steps[0].copy(status = StepStatus.COMPLETED, detail = reuseMsg, progress = null, durationMs = 0L)
                appendLog(LogLevel.INFO, "integrity", "Reused verified dump result (skipped duplicate SHA-256 scan).")
                pipelineState = pipelineState.copy(steps = steps.toList())
            } else if (startAfter < 0) {
                val t0 = System.currentTimeMillis()
                if (!verifyOnly) {
                    BuildForegroundService.updateProgress(
                        this@MainActivity,
                        "Building ${dump.displayName}",
                        "1/6: Verify Dump Integrity",
                        0,
                        steps.size,
                    )
                }
                steps[0] = steps[0].copy(status = StepStatus.RUNNING, detail = "Streaming header & NCA SHA-256...", progress = 0f, startedAtMs = System.currentTimeMillis())
                pipelineState = pipelineState.copy(steps = steps.toList())

                val integrity = withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(dump.uri)?.use { stream ->
                        DumpInspector.verifyIntegrity(
                            fileName = dump.displayName,
                            fileSizeBytes = dump.sizeBytes,
                            inputStream = stream,
                            onProgress = { pct, msg ->
                                runOnUiThread {
                                    steps[0] = steps[0].copy(progress = pct, detail = msg)
                                    pipelineState = pipelineState.copy(steps = steps.toList())
                                }
                            }
                        )
                    }
                }

                val dur0 = System.currentTimeMillis() - t0
                if (integrity == null || !integrity.passed) {
                    val err = integrity?.summary ?: "Could not open selected file."
                    val shortErr = err.lineSequence().firstOrNull()?.trim().orEmpty().ifEmpty { err }
                    steps[0] = steps[0].copy(status = StepStatus.FAILED, detail = shortErr, progress = null, durationMs = dur0)
                    appendLog(LogLevel.ERROR, "integrity", err)
                    integrity?.ncaResults?.filter { !it.passed }?.forEach { bad ->
                        appendLog(LogLevel.ERROR, "nca", "${bad.name}: ${bad.note}")
                    }
                    pipelineState = pipelineState.copy(isRunning = false, steps = steps.toList(), errorSummary = err)
                    if (!verifyOnly) {
                        BuildForegroundService.stop(this@MainActivity)
                        if (!suppressNotification) {
                            NotificationHelper.showResultNotification(this@MainActivity, "Build Failed", shortErr)
                        }
                    }
                    storageSnapshot = cacheTracker.scan()
                    statusBanner = null
                    return QueueItemStatus.FAILED
                }

                dumpFormat = integrity.format
                detectedTitleId = integrity.detectedTitleId
                ncaNames = integrity.ncaResults.map { it.name }
                verifiedDumpKey = fp
                cachedVerifiedReport = integrity

                steps[0] = steps[0].copy(status = StepStatus.COMPLETED, detail = integrity.summary, progress = null, durationMs = dur0)
                appendLog(LogLevel.INFO, "integrity", "${integrity.format.label}: ${integrity.summary}")
                pipelineState = pipelineState.copy(steps = steps.toList())

                if (verifyOnly) {
                    pipelineState = pipelineState.copy(isRunning = false)
                    storageSnapshot = cacheTracker.scan()
                    statusBanner = integrity.summary
                    return QueueItemStatus.BUILT
                }

                saveCheckpoint(
                    PipelineCheckpoint(
                        dumpUriString = dump.uri.toString(),
                        dumpDisplayName = dump.displayName,
                        dumpSizeBytes = dump.sizeBytes,
                        completedStepIndex = 0,
                        titleId = detectedTitleId.orEmpty(),
                    )
                )
            }

            // Step 2: Prepare / Direct Streaming Source
            if (startAfter < 1) {
                val t1 = System.currentTimeMillis()
                BuildForegroundService.updateProgress(this@MainActivity, "Building ${dump.displayName}", "2/6: Prepare .nup Source", 1, steps.size)
                val nupMsg = if (dumpFormat == DumpFormat.NUP_ARCHIVE) {
                    "Reusing .nup directly in place (0 B copied)"
                } else {
                    "Streaming directly from ${dumpFormat.label} with prod.keys (0 B unpacked)"
                }
                steps[1] = steps[1].copy(status = StepStatus.RUNNING, detail = nupMsg, startedAtMs = System.currentTimeMillis())
                pipelineState = pipelineState.copy(steps = steps.toList())
                delay(120)
                steps[1] = steps[1].copy(status = StepStatus.COMPLETED, durationMs = System.currentTimeMillis() - t1)
                appendLog(LogLevel.INFO, "nup", nupMsg)
                pipelineState = pipelineState.copy(steps = steps.toList())

                saveCheckpoint(
                    PipelineCheckpoint(
                        dumpUriString = dump.uri.toString(),
                        dumpDisplayName = dump.displayName,
                        dumpSizeBytes = dump.sizeBytes,
                        completedStepIndex = 1,
                        titleId = detectedTitleId.orEmpty(),
                    )
                )
            }

            // Step 3: Survey ExeFS, NACP, Cover Art & RomFS (supports .nup, .xci, .nsp + Game Recipes!)
            var extractedIconPath = ""
            var matchedRecipe: GameProfileRecipe? = null
            var discoveredRomfsEntries: List<String> = emptyList()
            var updateVersionTag: String? = null
            var updateDisplayVersion: String? = null
            var updateBuildId: String? = null

            val survey: SurveyResult = if (startAfter >= 2 && resumeFrom != null && resumeFrom.engineFamily.isNotBlank()) {
                SurveyResult(
                    titleId = resumeFrom.titleId.ifBlank { "0100000000000000" },
                    gameName = resumeFrom.gameName.ifBlank { dump.displayName },
                    gameVersion = resumeFrom.gameVersion.ifBlank { "1.0.0" },
                    buildId = "0000000000000000",
                    engineFamily = resumeFrom.engineFamily,
                    romfsMarker = resumeFrom.romfsMarker.ifBlank { null },
                    is64Bit = true,
                    supported = true,
                    unsupportedReason = null,
                    activeToolPacks = activePackNames,
                )
            } else {
                val t2 = System.currentTimeMillis()
                BuildForegroundService.updateProgress(this@MainActivity, "Building ${dump.displayName}", "3/6: Survey ExeFS & --heads", 2, steps.size)
                steps[2] = steps[2].copy(status = StepStatus.RUNNING, detail = "Reading NACP, ExeFS & RomFS markers...", startedAtMs = System.currentTimeMillis())
                pipelineState = pipelineState.copy(steps = steps.toList())

                val containerInfo: ContainerSurveyData? = withContext(Dispatchers.IO) {
                    if (dumpFormat == DumpFormat.XCI_HEAD || dumpFormat == DumpFormat.NSP_PFS0) {
                        val keyMap = keyVault.loadKeyMap()
                        contentResolver.openFileDescriptor(dump.uri, "r")?.use { pfd ->
                            FileInputStream(pfd.fileDescriptor).use { fis ->
                                SwitchContainerReader.inspectContainer(fis.channel, dumpFormat, keyMap)
                            }
                        }
                    } else {
                        null
                    }
                }
                if (containerInfo != null) {
                    appendLog(LogLevel.INFO, "crypto", containerInfo.notes)
                    discoveredRomfsEntries = containerInfo.romfsEntries
                }

                val selectedUpdate = updateDump
                var updContainerInfo: ContainerSurveyData? = null
                if (selectedUpdate != null) {
                    val updFmt = when {
                        selectedUpdate.displayName.lowercase().endsWith(".xci") -> DumpFormat.XCI_HEAD
                        selectedUpdate.displayName.lowercase().endsWith(".nsp") -> DumpFormat.NSP_PFS0
                        else -> DumpFormat.UNKNOWN
                    }
                    val updInfo: ContainerSurveyData? = withContext(Dispatchers.IO) {
                        if (updFmt == DumpFormat.XCI_HEAD || updFmt == DumpFormat.NSP_PFS0) {
                            val keyMap = keyVault.loadKeyMap()
                            contentResolver.openFileDescriptor(selectedUpdate.uri, "r")?.use { updPfd ->
                                FileInputStream(updPfd.fileDescriptor).use { updFis ->
                                    if (dumpFormat == DumpFormat.XCI_HEAD || dumpFormat == DumpFormat.NSP_PFS0) {
                                        contentResolver.openFileDescriptor(dump.uri, "r")?.use { basePfd ->
                                            FileInputStream(basePfd.fileDescriptor).use { baseFis ->
                                                SwitchContainerReader.inspectUpdateContainer(
                                                    baseChannel = baseFis.channel,
                                                    baseFormat = dumpFormat,
                                                    updateChannel = updFis.channel,
                                                    updateFormat = updFmt,
                                                    keys = keyMap,
                                                )
                                            }
                                        }
                                    } else {
                                        SwitchContainerReader.inspectUpdateContainer(
                                            baseChannel = null,
                                            baseFormat = null,
                                            updateChannel = updFis.channel,
                                            updateFormat = updFmt,
                                            keys = keyMap,
                                        )
                                    }
                                }
                            }
                        } else null
                    }
                    updContainerInfo = updInfo
                    if (updInfo != null) {
                        val fnVer = Regex("(?:\\[|\\b)v(\\d+)(?:\\]|\\b)", RegexOption.IGNORE_CASE).find(selectedUpdate.displayName)?.groupValues?.getOrNull(1)?.toIntOrNull()
                        updateVersionTag = when {
                            fnVer != null && fnVer >= 65536 -> "v$fnVer"
                            fnVer != null && fnVer in 1..65535 -> "v${fnVer * 65536}"
                            else -> "v65536"
                        }
                        updateDisplayVersion = updInfo.displayVersion?.ifBlank { null } ?: "1.0.1"
                        updateBuildId = updInfo.mainBuildId?.ifBlank { null }
                        if (updInfo.romfsEntries.isNotEmpty()) {
                            discoveredRomfsEntries = updInfo.romfsEntries
                        }
                        appendLog(
                            LogLevel.INFO,
                            "crypto",
                            "Update container inspected (tag=$updateVersionTag, ver=$updateDisplayVersion, main=${updateBuildId ?: "unknown"}, romfs=${updInfo.romfsEntries.size})${if (updInfo.romfsEntries.isEmpty() && updInfo.notes.isNotBlank()) " — ${updInfo.notes}" else ""}",
                        )
                    } else {
                        appendLog(LogLevel.WARN, "crypto", "Could not inspect Update container; building Base profile only.")
                    }
                }

                val effectiveRomfs = updContainerInfo?.romfsEntries?.takeIf { it.isNotEmpty() }
                    ?: containerInfo?.romfsEntries.orEmpty()
                val effectiveLargestRomfs = updContainerInfo?.largestRomfsEntry?.takeIf { it.isNotBlank() }
                    ?: containerInfo?.largestRomfsEntry
                val effectiveExefsModules = if (containerInfo?.exefsModules?.contains("main") == true) {
                    containerInfo.exefsModules
                } else {
                    updContainerInfo?.exefsModules?.takeIf { it.isNotEmpty() }
                        ?: containerInfo?.exefsModules.orEmpty()
                }

                val computedRaw = withContext(Dispatchers.IO) {
                    if (dumpFormat == DumpFormat.NUP_ARCHIVE) {
                        contentResolver.openInputStream(dump.uri)?.use { stream ->
                            DumpInspector.surveyNupArchive(dump.displayName, stream, activePackNames)
                        }
                    } else {
                        val entries = effectiveRomfs.ifEmpty { ncaNames }
                        DumpInspector.classifyEntries(
                            fileName = dump.displayName,
                            entryNames = entries,
                            activeToolPacks = activePackNames,
                        )
                    }
                } ?: return QueueItemStatus.FAILED

                val resolvedTid = containerInfo?.titleId ?: detectedTitleId ?: computedRaw.titleId
                val resolvedName = containerInfo?.gameName ?: updContainerInfo?.gameName ?: computedRaw.gameName
                val resolvedVer = containerInfo?.displayVersion ?: updContainerInfo?.displayVersion ?: computedRaw.gameVersion
                val resolvedBuildId = containerInfo?.mainBuildId?.takeIf { it.isNotBlank() }
                    ?: updContainerInfo?.mainBuildId?.takeIf { it.isNotBlank() }
                    ?: computedRaw.buildId

                if (containerInfo?.iconJpegBytes != null) {
                    val iconDir = File(filesDir, "shellkit_store/icons").apply { mkdirs() }
                    val iconFile = File(iconDir, "$resolvedTid.jpg")
                    iconFile.writeBytes(containerInfo.iconJpegBytes)
                    extractedIconPath = iconFile.absolutePath
                }

                val allRomfs = effectiveRomfs
                val resolvedRomfsMarker = computedRaw.romfsMarker?.takeIf { it.isNotBlank() }
                    ?: effectiveLargestRomfs?.takeIf { it.isNotBlank() }
                    ?: allRomfs.firstOrNull()?.trimStart('/')
                val resolvedIs64Bit = updContainerInfo?.is64Bit ?: containerInfo?.is64Bit ?: computedRaw.is64Bit
                val resolvedAddressSpaceBits = updContainerInfo?.addressSpaceBits ?: containerInfo?.addressSpaceBits
                val resolvedExefsTotalMem = updContainerInfo?.exefsTotalMemoryBytes ?: containerInfo?.exefsTotalMemoryBytes
                matchedRecipe = recipeManager.findMatch(resolvedTid, allRomfs)
                val computed = when {
                    !resolvedIs64Bit -> {
                        computedRaw.copy(
                            titleId = resolvedTid,
                            gameName = resolvedName,
                            gameVersion = resolvedVer,
                            buildId = resolvedBuildId,
                            romfsMarker = resolvedRomfsMarker,
                            is64Bit = false,
                            supported = false,
                            unsupportedReason = "32-bit (ARM32) Nintendo Switch game detected. 32-bit games are not supported by Peanuts Native.",
                            exefsModules = effectiveExefsModules,
                        )
                    }
                    !computedRaw.supported && matchedRecipe != null -> {
                        appendLog(LogLevel.INFO, "recipe", "Matched game recipe: ${matchedRecipe.name} (${matchedRecipe.engineFamily})")
                        computedRaw.copy(
                            titleId = resolvedTid,
                            gameName = resolvedName,
                            gameVersion = resolvedVer,
                            buildId = resolvedBuildId,
                            engineFamily = matchedRecipe.engineFamily,
                            romfsMarker = resolvedRomfsMarker,
                            supported = true,
                            unsupportedReason = null,
                            exefsModules = effectiveExefsModules,
                            addressSpaceBits = resolvedAddressSpaceBits,
                            exefsTotalMemoryBytes = resolvedExefsTotalMem,
                        )
                    }
                    !computedRaw.supported && (dumpFormat == DumpFormat.XCI_HEAD || dumpFormat == DumpFormat.NSP_PFS0) && allRomfs.isNotEmpty() -> {
                        appendLog(LogLevel.INFO, "survey", "Decrypted ${allRomfs.size} RomFS file(s); handing off to Peanuts Native shader_split (49 built-in archive readers).")
                        computedRaw.copy(
                            titleId = resolvedTid,
                            gameName = resolvedName,
                            gameVersion = resolvedVer,
                            buildId = resolvedBuildId,
                            engineFamily = "auto",
                            romfsMarker = resolvedRomfsMarker,
                            supported = true,
                            unsupportedReason = null,
                            exefsModules = effectiveExefsModules,
                            addressSpaceBits = resolvedAddressSpaceBits,
                            exefsTotalMemoryBytes = resolvedExefsTotalMem,
                        )
                    }
                    else -> {
                        computedRaw.copy(
                            titleId = resolvedTid,
                            gameName = resolvedName,
                            gameVersion = resolvedVer,
                            buildId = resolvedBuildId,
                            romfsMarker = resolvedRomfsMarker,
                            exefsModules = effectiveExefsModules,
                            addressSpaceBits = resolvedAddressSpaceBits,
                            exefsTotalMemoryBytes = resolvedExefsTotalMem,
                        )
                    }
                }

                val dur2 = System.currentTimeMillis() - t2
                if (!computed.supported) {
                    val decryptFailed = allRomfs.isEmpty() &&
                        containerInfo?.notes?.contains("failed to decrypt", ignoreCase = true) == true
                    val reason = if (decryptFailed) {
                        "Program NCA could not be decrypted (check that your prod.keys includes the required titlekek_XX / master keys for this dump)."
                    } else {
                        computed.unsupportedReason ?: "Title format is not supported yet."
                    }
                    steps[2] = steps[2].copy(status = StepStatus.UNSUPPORTED, detail = reason, durationMs = dur2)
                    appendLog(LogLevel.WARN, "survey", "Unsupported title ($resolvedTid): $reason")
                    val report = UnsupportedReportInput(
                        gameName = computed.gameName,
                        titleId = resolvedTid,
                        gameVersion = computed.gameVersion,
                        buildId = computed.buildId,
                        detectedEngine = computed.engineFamily,
                        reason = reason,
                        integrityPassed = true,
                        activeToolPacks = activePackNames,
                        logExcerpt = buildLogger.exportText(),
                    )
                    clearCheckpoint()
                    lastBuiltDumpKey = fp
                    pipelineState = pipelineState.copy(isRunning = false, steps = steps.toList(), unsupportedReport = report)
                    BuildForegroundService.stop(this@MainActivity)
                    if (!suppressNotification) {
                        NotificationHelper.showResultNotification(this@MainActivity, "Title Not Supported Yet", reason)
                    }
                    storageSnapshot = cacheTracker.scan()
                    statusBanner = if (!computed.is64Bit) {
                        "32-bit (ARM32) games are not supported by Peanuts Native."
                    } else {
                        "Not supported yet. Import a Recipe/Tool Pack or tap Request Support."
                    }
                    return QueueItemStatus.UNSUPPORTED
                }

                val preflight = ShaderFormatPreflight.check(allRomfs, computed.engineFamily)
                val surveyMsg = "${preflight.label} | TitleID: $resolvedTid | Version: ${computed.gameVersion}"
                if (!preflight.likelySupported) {
                    appendLog(LogLevel.WARN, "preflight", "Pre-check warning: ${preflight.label}")
                } else {
                    appendLog(LogLevel.INFO, "preflight", "Pre-check OK: ${preflight.label} (${preflight.matchedReader})")
                }
                steps[2] = steps[2].copy(status = StepStatus.COMPLETED, detail = surveyMsg, durationMs = dur2)
                appendLog(LogLevel.INFO, "survey", surveyMsg)
                pipelineState = pipelineState.copy(steps = steps.toList())

                saveCheckpoint(
                    PipelineCheckpoint(
                        dumpUriString = dump.uri.toString(),
                        dumpDisplayName = dump.displayName,
                        dumpSizeBytes = dump.sizeBytes,
                        completedStepIndex = 2,
                        titleId = resolvedTid,
                        gameName = computed.gameName,
                        gameVersion = computed.gameVersion,
                        engineFamily = computed.engineFamily,
                        romfsMarker = computed.romfsMarker.orEmpty(),
                    )
                )
                computed
            }

            val resolvedTitleId = survey.titleId

            // Step 4: In-Place Low-Storage Shader Indexing (.nup, .xci, .nsp + Python custom readers)
            val t3 = System.currentTimeMillis()
            BuildForegroundService.updateProgress(this@MainActivity, "Building ${dump.displayName}", "4/6: Extract Shaders In Place", 3, steps.size)
            steps[3] = steps[3].copy(status = StepStatus.RUNNING, detail = "Running shader extraction...", progress = null, startedAtMs = System.currentTimeMillis())
            pipelineState = pipelineState.copy(steps = steps.toList())

            val packsDir = File(filesDir, "shellkit_store/tool_packs").absolutePath
            var shaderExtractError: String? = null
            val glslcDetected = java.util.concurrent.atomic.AtomicBoolean(false)
            val shaderRes = withContext(Dispatchers.IO) {
                if (dumpFormat == DumpFormat.XCI_HEAD || dumpFormat == DumpFormat.NSP_PFS0) {
                    runOnUiThread {
                        steps[3] = steps[3].copy(
                            progress = null,
                            detail = "Extracting ExeFS main & opening zero-copy RomFS stream...",
                        )
                        pipelineState = pipelineState.copy(steps = steps.toList())
                    }
                    val workDir = File(cacheDir, "sk_split_${resolvedTitleId}_${System.currentTimeMillis()}").apply { mkdirs() }
                    val mainNsoFile = File(workDir, "exefs/main")
                    try {
                        val keyMap = keyVault.loadKeyMap()
                        val provisionalSpec = PnkBuildSpec(
                            titleId = resolvedTitleId,
                            gameName = survey.gameName,
                            gameVersion = survey.gameVersion,
                            buildId = survey.buildId,
                            engineFamily = survey.engineFamily,
                            romfsMarker = survey.romfsMarker,
                            shaderIndexTsv = "hash\tname\n",
                            exefsModules = survey.exefsModules,
                            updateVersionTag = updateVersionTag,
                            updateDisplayVersion = updateDisplayVersion,
                            updateBuildId = updateBuildId,
                            addressSpaceBits = survey.addressSpaceBits,
                            exefsTotalMemoryBytes = survey.exefsTotalMemoryBytes,
                        )
                        val provisionalGameTsv = PnkPacker.buildProvisionalGameTsv(provisionalSpec)

                        val activeUpdate = updateDump
                        val activeUpdFmt = when {
                            activeUpdate == null -> null
                            activeUpdate.displayName.lowercase().endsWith(".xci") -> DumpFormat.XCI_HEAD
                            activeUpdate.displayName.lowercase().endsWith(".nsp") -> DumpFormat.NSP_PFS0
                            else -> null
                        }
                        val extracted: Result<ShaderExtractResult> = contentResolver.openFileDescriptor(dump.uri, "r")?.use { pfd ->
                            FileInputStream(pfd.fileDescriptor).use { fis ->
                                val updPfd = if (activeUpdate != null && activeUpdFmt != null) {
                                    contentResolver.openFileDescriptor(activeUpdate.uri, "r")
                                } else null
                                try {
                                    val updFis = updPfd?.let { FileInputStream(it.fileDescriptor) }
                                    try {
                                        val session = SwitchContainerReader.openProgramRomfsSessionWithUpdate(
                                            baseChannel = fis.channel,
                                            baseFormat = dumpFormat,
                                            updateChannel = updFis?.channel,
                                            updateFormat = activeUpdFmt,
                                            keys = keyMap,
                                            exefsMainOut = mainNsoFile,
                                        )
                                        if (session == null) {
                                            Result.failure(IllegalStateException("Could not open Program NCA RomFS/ExeFS with your prod.keys."))
                                        } else {
                                            runOnUiThread {
                                                steps[3] = steps[3].copy(
                                                    progress = null,
                                                    detail = "Extracting shaders with shader_split + arm64 Oodle decoder...",
                                                )
                                                pipelineState = pipelineState.copy(steps = steps.toList())
                                            }
                                            PythonBridge.runRealShaderSplit(
                                                context = this@MainActivity,
                                                romfsSession = session,
                                                mainNsoPath = session.mainNsoPath,
                                                workDir = workDir.absolutePath,
                                                titleId = resolvedTitleId,
                                                gameTsvContent = provisionalGameTsv,
                                                toolPacksDir = packsDir,
                                                activeToolPacks = activePackNames,
                                                workerCount = workerCount,
                                                progressListener = object : ShaderSplitProgressListener {
                                                    override fun onProgress(pct: Float, message: String) {
                                                        if (activeBuildRunId.get() != currentRunId) return
                                                        val clean = message.trim()
                                                        if (clean.contains("glslcCompile", ignoreCase = true) ||
                                                            clean.contains("no captured GLSLC outputs", ignoreCase = true)
                                                        ) {
                                                            glslcDetected.set(true)
                                                        }
                                                        if (clean.isNotEmpty()) {
                                                            if (clean.startsWith("progress:")) {
                                                                pushLiveConsoleLine(clean, replaceIfPrefix = "progress:")
                                                            } else {
                                                                appendLog(LogLevel.INFO, "shader_split", clean)
                                                            }
                                                        }
                                                        runOnUiThread {
                                                            if (activeBuildRunId.get() != currentRunId) return@runOnUiThread
                                                            val nextProgress = when {
                                                                pct >= 0f -> pct.coerceIn(0.02f, 0.98f)
                                                                clean.startsWith("stage:") -> null
                                                                else -> steps[3].progress
                                                            }
                                                            steps[3] = steps[3].copy(
                                                                progress = nextProgress,
                                                                detail = clean.ifEmpty { "Extracting shaders..." },
                                                            )
                                                            pipelineState = pipelineState.copy(steps = steps.toList())
                                                        }
                                                    }
                                                },
                                            )
                                        }
                                    } finally {
                                        updFis?.close()
                                    }
                                } finally {
                                    updPfd?.close()
                                }
                            }
                        } ?: Result.failure(IllegalStateException("Could not open selected dump file."))

                        extracted.getOrElse { exc ->
                            shaderExtractError = exc.message ?: "Shader extraction failed."
                            ShaderExtractor.emptyIndex(survey.engineFamily)
                        }
                    } finally {
                        workDir.deleteRecursively()
                    }
                } else {
                    val pyResult = if (activePackNames.isNotEmpty() || dump.uri.scheme == "file") {
                        val path = dump.uri.path ?: ""
                        PythonBridge.runShaderSplit(path, survey.engineFamily, packsDir, activePackNames)
                    } else {
                        null
                    }
                    pyResult ?: if (dumpFormat == DumpFormat.NUP_ARCHIVE) {
                        contentResolver.openInputStream(dump.uri)?.use { stream ->
                            ShaderExtractor.extractInPlaceFromNup(
                                inputStream = stream,
                                engineFamily = survey.engineFamily,
                                activeToolPacks = activePackNames,
                                onProgress = { pct, msg ->
                                    runOnUiThread {
                                        steps[3] = steps[3].copy(progress = pct, detail = msg)
                                        pipelineState = pipelineState.copy(steps = steps.toList())
                                    }
                                }
                            )
                        } ?: ShaderExtractor.emptyIndex(survey.engineFamily)
                    } else {
                        ShaderExtractor.emptyIndex(survey.engineFamily)
                    }
                }
            }
            if (shaderExtractError != null || (shaderRes.shaderEntryCount <= 0 && !shaderRes.noNvnShaders) || survey.romfsMarker.isNullOrBlank()) {
                val err = shaderExtractError ?: if (survey.romfsMarker.isNullOrBlank()) {
                    "No verified RomFS marker found for this dump. Refusing to export an incomplete profile."
                } else {
                    "0 shaders were extracted from this dump (${survey.engineFamily}). Refusing to export an incomplete profile."
                }
                val shortErr = err.lineSequence().firstOrNull()?.trim().orEmpty().ifEmpty { "Shader extraction failed." }
                steps[3] = steps[3].copy(
                    status = StepStatus.FAILED,
                    detail = shortErr,
                    progress = null,
                    durationMs = System.currentTimeMillis() - t3,
                )
                appendLog(LogLevel.ERROR, "shaders", err)
                pipelineState = pipelineState.copy(
                    isRunning = false,
                    steps = steps.toList(),
                    errorSummary = err,
                )
                BuildForegroundService.stop(this@MainActivity)
                clearCheckpoint()
                storageSnapshot = cacheTracker.scan()
                statusBanner = null
                return QueueItemStatus.FAILED
            }

            steps[3] = steps[3].copy(
                status = StepStatus.COMPLETED,
                detail = shaderRes.notes,
                progress = null,
                durationMs = System.currentTimeMillis() - t3,
            )
            appendLog(LogLevel.INFO, "shaders", shaderRes.notes)
            pipelineState = pipelineState.copy(steps = steps.toList())

            saveCheckpoint(
                PipelineCheckpoint(
                    dumpUriString = dump.uri.toString(),
                    dumpDisplayName = dump.displayName,
                    dumpSizeBytes = dump.sizeBytes,
                    completedStepIndex = 3,
                    titleId = resolvedTitleId,
                    gameName = survey.gameName,
                    gameVersion = survey.gameVersion,
                    engineFamily = survey.engineFamily,
                    romfsMarker = survey.romfsMarker.orEmpty(),
                )
            )

            // Step 5: Pack & Validate strict .pnk v1 (matching davdxpx/peanuts-kits validate_kits.py)
            val t4 = System.currentTimeMillis()
            BuildForegroundService.updateProgress(this@MainActivity, "Building ${dump.displayName}", "5/6: Validate & Export Profile", 4, steps.size)
            steps[4] = steps[4].copy(status = StepStatus.RUNNING, detail = "Validating TSV tables & exporting profile .zip...", startedAtMs = System.currentTimeMillis())
            pipelineState = pipelineState.copy(steps = steps.toList())

            val outDir = cacheTracker.dirFor(CacheCategory.EXPORTED_PNK)
            val effectiveVer = updateDisplayVersion ?: survey.gameVersion
            val safeVer = effectiveVer.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val pnkFileName = "${resolvedTitleId}-${safeVer}-profile.zip"
            val pnkFile = File(outDir, pnkFileName)
            val privateDir = privateProfileDir(resolvedTitleId)
            val flatProfileDir = resolvePublicProfileDir(resolvedTitleId)

            val extraFiles = linkedMapOf<String, ByteArray>()
            matchedRecipe?.let { recipe ->
                if (recipe.runtimeExtraToml.isNotBlank()) {
                    extraFiles["profile/recipe_overrides.toml"] = (recipe.runtimeExtraToml + "\n").toByteArray(Charsets.UTF_8)
                }
            }

            val verify = withContext(Dispatchers.IO) {
                val effectiveUpstreamTsv = if (upstreamGameTsv != null && upstreamGameTid.equals(resolvedTitleId, ignoreCase = true)) {
                    upstreamGameTsv
                } else {
                    runCatching { UpstreamProfileClient.fetchExistingGameTsv(resolvedTitleId) }.getOrNull()
                }
                val filteredModules = if (shaderRes.excludeModules.isNotEmpty()) {
                    val drop = shaderRes.excludeModules.map { it.lowercase(java.util.Locale.US) }.toSet()
                    val kept = survey.exefsModules.filterNot { it.lowercase(java.util.Locale.US) in drop }
                    appendLog(
                        LogLevel.INFO,
                        "pnk",
                        "Excluded Switch GPU driver module(s) from game.tsv: ${shaderRes.excludeModules.joinToString(", ")}",
                    )
                    kept
                } else {
                    survey.exefsModules
                }
                val spec = PnkBuildSpec(
                    titleId = resolvedTitleId,
                    gameName = survey.gameName,
                    gameVersion = survey.gameVersion,
                    buildId = survey.buildId,
                    engineFamily = survey.engineFamily,
                    romfsMarker = survey.romfsMarker,
                    shaderIndexTsv = shaderRes.indexTsv,
                    extraFiles = extraFiles,
                    exefsModules = filteredModules,
                    shaderFactsTsv = shaderRes.shaderFactsTsv,
                    shaderPairsTsv = shaderRes.shaderPairsTsv,
                    psoPairsTsv = shaderRes.psoPairsTsv,
                    shaderFilesTsv = shaderRes.shaderFilesTsv,
                    upstreamGameTsv = effectiveUpstreamTsv,
                    updateVersionTag = updateVersionTag,
                    updateDisplayVersion = updateDisplayVersion,
                    updateBuildId = updateBuildId,
                    addressSpaceBits = survey.addressSpaceBits,
                    exefsTotalMemoryBytes = survey.exefsTotalMemoryBytes,
                    noNvnShaders = shaderRes.noNvnShaders,
                    graphicsApi = shaderRes.graphicsApi,
                )
                val packed = PnkPacker.packProfileZip(spec, pnkFile, privateDir)
                if (packed.isFailure) {
                    null to (packed.exceptionOrNull()?.message ?: "Profile export failed.")
                } else {
                    if (flatProfileDir.absolutePath != privateDir.absolutePath) {
                        runCatching {
                            flatProfileDir.mkdirs()
                            privateDir.listFiles()?.filter { it.isFile }?.forEach { src ->
                                src.copyTo(File(flatProfileDir, src.name), overwrite = true)
                            }
                        }
                    }
                    PnkPacker.verifyProfileZip(pnkFile) to null
                }
            }

            val verifyResult = verify.first
            if (verifyResult == null || !verifyResult.passed) {
                val err = verify.second ?: verifyResult?.summary ?: "Profile verification failed."
                val shortErr = err.lineSequence().firstOrNull()?.trim().orEmpty().ifEmpty { err }
                steps[4] = steps[4].copy(status = StepStatus.FAILED, detail = shortErr, durationMs = System.currentTimeMillis() - t4)
                appendLog(LogLevel.ERROR, "pnk", err)
                pipelineState = pipelineState.copy(isRunning = false, steps = steps.toList(), errorSummary = err)
                BuildForegroundService.stop(this@MainActivity)
                if (!suppressNotification) {
                    NotificationHelper.showResultNotification(this@MainActivity, "Profile Extraction Failed", shortErr)
                }
                storageSnapshot = cacheTracker.scan()
                statusBanner = null
                return QueueItemStatus.FAILED
            }

            steps[4] = steps[4].copy(
                status = StepStatus.COMPLETED,
                detail = "${verifyResult.summary} (${formatBytes(verifyResult.archiveSizeBytes)})",
                durationMs = System.currentTimeMillis() - t4,
            )
            appendLog(LogLevel.INFO, "pnk", "Exported $pnkFileName (${formatBytes(verifyResult.archiveSizeBytes)})")
            pipelineState = pipelineState.copy(steps = steps.toList())

            // Step 6: Finalize, Record History, Auto-Clean Cache & Clear Workspace
            val t5 = System.currentTimeMillis()
            BuildForegroundService.updateProgress(this@MainActivity, "Building ${dump.displayName}", "6/6: Export & Cache Cleanup", 5, steps.size)
            steps[5] = steps[5].copy(status = StepStatus.RUNNING, detail = "Finalizing export...", startedAtMs = System.currentTimeMillis())
            pipelineState = pipelineState.copy(steps = steps.toList())

            val cleanNote = if (autoCleanCache) {
                val freed = cacheTracker.clearCategory(CacheCategory.NUP_TEMP) +
                    cacheTracker.clearCategory(CacheCategory.HEADS_SURVEY) +
                    cacheTracker.clearCategory(CacheCategory.SHADER_WORK)
                "Saved $pnkFileName and auto-cleaned ${formatBytes(freed)} temp cache."
            } else {
                "Saved $pnkFileName (temp cache kept per settings)."
            }
            steps[5] = steps[5].copy(status = StepStatus.COMPLETED, detail = cleanNote, durationMs = System.currentTimeMillis() - t5)
            appendLog(LogLevel.INFO, "export", cleanNote)
            buildLogger.copyCurrentLogTo(File(flatProfileDir, "shellkit_build.log"))
            refreshSavedLogs()

            historyStore.addEntry(
                BuildHistoryEntry(
                    id = "${resolvedTitleId}_${System.currentTimeMillis()}",
                    fileName = pnkFileName,
                    gameName = survey.gameName,
                    titleId = resolvedTitleId,
                    gameVersion = survey.gameVersion,
                    engineFamily = survey.engineFamily,
                    sizeBytes = verifyResult.archiveSizeBytes,
                    builtAtEpochMs = System.currentTimeMillis(),
                    iconPath = extractedIconPath,
                )
            )
            historyEntries = historyStore.listEntries()
            clearCheckpoint()

            baseDump = null
            updateDump = null
            verifiedDumpKey = null
            cachedVerifiedReport = null
            lastBuiltDumpKey = null

            BuildForegroundService.stop(this@MainActivity)
            val glslcNotice = if (glslcDetected.get()) {
                "Heads up: This game compiles shaders at runtime via glslcCompile. Only precompiled shaders could be extracted offline — some visuals may be missing in-game until runtime GLSLC shaders are captured in Peanuts Native."
            } else {
                null
            }
            pipelineState = pipelineState.copy(
                isRunning = false,
                steps = steps.toList(),
                completedPnkName = pnkFileName,
                completedTitleId = resolvedTitleId,
                completedGameName = survey.gameName,
                completedExportDir = flatProfileDir.absolutePath,
                runtimeWarning = glslcNotice,
            )
            storageSnapshot = cacheTracker.scan()
            refreshKitsState()
            if (!suppressNotification) {
                NotificationHelper.showResultNotification(
                    this@MainActivity,
                    "ShellKit Profile Ready",
                    "$pnkFileName (${formatBytes(verifyResult.archiveSizeBytes)}) built and ready for another game.",
                )
            }
            statusBanner = if (glslcNotice != null) {
                "Built $pnkFileName (Warning: runtime glslcCompile shaders detected — see card details)."
            } else {
                "Built $pnkFileName. Workspace cleared and ready for another game."
            }
            return QueueItemStatus.BUILT
        } catch (ce: CancellationException) {
            if (activeBuildRunId.get() == currentRunId) {
                BuildForegroundService.stop(this@MainActivity)
                val stoppedSteps = pipelineState.steps.map { step ->
                    if (step.status == StepStatus.RUNNING) {
                        step.copy(status = StepStatus.PENDING, detail = "Paused", progress = null, startedAtMs = 0L)
                    } else step
                }
                pipelineState = pipelineState.copy(isRunning = false, steps = stoppedSteps)
            }
            throw ce
        } finally {
            if (activeBuildRunId.get() == currentRunId) {
                stopLiveMonitor()
            }
        }
    }

    private fun saveCheckpoint(cp: PipelineCheckpoint) {
        checkpointStore.save(cp)
        pendingCheckpoint = cp
    }

    private fun clearCheckpoint() {
        checkpointStore.clear()
        pendingCheckpoint = null
    }

    private fun deleteHistoryEntry(entry: BuildHistoryEntry) {
        val file = File(cacheTracker.dirFor(CacheCategory.EXPORTED_PNK), entry.fileName)
        if (file.exists()) file.delete()
        if (entry.iconPath.isNotBlank()) {
            val icon = File(entry.iconPath)
            if (icon.exists()) icon.delete()
        }
        historyStore.removeEntry(entry.id)
        val remaining = historyStore.listEntries()
        historyEntries = remaining
        val tid = entry.titleId.trim().uppercase()
        if (tid.length == 16 && remaining.none { it.titleId.trim().equals(tid, ignoreCase = true) }) {
            runCatching { File(filesDir, "profiles/$tid").deleteRecursively() }
            runCatching {
                val pubDownloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                val pubDir = File(pubDownloads, "ShellKit_Profiles/$tid")
                if (pubDir.isDirectory) pubDir.deleteRecursively()
            }
        }
        storageSnapshot = cacheTracker.scan()
        refreshKitsState()
        statusBanner = "Deleted ${entry.fileName} from History."
    }

    private fun shareExportedPnk(fileName: String) {
        val file = File(cacheTracker.dirFor(CacheCategory.EXPORTED_PNK), fileName)
        if (!file.exists()) {
            statusBanner = "Could not find $fileName in exported kits."
            return
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Open or Share $fileName"))
    }

    private fun openInPeanutsNative(fileName: String) {
        val file = File(cacheTracker.dirFor(CacheCategory.EXPORTED_PNK), fileName)
        if (!file.exists()) {
            statusBanner = "Could not find $fileName in exported kits."
            return
        }
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val candidates = listOf("dev.peanuts.android.test", "dev.peanuts.android")
        for (pkg in candidates) {
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/octet-stream")
                setPackage(pkg)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val openedView = runCatching {
                grantUriPermission(pkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(viewIntent)
            }.isSuccess
            if (openedView) return

            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/octet-stream"
                putExtra(Intent.EXTRA_STREAM, uri)
                setPackage(pkg)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val openedSend = runCatching {
                grantUriPermission(pkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                startActivity(sendIntent)
            }.isSuccess
            if (openedSend) return
        }
        val fallback = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/octet-stream")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            startActivity(Intent.createChooser(fallback, "Open $fileName in Peanuts Native"))
        }.onFailure {
            shareExportedPnk(fileName)
        }
    }

    private fun refreshSavedLogs() {
        savedBuildLogs = buildLogger.listSavedLogs()
        hasLogs = buildLogger.snapshot().isNotEmpty() || savedBuildLogs.isNotEmpty()
    }

    private fun appendLog(level: LogLevel, tag: String, msg: String) {
        buildLogger.log(level, tag, msg)
        hasLogs = true
        if (pipelineState.isRunning) {
            val prefix = if (level == LogLevel.ERROR) "[ERROR]" else "[$tag]"
            pushLiveConsoleLine("$prefix $msg")
        }
    }

    private fun clearLiveConsole() {
        synchronized(liveLogLock) {
            liveLogBuffer.clear()
        }
    }

    private fun pushLiveConsoleLine(rawLine: String, replaceIfPrefix: String? = null) {
        val clean = rawLine.replace('\r', ' ').replace('\n', ' ').trim().take(180)
        if (clean.isEmpty()) return
        val snapshot = synchronized(liveLogLock) {
            if (replaceIfPrefix != null && liveLogBuffer.lastOrNull()?.startsWith(replaceIfPrefix) == true) {
                liveLogBuffer.removeLast()
            }
            if (liveLogBuffer.size >= 60) {
                liveLogBuffer.removeFirst()
            }
            liveLogBuffer.addLast(clean)
            liveLogBuffer.toList()
        }
        runOnUiThread {
            pipelineState = pipelineState.copy(liveLogLines = snapshot)
        }
    }

    private fun buildPipParams(autoEnter: Boolean): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 10))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(autoEnter)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    private fun syncPipParams(running: Boolean) {
        if (!deviceSupportsPip) return
        runCatching {
            setPictureInPictureParams(buildPipParams(running && pipAutoEnterEnabled))
        }
    }

    private fun enterPipMonitor() {
        if (!deviceSupportsPip || isInPipMode) return
        runCatching {
            enterPictureInPictureMode(buildPipParams(pipelineState.isRunning && pipAutoEnterEnabled))
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S &&
            pipelineState.isRunning &&
            pipAutoEnterEnabled &&
            deviceSupportsPip &&
            !isInPipMode
        ) {
            enterPipMonitor()
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPipMode = isInPictureInPictureMode
    }

    override fun onDestroy() {
        stopLiveMonitor()
        super.onDestroy()
    }

    private fun startLiveMonitor(startedAtMs: Long, targetName: String) {
        liveMonitorJob?.cancel()
        systemMonitor.reset()
        syncPipParams(running = true)
        liveMonitorJob = lifecycleScope.launch(Dispatchers.Default) {
            while (pipelineState.isRunning) {
                val snap = systemMonitor.sample(startedAtMs)
                val curState = pipelineState
                val activeIdx = curState.steps.indexOfFirst { it.status == StepStatus.RUNNING }
                val activeStep = if (activeIdx >= 0) curState.steps[activeIdx] else null
                val overallPct = SystemMonitor.computeOverallPercent(curState.steps)
                val detail = activeStep?.let {
                    "${activeIdx + 1}/${curState.steps.size}: ${it.detail.ifBlank { it.id.title }}"
                } ?: "Working..."
                val subText = SystemMonitor.formatTelemetrySummary(snap)
                val tailLines = curState.liveLogLines.takeLast(3)

                withContext(Dispatchers.Main) {
                    if (pipelineState.isRunning) {
                        pipelineState = pipelineState.copy(telemetry = snap)
                    }
                }
                if (curState.isRunning) {
                    BuildForegroundService.updateProgress(
                        context = this@MainActivity,
                        title = "Building $targetName",
                        text = detail,
                        step = overallPct,
                        total = 100,
                        subText = subText,
                        expandedLines = tailLines,
                    )
                }
                delay(1500L)
            }
        }
    }

    private fun stopLiveMonitor() {
        liveMonitorJob?.cancel()
        liveMonitorJob = null
        runOnUiThread {
            syncPipParams(running = false)
        }
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        statusBanner = "Copied $label to clipboard."
    }

    private fun defaultLogFileName(): String {
        val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        return "ShellKit_Build_Log_$stamp.txt"
    }

    private fun shareLogAsTxtFile(subject: String, fileName: String, text: String) {
        if (text.isBlank()) {
            statusBanner = "No logs to share yet."
            return
        }
        val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_").let {
            if (it.endsWith(".txt", ignoreCase = true)) it else "$it.txt"
        }
        val outFile = runCatching {
            val dir = File(cacheDir, "shared_logs").apply { mkdirs() }
            File(dir, safeName).apply { writeText(text, Charsets.UTF_8) }
        }.getOrNull()
        if (outFile == null) {
            sharePlainText(subject, text)
            return
        }
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", outFile)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(safeName, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, subject))
    }

    private fun saveLogToDownloads(fileName: String, text: String) {
        if (text.isBlank()) {
            statusBanner = "No logs to save yet."
            return
        }
        val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_").let {
            if (it.endsWith(".txt", ignoreCase = true)) it else "$it.txt"
        }
        val savedPath = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val relPath = "${Environment.DIRECTORY_DOWNLOADS}/ShellKit_Logs"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = runCatching {
                contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            }.getOrNull()
            if (uri != null) {
                runCatching {
                    contentResolver.openOutputStream(uri, "w")?.use { out ->
                        out.write(text.toByteArray(Charsets.UTF_8))
                        out.flush()
                    } ?: error("Cannot open Downloads stream")
                    contentResolver.update(uri, ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }, null, null)
                    "Downloads/ShellKit_Logs/$safeName"
                }.onFailure {
                    runCatching { contentResolver.delete(uri, null, null) }
                }.getOrNull()
            } else null
        } else {
            runCatching {
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "ShellKit_Logs",
                ).apply { mkdirs() }
                File(dir, safeName).writeText(text, Charsets.UTF_8)
                "Downloads/ShellKit_Logs/$safeName"
            }.getOrNull()
        }
        val msg = if (savedPath != null) {
            "Saved log to $savedPath"
        } else {
            "Could not save log to Downloads — use Share to export .txt."
        }
        statusBanner = msg
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    private fun sharePlainText(subject: String, text: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(intent, subject))
    }

    private fun resolveDump(uri: Uri): SelectedDump {
        val doc = DocumentFile.fromSingleUri(this, uri)
        return SelectedDump(
            uri = uri,
            displayName = doc?.name ?: (uri.lastPathSegment ?: "Selected dump"),
            sizeBytes = doc?.length() ?: 0L,
        )
    }

    private fun openGameIssueReport() {
        val gameHint = pipelineState.unsupportedReport?.gameName?.takeIf { it.isNotBlank() }
            ?: pipelineState.completedTitleId?.takeIf { it.isNotBlank() }
            ?: ""
        val logText = if (hasLogs) runCatching { buildLogger.exportText() }.getOrDefault("") else ""
        val editionLabel = if (BuildConfig.PNK_ONLY) "PNK-Only" else "Full"
        val url = SupportReporter.buildGameBugIssueUrl(
            gameHint = gameHint,
            deviceModel = android.os.Build.MODEL ?: "",
            androidVersion = android.os.Build.VERSION.RELEASE ?: "",
            logExcerpt = logText,
            appVersion = "v${BuildConfig.VERSION_NAME} ($editionLabel)",
        )
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            copyGameIssueTemplate()
        }
    }

    private fun copyGameIssueTemplate() {
        val gameHint = pipelineState.unsupportedReport?.gameName?.takeIf { it.isNotBlank() }
            ?: pipelineState.completedTitleId?.takeIf { it.isNotBlank() }
            ?: ""
        val logText = if (hasLogs) runCatching { buildLogger.exportText() }.getOrDefault("") else ""
        val editionLabel = if (BuildConfig.PNK_ONLY) "PNK-Only" else "Full"
        val body = SupportReporter.buildGameBugTemplate(
            gameHint = gameHint,
            deviceModel = android.os.Build.MODEL ?: "",
            androidVersion = android.os.Build.VERSION.RELEASE ?: "",
            logExcerpt = logText,
            appVersion = "v${BuildConfig.VERSION_NAME} ($editionLabel)",
        )
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("ShellKit Game Report", body))
        val msg = "Issue template copied. Paste it at github.com/delusional-png/shellkit/issues/new"
        statusBanner = msg
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    private fun privateProfileDir(titleId: String): File {
        val tid = titleId.trim().uppercase().ifEmpty { "UNKNOWN" }
        return File(filesDir, "profiles/$tid").apply { mkdirs() }
    }

    private fun resolvePublicProfileDir(titleId: String): File {
        val tid = titleId.trim().uppercase().ifEmpty { "UNKNOWN" }
        val publicDownloads = runCatching {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        }.getOrNull()
        val candidate = if (publicDownloads != null) {
            File(publicDownloads, "ShellKit_Profiles/$tid")
        } else {
            File(filesDir, "profiles/$tid")
        }
        return if (runCatching { candidate.mkdirs(); candidate.canWrite() }.getOrDefault(false)) {
            candidate
        } else {
            File(filesDir, "profiles/$tid").apply { mkdirs() }
        }
    }

    /**
     * Hydrates any previously extracted `*-profile.zip` archives from History (`EXPORTED_PNK`)
     * into app-private `filesDir/profiles/<TID>/` so both older History extractions and newly
     * extracted profiles always show up in the PNK tab regardless of Android Scoped Storage.
     */
    private fun hydrateProfilesFromHistoryZips() {
        val zipDir = cacheTracker.dirFor(CacheCategory.EXPORTED_PNK)
        if (!zipDir.isDirectory) return
        val zips = zipDir.listFiles()?.filter { it.isFile && it.name.endsWith(".zip", ignoreCase = true) } ?: return
        val tidRegex = Regex("^games/([0-9A-Fa-f]{16})/(.+)$")
        for (zipFile in zips.sortedBy { it.lastModified() }) {
            runCatching {
                ZipInputStream(FileInputStream(zipFile)).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory) {
                            val norm = entry.name.replace('\\', '/').trimStart('/')
                            val m = tidRegex.matchEntire(norm)
                            if (m != null) {
                                val tid = m.groupValues[1].uppercase()
                                val relName = m.groupValues[2]
                                if (!relName.contains("..") && !relName.contains('/')) {
                                    val targetDir = File(filesDir, "profiles/$tid")
                                    val targetFile = File(targetDir, relName)
                                    if (!targetFile.isFile || targetFile.length() == 0L) {
                                        val buf = ByteArray(16 * 1024)
                                        val baos = java.io.ByteArrayOutputStream()
                                        var total = 0L
                                        val maxEntry = 16L * 1024L * 1024L
                                        var oversized = false
                                        while (true) {
                                            val n = zis.read(buf)
                                            if (n <= 0) break
                                            total += n
                                            if (total > maxEntry) {
                                                oversized = true
                                                break
                                            }
                                            baos.write(buf, 0, n)
                                        }
                                        if (!oversized) {
                                            targetDir.mkdirs()
                                            targetFile.writeBytes(baos.toByteArray())
                                        }
                                    }
                                }
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            }
        }
    }

    private fun pushProfileInTermux(titleId: String, exportDir: String?) {
        if (BuildConfig.PNK_ONLY) return
        val folder = exportDir?.takeIf { it.isNotBlank() } ?: resolvePublicProfileDir(titleId).absolutePath
        val (_, msg) = TermuxHandoff.launchOrCopy(
            context = this,
            titleId = titleId,
            exportFolderOnSdcard = folder,
            forkRepo = forkRepo.trim().ifEmpty { TermuxHandoff.DEFAULT_FORK_REPO },
            autoBuildTestApk = autoBuildTestApk,
        )
        statusBanner = msg
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    private fun shareExportedFile(file: File, chooserTitle: String, mimeType: String = "application/zip") {
        if (!file.exists()) {
            statusBanner = "File not found: ${file.name}"
            return
        }
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, chooserTitle))
    }

    private fun copyAiFixPrompt() {
        val gameHint = pipelineState.unsupportedReport?.gameName?.takeIf { it.isNotBlank() }
            ?: pipelineState.completedTitleId?.takeIf { it.isNotBlank() }
            ?: ""
        val logText = if (hasLogs) runCatching { buildLogger.exportText() }.getOrDefault("") else ""
        val activePacks = toolPacks.filter { it.enabled }.map { it.name }
        val prompt = SupportReporter.buildAiFixPrompt(
            gameHint = gameHint,
            errorSummary = pipelineState.errorSummary.orEmpty(),
            logText = logText,
            activeToolPacks = activePacks,
            workerCount = workerCount,
            report = pipelineState.unsupportedReport,
        )
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("ShellKit AI Fix Prompt", prompt))
        val msg = "AI Fix Prompt copied! Paste into any AI to generate a Fix .zip, then import in Shaders tab."
        statusBanner = msg
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    private fun exportedKitsStoreDir(): File =
        File(filesDir, "shellkit_store/exported_kits").apply { mkdirs() }

    private fun resolvePublicKitsRoot(): File? {
        val publicDownloads = runCatching {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        }.getOrNull() ?: return null
        val root = File(publicDownloads, "ShellKit_Kits")
        return if (runCatching { root.mkdirs(); root.canWrite() }.getOrDefault(false)) root else null
    }

    private fun pruneStalePrivateProfiles() {
        val privateRoot = File(filesDir, "profiles")
        if (!privateRoot.isDirectory) return
        val activeTids = HashSet<String>()
        for (entry in historyStore.listEntries()) {
            val tid = entry.titleId.trim().uppercase()
            if (tid.length == 16) activeTids += tid
        }
        val zipDir = cacheTracker.dirFor(CacheCategory.EXPORTED_PNK)
        val tidRegex = Regex("([0-9A-Fa-f]{16})")
        zipDir.listFiles()?.forEach { f ->
            if (f.isFile && f.name.endsWith(".zip", ignoreCase = true)) {
                tidRegex.find(f.name)?.groupValues?.getOrNull(1)?.uppercase()?.let { activeTids += it }
            }
        }
        privateRoot.listFiles()?.forEach { dir ->
            if (dir.isDirectory) {
                val tid = dir.name.trim().uppercase()
                if (tid !in activeTids) {
                    runCatching { dir.deleteRecursively() }
                }
            }
        }
    }

    private fun refreshKitsState() {
        val skipPrune = pipelineState.isRunning
        lifecycleScope.launch {
            val (profiles, kits) = withContext(Dispatchers.IO) {
                if (!skipPrune) {
                    pruneStalePrivateProfiles()
                }
                hydrateProfilesFromHistoryZips()
                val roots = mutableListOf<File>()
                roots += File(filesDir, "profiles")
                runCatching {
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                }.getOrNull()?.let { roots += File(it, "ShellKit_Profiles") }
                val foundProfiles = KitExporter.discoverProfiles(roots)
                val foundKits = KitExporter.listExportedKits(exportedKitsStoreDir(), resolvePublicKitsRoot())
                foundProfiles to foundKits
            }
            discoveredProfiles = profiles
            exportedKits = kits
        }
    }

    private fun exportAndSavePnkByTitleId(titleId: String, shareAfter: Boolean = true) {
        if (kitExportBusy) return
        val tid = titleId.trim().uppercase()
        kitExportBusy = true
        statusBanner = "Packaging PNK kit for $tid..."
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    hydrateProfilesFromHistoryZips()
                    val roots = mutableListOf<File>()
                    roots += File(filesDir, "profiles")
                    runCatching {
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                    }.getOrNull()?.let { roots += File(it, "ShellKit_Profiles") }
                    val profile = KitExporter.discoverProfiles(roots)
                        .firstOrNull { it.titleId.equals(tid, ignoreCase = true) }
                        ?: error("Extracted profile not found for $tid.")
                    val pubRoot = resolvePublicKitsRoot()
                    val pubSub = pubRoot?.let { File(it, "pnk-kits") }
                    KitExporter.exportPnkV1Kit(
                        profileDir = File(profile.dirPath),
                        outputDir = exportedKitsStoreDir(),
                        publicCopyDir = pubSub,
                        options = KitExportOptions(fpsCapMode = selectedFpsCapMode),
                    )
                }
            }
            kitExportBusy = false
            result.onSuccess { res ->
                val loc = res.publicCopyPath ?: res.outputFile.absolutePath
                lastKitResultMessage = "${res.summary}\nSaved: $loc\nSHA-256: ${res.sha256.take(16)}..."
                statusBanner = "Saved ${res.outputFile.name}"
                Toast.makeText(this@MainActivity, "Saved ${res.outputFile.name}", Toast.LENGTH_SHORT).show()
                refreshKitsState()
                if (shareAfter) {
                    shareExportedFile(res.outputFile, "Save / Share PNK Kit")
                }
            }.onFailure { err ->
                val msg = "Failed to export PNK: ${err.message ?: err.javaClass.simpleName}"
                lastKitResultMessage = msg
                statusBanner = msg
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun exportKitFromProfile(
        profile: DiscoveredProfile,
        options: KitExportOptions,
        format: KitFormat,
    ) {
        if (kitExportBusy) return
        kitExportBusy = true
        lastKitResultMessage = "Exporting ${format.label} for ${profile.name}..."
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val pubRoot = resolvePublicKitsRoot()
                    val pubSub = pubRoot?.let {
                        File(it, if (format == KitFormat.PNK_V1) "pnk-kits" else "build-kits")
                    }
                    when (format) {
                        KitFormat.BUILD_KIT -> KitExporter.exportUnsignedBuildKit(
                            profileDir = File(profile.dirPath),
                            outputDir = exportedKitsStoreDir(),
                            publicCopyDir = pubSub,
                            options = options,
                        )
                        KitFormat.PNK_V1 -> KitExporter.exportPnkV1Kit(
                            profileDir = File(profile.dirPath),
                            outputDir = exportedKitsStoreDir(),
                            publicCopyDir = pubSub,
                            options = options,
                        )
                    }
                }
            }
            kitExportBusy = false
            result.onSuccess { res ->
                val loc = res.publicCopyPath ?: res.outputFile.absolutePath
                val warnSuffix = if (res.warnings.isNotEmpty()) " Note: ${res.warnings.first()}" else ""
                lastKitResultMessage = "${res.summary}\nSaved: $loc\nSHA-256: ${res.sha256.take(16)}...$warnSuffix"
                statusBanner = "Exported ${res.outputFile.name}"
                refreshKitsState()
            }.onFailure { err ->
                lastKitResultMessage = "Export failed: ${err.message ?: err.javaClass.simpleName}"
                statusBanner = lastKitResultMessage
            }
        }
    }

    private fun exportBothKitsFromProfile(
        profile: DiscoveredProfile,
        options: KitExportOptions,
    ) {
        if (kitExportBusy) return
        kitExportBusy = true
        lastKitResultMessage = "Exporting Build Kit + PNK v1 for ${profile.name}..."
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val pubRoot = resolvePublicKitsRoot()
                    val bk = KitExporter.exportUnsignedBuildKit(
                        profileDir = File(profile.dirPath),
                        outputDir = exportedKitsStoreDir(),
                        publicCopyDir = pubRoot?.let { File(it, "build-kits") },
                        options = options,
                    )
                    val pnk = KitExporter.exportPnkV1Kit(
                        profileDir = File(profile.dirPath),
                        outputDir = exportedKitsStoreDir(),
                        publicCopyDir = pubRoot?.let { File(it, "pnk-kits") },
                        options = options,
                    )
                    bk to pnk
                }
            }
            kitExportBusy = false
            result.onSuccess { (bk, pnk) ->
                lastKitResultMessage =
                    "Exported & verified BOTH formats for ${profile.name} (${profile.titleId}):\n" +
                    "• Build Kit: ${bk.publicCopyPath ?: bk.outputFile.name}\n" +
                    "• PNK v1: ${pnk.publicCopyPath ?: pnk.outputFile.name}"
                statusBanner = "Exported Build Kit + PNK v1 for ${profile.titleId}"
                refreshKitsState()
            }.onFailure { err ->
                lastKitResultMessage = "Export failed: ${err.message ?: err.javaClass.simpleName}"
                statusBanner = lastKitResultMessage
            }
        }
    }

    private fun convertPnkFileToBuildKit(
        pnkFile: File,
        options: KitExportOptions,
        deleteSourceAfter: Boolean = false,
    ) {
        if (kitExportBusy) {
            if (deleteSourceAfter) pnkFile.delete()
            return
        }
        kitExportBusy = true
        lastKitResultMessage = "Converting ${pnkFile.name} to Build Kit (.zip)..."
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    runCatching {
                        val pubRoot = resolvePublicKitsRoot()
                        KitExporter.convertPnkToUnsignedBuildKit(
                            pnkFile = pnkFile,
                            outputDir = exportedKitsStoreDir(),
                            publicCopyDir = pubRoot?.let { File(it, "build-kits") },
                            options = options,
                        )
                    }
                } finally {
                    if (deleteSourceAfter) pnkFile.delete()
                }
            }
            kitExportBusy = false
            result.onSuccess { res ->
                val loc = res.publicCopyPath ?: res.outputFile.absolutePath
                val warnSuffix = if (res.warnings.isNotEmpty()) "\nNote: ${res.warnings.joinToString(" ")}" else ""
                lastKitResultMessage = "Converted ${pnkFile.name} -> ${res.outputFile.name}\nSaved: $loc\nSHA-256: ${res.sha256.take(16)}...$warnSuffix"
                statusBanner = "Converted to ${res.outputFile.name}"
                refreshKitsState()
            }.onFailure { err ->
                lastKitResultMessage = "Conversion failed: ${err.message ?: err.javaClass.simpleName}"
                statusBanner = lastKitResultMessage
            }
        }
    }

    private fun verifyExportedKit(item: ExportedKitItem) {
        if (kitExportBusy) return
        kitExportBusy = true
        lifecycleScope.launch {
            val report = withContext(Dispatchers.IO) {
                when (item.format) {
                    KitFormat.BUILD_KIT -> KitExporter.verifyUnsignedBuildKit(item.file)
                    KitFormat.PNK_V1 -> KitExporter.verifyPnkV1Kit(item.file)
                }
            }
            kitExportBusy = false
            kitVerifyReport = report
            statusBanner = report.summary
        }
    }

    private fun deleteExportedKit(item: ExportedKitItem) {
        runCatching { item.file.delete() }
        item.publicPath?.let { runCatching { File(it).delete() } }
        statusBanner = "Deleted ${item.file.name}"
        refreshKitsState()
    }

    private fun installCrashHandler() {
        if (crashHandlerInstalled) return
        crashHandlerInstalled = true
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val detail = buildString {
                    appendLine("Thread: ${thread.name}")
                    appendLine("Error: ${throwable.javaClass.name}: ${throwable.message.orEmpty()}")
                    appendLine(throwable.stackTraceToString().take(8000))
                }
                buildLogger.recordCrash("uncaught", detail)
            }
            prev?.uncaughtException(thread, throwable)
        }
    }

    private fun checkPreviousCrashAndExitReasons() {
        val logsDir = cacheTracker.dirFor(CacheCategory.BUILD_LOGS)
        val faultFile = File(logsDir, "native-fault.tmp")
        if (faultFile.isFile && faultFile.length() > 0L) {
            val faultText = runCatching { faultFile.readText(Charsets.UTF_8).trim() }.getOrDefault("")
            if (faultText.isNotEmpty()) {
                buildLogger.recordCrash("native-fault", faultText.take(8000))
                statusBanner = "Previous run hit a native fault — saved to Build Logs."
            }
            runCatching { faultFile.delete() }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                val am = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
                val reasons = am.getHistoricalProcessExitReasons(packageName, 0, 5)
                val latest = reasons.firstOrNull() ?: return
                val lastSeenTs = prefs.getLong("last_exit_reason_ts", 0L)
                if (latest.timestamp <= lastSeenTs) return
                prefs.edit().putLong("last_exit_reason_ts", latest.timestamp).apply()

                // Ignore routine OS background cleanup of an idle cached process (not an active OOM crash).
                if (latest.reason == ApplicationExitInfo.REASON_LOW_MEMORY &&
                    latest.importance >= ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
                ) {
                    return
                }

                val reasonLabel = when (latest.reason) {
                    ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY (Out of RAM)"
                    ApplicationExitInfo.REASON_CRASH -> "CRASH (App Exception)"
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE (Native Signal)"
                    ApplicationExitInfo.REASON_ANR -> "ANR (Not Responding)"
                    ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED (Killed by OS)"
                    ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
                    else -> null
                } ?: return

                val rssMb = latest.rss / 1024L
                val pssMb = latest.pss / 1024L
                val report = buildString {
                    appendLine("Android recorded an unexpected exit on the previous run:")
                    appendLine("Reason: $reasonLabel (code=${latest.reason}, status=${latest.status}, importance=${latest.importance})")
                    appendLine("Memory at exit: RSS=${rssMb} MB, PSS=${pssMb} MB")
                    if (!latest.description.isNullOrBlank()) {
                        appendLine("Description: ${latest.description}")
                    }
                    runCatching {
                        latest.traceInputStream?.bufferedReader()?.use { it.readText() }
                    }.getOrNull()?.takeIf { it.isNotBlank() }?.let { trace ->
                        appendLine("--- System Trace ---")
                        appendLine(trace.take(6000))
                    }
                }
                buildLogger.recordCrash("exit", report)
                statusBanner = "Previous run closed ($reasonLabel, ~${rssMb} MB RAM) — saved to Build Logs."
            }
        }
    }

    companion object {
        @Volatile
        private var crashHandlerInstalled = false
    }
}
