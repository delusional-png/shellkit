package dev.shellkit.app

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.StatFs
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.lifecycleScope
import dev.shellkit.app.audio.SoundCue
import dev.shellkit.app.audio.SoundEngine
import dev.shellkit.app.data.BuildLogger
import dev.shellkit.app.data.CacheCategory
import dev.shellkit.app.data.CacheTracker
import dev.shellkit.app.data.KeyVault
import dev.shellkit.app.data.LogEntry
import dev.shellkit.app.data.LogLevel
import dev.shellkit.app.data.PipelineRunState
import dev.shellkit.app.data.PipelineStepState
import dev.shellkit.app.data.StepId
import dev.shellkit.app.data.StepStatus
import dev.shellkit.app.data.SupportReporter
import dev.shellkit.app.data.ToolPackInfo
import dev.shellkit.app.data.ToolPackManager
import dev.shellkit.app.data.UnsupportedReportInput
import dev.shellkit.app.data.formatBytes
import dev.shellkit.app.service.BuildForegroundService
import dev.shellkit.app.service.NotificationHelper
import dev.shellkit.app.ui.SelectedDump
import dev.shellkit.app.ui.ShellKitApp
import dev.shellkit.app.ui.theme.ShellKitTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity() {

    private lateinit var keyVault: KeyVault
    private lateinit var cacheTracker: CacheTracker
    private lateinit var buildLogger: BuildLogger
    private lateinit var toolPackManager: ToolPackManager
    private lateinit var soundEngine: SoundEngine

    private var keyStatus by mutableStateOf(KeyVault(File("")).status())
    private var storageSnapshot by mutableStateOf(CacheTracker(File(""), File("")).scan())
    private var pipelineState by mutableStateOf(PipelineRunState())
    private var logEntries by mutableStateOf<List<LogEntry>>(emptyList())
    private var toolPacks by mutableStateOf<List<ToolPackInfo>>(emptyList())
    private var baseDump by mutableStateOf<SelectedDump?>(null)
    private var updateDump by mutableStateOf<SelectedDump?>(null)
    private var soundMuted by mutableStateOf(false)
    private var autoCleanCache by mutableStateOf(true)
    private var showTour by mutableStateOf(false)
    private var statusBanner by mutableStateOf<String?>(null)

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
                soundEngine.play(SoundCue.STEP_DONE)
                "Imported prod.keys (${result.validKeyCount} keys verified)."
            } else {
                soundEngine.play(SoundCue.BUILD_ERROR)
                result.errorMessage ?: "Could not validate prod.keys."
            }
        }
    }

    private val pickBaseLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            baseDump = resolveDump(uri)
            statusBanner = null
        }
    }

    private val pickUpdateLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            updateDump = resolveDump(uri)
            statusBanner = null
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
            statusBanner = result.fold(
                onSuccess = {
                    soundEngine.play(SoundCue.STEP_DONE)
                    "Imported tool pack: ${it.name} (${formatBytes(it.sizeBytes)})."
                },
                onFailure = {
                    soundEngine.play(SoundCue.BUILD_ERROR)
                    it.message ?: "Failed to import tool pack."
                }
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        keyVault = KeyVault(File(filesDir, "vault"))
        cacheTracker = CacheTracker(
            cacheRoot = File(cacheDir, "shellkit_work"),
            filesRoot = File(filesDir, "shellkit_store"),
            freeSpaceProvider = {
                val stat = StatFs(filesDir.absolutePath)
                stat.availableBytes to stat.totalBytes
            }
        )
        buildLogger = BuildLogger(cacheTracker.dirFor(CacheCategory.BUILD_LOGS))
        toolPackManager = ToolPackManager(
            packsDir = File(filesDir, "shellkit_store/tool_packs"),
            loadEnabledIds = { prefs.getStringSet("enabled_tool_packs", emptySet()) ?: emptySet() },
            saveEnabledIds = { set -> prefs.edit().putStringSet("enabled_tool_packs", set).apply() },
        )
        soundEngine = SoundEngine(this)

        soundMuted = prefs.getBoolean("sound_muted", false)
        soundEngine.isMuted = soundMuted
        autoCleanCache = prefs.getBoolean("auto_clean_cache", true)
        showTour = !prefs.getBoolean("tour_completed", false)
        keyStatus = keyVault.status()
        storageSnapshot = cacheTracker.scan()
        toolPacks = toolPackManager.listPacks()

        requestNotificationPermissionIfNeeded()

        setContent {
            ShellKitTheme {
                ShellKitApp(
                    keyStatus = keyStatus,
                    storage = storageSnapshot,
                    pipeline = pipelineState,
                    logEntries = logEntries,
                    toolPacks = toolPacks,
                    baseDump = baseDump,
                    updateDump = updateDump,
                    soundMuted = soundMuted,
                    autoCleanCache = autoCleanCache,
                    showTour = showTour,
                    statusBanner = statusBanner,
                    onFinishTour = {
                        showTour = false
                        prefs.edit().putBoolean("tour_completed", true).apply()
                    },
                    onReplayTour = { showTour = true },
                    onToggleMute = {
                        soundMuted = !soundMuted
                        soundEngine.isMuted = soundMuted
                        prefs.edit().putBoolean("sound_muted", soundMuted).apply()
                    },
                    onToggleAutoClean = { enabled ->
                        autoCleanCache = enabled
                        prefs.edit().putBoolean("auto_clean_cache", enabled).apply()
                    },
                    onPickKeys = { pickKeysLauncher.launch(arrayOf("*/*")) },
                    onPickBaseDump = { pickBaseLauncher.launch(arrayOf("*/*")) },
                    onPickUpdateDump = { pickUpdateLauncher.launch(arrayOf("*/*")) },
                    onClearUpdateDump = { updateDump = null },
                    onRefreshStorage = { storageSnapshot = cacheTracker.scan() },
                    onClearCategory = { category ->
                        val freed = cacheTracker.clearCategory(category)
                        storageSnapshot = cacheTracker.scan()
                        soundEngine.play(SoundCue.CACHE_CLEARED)
                        statusBanner = "Cleared ${category.label} (${formatBytes(freed)} freed)."
                    },
                    onClearAllCache = {
                        val freed = cacheTracker.clearAllCache()
                        storageSnapshot = cacheTracker.scan()
                        soundEngine.play(SoundCue.CACHE_CLEARED)
                        statusBanner = "Cleared temporary cache (${formatBytes(freed)} freed)."
                    },
                    onStartPipeline = { simulateUnsupported -> runSlice2PipelinePreview(simulateUnsupported) },
                    onVerifyDumpOnly = { runIntegrityStepPreview() },
                    onImportToolPack = { pickToolPackLauncher.launch(arrayOf("*/*")) },
                    onToggleToolPack = { id, enabled ->
                        toolPackManager.setEnabled(id, enabled)
                        toolPacks = toolPackManager.listPacks()
                    },
                    onDeleteToolPack = { id ->
                        toolPackManager.deletePack(id)
                        toolPacks = toolPackManager.listPacks()
                        statusBanner = "Removed tool pack: $id"
                    },
                    onResetToolPacks = {
                        val removed = toolPackManager.resetToBuiltIn()
                        toolPacks = toolPackManager.listPacks()
                        statusBanner = "Reset to built-in tools ($removed custom pack(s) removed)."
                    },
                    onCopyLogs = { text -> copyToClipboard("ShellKit Logs", text) },
                    onShareLogs = { text -> sharePlainText("ShellKit Build Log", text) },
                    onRequestSupport = { report ->
                        val url = SupportReporter.buildIssueUrl(report)
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    },
                    onCopyReport = { report ->
                        copyToClipboard("ShellKit Support Report", SupportReporter.buildSanitizedBody(report))
                    },
                )
            }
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

    private fun runIntegrityStepPreview() {
        val dump = baseDump ?: return
        lifecycleScope.launch {
            buildLogger.startNewRun("verify-${dump.displayName}")
            appendLog(LogLevel.INFO, "integrity", "Starting streaming check for ${dump.displayName}")
            val steps = StepId.entries.map { PipelineStepState(it) }.toMutableList()
            steps[0] = steps[0].copy(status = StepStatus.RUNNING, detail = "Streaming header & NCA SHA-256...")
            pipelineState = PipelineRunState(isRunning = true, targetLabel = dump.displayName, steps = steps.toList())
            delay(700)
            steps[0] = steps[0].copy(
                status = StepStatus.COMPLETED,
                detail = "Slice 2 preview complete (native Rust verifier plugs in at Slice 3).",
                durationMs = 700L,
            )
            appendLog(LogLevel.INFO, "integrity", "Preview verification completed cleanly.")
            pipelineState = pipelineState.copy(isRunning = false, steps = steps.toList())
            storageSnapshot = cacheTracker.scan()
            soundEngine.play(SoundCue.STEP_DONE)
            statusBanner = "Integrity preview finished. Native Rust SHA-256 verification lands in Slice 3."
        }
    }

    private fun runSlice2PipelinePreview(simulateUnsupported: Boolean) {
        val dump = baseDump ?: return
        lifecycleScope.launch {
            buildLogger.startNewRun(dump.displayName)
            val activePackNames = toolPackManager.activePacks().map { it.name }
            if (activePackNames.isNotEmpty()) {
                appendLog(LogLevel.INFO, "tool-pack", "Active custom packs: ${activePackNames.joinToString(", ")}")
            }
            val steps = StepId.entries.map { PipelineStepState(it) }.toMutableList()
            pipelineState = PipelineRunState(isRunning = true, targetLabel = dump.displayName, steps = steps.toList())

            for (i in steps.indices) {
                val id = steps[i].id
                BuildForegroundService.updateProgress(
                    this@MainActivity,
                    "Building ${dump.displayName}",
                    "${i + 1}/${steps.size}: ${id.title}",
                    i,
                    steps.size,
                )
                steps[i] = steps[i].copy(status = StepStatus.RUNNING)
                pipelineState = pipelineState.copy(steps = steps.toList())
                appendLog(LogLevel.INFO, id.name.lowercase(), "Running: ${id.title}")
                delay(550)

                if (simulateUnsupported && id == StepId.SURVEY_HEADS) {
                    val reason = "Unsupported custom archive format detected during survey."
                    steps[i] = steps[i].copy(status = StepStatus.UNSUPPORTED, detail = reason, durationMs = 550L)
                    appendLog(LogLevel.WARN, "survey", reason)
                    val report = UnsupportedReportInput(
                        gameName = dump.displayName,
                        titleId = "0100000000000000",
                        gameVersion = "v0",
                        buildId = "pending-slice3",
                        detectedEngine = "custom",
                        reason = reason,
                        integrityPassed = true,
                        activeToolPacks = activePackNames,
                        logExcerpt = buildLogger.exportText(),
                    )
                    pipelineState = pipelineState.copy(
                        isRunning = false,
                        steps = steps.toList(),
                        unsupportedReport = report,
                    )
                    BuildForegroundService.stop(this@MainActivity)
                    soundEngine.play(SoundCue.BUILD_ERROR)
                    NotificationHelper.showResultNotification(
                        this@MainActivity,
                        "Title Not Supported Yet",
                        "${dump.displayName}: tap to open support request.",
                    )
                    storageSnapshot = cacheTracker.scan()
                    return@launch
                }

                steps[i] = steps[i].copy(status = StepStatus.COMPLETED, durationMs = 550L)
                pipelineState = pipelineState.copy(steps = steps.toList())
                soundEngine.play(SoundCue.STEP_DONE)
            }

            BuildForegroundService.stop(this@MainActivity)
            appendLog(LogLevel.INFO, "pipeline", "Slice 2 pipeline flow verified.")
            pipelineState = pipelineState.copy(isRunning = false)
            storageSnapshot = cacheTracker.scan()
            soundEngine.play(SoundCue.BUILD_COMPLETE)
            NotificationHelper.showResultNotification(
                this@MainActivity,
                "ShellKit Build Ready",
                "Pipeline run finished for ${dump.displayName}.",
            )
            statusBanner = "Pipeline preview completed. Native Rust + Python engines connect in Slices 3-4."
        }
    }

    private fun appendLog(level: LogLevel, tag: String, msg: String) {
        buildLogger.log(level, tag, msg)
        logEntries = buildLogger.snapshot()
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        statusBanner = "Copied $label to clipboard."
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
}
