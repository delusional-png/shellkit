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
import androidx.core.content.FileProvider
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
import dev.shellkit.app.engine.DumpFormat
import dev.shellkit.app.engine.DumpInspector
import dev.shellkit.app.engine.NativeBridge
import dev.shellkit.app.engine.PnkBuildSpec
import dev.shellkit.app.engine.PnkPacker
import dev.shellkit.app.engine.PythonBridge
import dev.shellkit.app.engine.ShaderExtractor
import dev.shellkit.app.service.BuildForegroundService
import dev.shellkit.app.service.NotificationHelper
import dev.shellkit.app.ui.SelectedDump
import dev.shellkit.app.ui.ShellKitApp
import dev.shellkit.app.ui.theme.ShellKitTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {

    private lateinit var keyVault: KeyVault
    private lateinit var cacheTracker: CacheTracker
    private lateinit var buildLogger: BuildLogger
    private lateinit var toolPackManager: ToolPackManager
    private lateinit var soundEngine: SoundEngine

    private var keyStatus by mutableStateOf(KeyVault(File("")).status())
    private var storageSnapshot by mutableStateOf(CacheTracker(File(""), File("")).scan())
    private var pipelineState by mutableStateOf(PipelineRunState(isPreviewMode = false))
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

        PythonBridge.ensureStarted(this)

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
                    onStartPipeline = { runRealPipeline(verifyOnly = false) },
                    onVerifyDumpOnly = { runRealPipeline(verifyOnly = true) },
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
                    onShareCompletedPnk = { fileName -> shareExportedPnk(fileName) },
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

    private fun runRealPipeline(verifyOnly: Boolean) {
        val dump = baseDump ?: return
        lifecycleScope.launch {
            buildLogger.startNewRun(if (verifyOnly) "verify-${dump.displayName}" else dump.displayName)
            appendLog(LogLevel.INFO, "engine", "Native backend: ${NativeBridge.backendLabel}")
            appendLog(LogLevel.INFO, "python", "Embedded runtime: ${PythonBridge.runtimeLabel()}")
            val activePackNames = toolPackManager.activePacks().map { it.name }
            if (activePackNames.isNotEmpty()) {
                appendLog(LogLevel.INFO, "tool-pack", "Active custom packs: ${activePackNames.joinToString(", ")}")
            }

            val steps = StepId.entries.map { PipelineStepState(it) }.toMutableList()
            pipelineState = PipelineRunState(
                isRunning = true,
                isPreviewMode = false,
                targetLabel = dump.displayName,
                steps = steps.toList(),
            )

            // Step 1: Streaming ROM dump integrity verification
            val t0 = System.currentTimeMillis()
            BuildForegroundService.updateProgress(
                this@MainActivity,
                if (verifyOnly) "Verifying ${dump.displayName}" else "Building ${dump.displayName}",
                "1/6: Verify Dump Integrity",
                0,
                steps.size,
            )
            steps[0] = steps[0].copy(status = StepStatus.RUNNING, detail = "Streaming header & NCA SHA-256...", progress = 0f)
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
                steps[0] = steps[0].copy(status = StepStatus.FAILED, detail = err, progress = null, durationMs = dur0)
                appendLog(LogLevel.ERROR, "integrity", err)
                integrity?.ncaResults?.filter { !it.passed }?.forEach { bad ->
                    appendLog(LogLevel.ERROR, "nca", "${bad.name}: ${bad.note}")
                }
                pipelineState = pipelineState.copy(isRunning = false, steps = steps.toList(), errorSummary = err)
                BuildForegroundService.stop(this@MainActivity)
                soundEngine.play(SoundCue.BUILD_ERROR)
                NotificationHelper.showResultNotification(this@MainActivity, "Dump Verification Failed", err)
                storageSnapshot = cacheTracker.scan()
                statusBanner = err
                return@launch
            }

            steps[0] = steps[0].copy(status = StepStatus.COMPLETED, detail = integrity.summary, progress = null, durationMs = dur0)
            appendLog(LogLevel.INFO, "integrity", "${integrity.format.label}: ${integrity.summary}")
            pipelineState = pipelineState.copy(steps = steps.toList())
            soundEngine.play(SoundCue.STEP_DONE)

            if (verifyOnly) {
                BuildForegroundService.stop(this@MainActivity)
                pipelineState = pipelineState.copy(isRunning = false)
                storageSnapshot = cacheTracker.scan()
                soundEngine.play(SoundCue.BUILD_COMPLETE)
                NotificationHelper.showResultNotification(this@MainActivity, "Dump Verified", integrity.summary)
                statusBanner = integrity.summary
                return@launch
            }

            // Step 2: Prepare / Reuse .nup
            val t1 = System.currentTimeMillis()
            BuildForegroundService.updateProgress(this@MainActivity, "Building ${dump.displayName}", "2/6: Prepare .nup Source", 1, steps.size)
            val nupMsg = if (integrity.format == DumpFormat.NUP_ARCHIVE) {
                "Reusing .nup directly in place (0 B copied)"
            } else {
                "Using low-storage streaming source (${integrity.format.label})"
            }
            steps[1] = steps[1].copy(status = StepStatus.RUNNING, detail = nupMsg)
            pipelineState = pipelineState.copy(steps = steps.toList())
            delay(120)
            steps[1] = steps[1].copy(status = StepStatus.COMPLETED, durationMs = System.currentTimeMillis() - t1)
            appendLog(LogLevel.INFO, "nup", nupMsg)
            pipelineState = pipelineState.copy(steps = steps.toList())
            soundEngine.play(SoundCue.STEP_DONE)

            // Step 3: Survey & Support Gate
            val t2 = System.currentTimeMillis()
            BuildForegroundService.updateProgress(this@MainActivity, "Building ${dump.displayName}", "3/6: Survey ExeFS & --heads", 2, steps.size)
            steps[2] = steps[2].copy(status = StepStatus.RUNNING, detail = "Inspecting engine & archive markers...")
            pipelineState = pipelineState.copy(steps = steps.toList())

            val survey = withContext(Dispatchers.IO) {
                if (integrity.format == DumpFormat.NUP_ARCHIVE) {
                    contentResolver.openInputStream(dump.uri)?.use { stream ->
                        DumpInspector.surveyNupArchive(dump.displayName, stream, activePackNames)
                    }
                } else {
                    DumpInspector.classifyEntries(
                        fileName = dump.displayName,
                        entryNames = integrity.ncaResults.map { it.name },
                        activeToolPacks = activePackNames,
                    )
                }
            } ?: return@launch

            val dur2 = System.currentTimeMillis() - t2
            val resolvedTitleId = integrity.detectedTitleId ?: survey.titleId
            if (!survey.supported) {
                val reason = survey.unsupportedReason ?: "Title format is not supported yet."
                steps[2] = steps[2].copy(status = StepStatus.UNSUPPORTED, detail = reason, durationMs = dur2)
                appendLog(LogLevel.WARN, "survey", "Unsupported title ($resolvedTitleId): $reason")
                val report = UnsupportedReportInput(
                    gameName = survey.gameName,
                    titleId = resolvedTitleId,
                    gameVersion = survey.gameVersion,
                    buildId = survey.buildId,
                    detectedEngine = survey.engineFamily,
                    reason = reason,
                    integrityPassed = true,
                    activeToolPacks = activePackNames,
                    logExcerpt = buildLogger.exportText(),
                )
                pipelineState = pipelineState.copy(isRunning = false, steps = steps.toList(), unsupportedReport = report)
                BuildForegroundService.stop(this@MainActivity)
                soundEngine.play(SoundCue.BUILD_ERROR)
                NotificationHelper.showResultNotification(this@MainActivity, "Title Not Supported Yet", reason)
                storageSnapshot = cacheTracker.scan()
                statusBanner = "Not supported yet. Tap Request Support to submit a sanitized report."
                return@launch
            }

            val surveyMsg = "Engine: ${survey.engineFamily} | TitleID: $resolvedTitleId | Version: ${survey.gameVersion}"
            steps[2] = steps[2].copy(status = StepStatus.COMPLETED, detail = surveyMsg, durationMs = dur2)
            appendLog(LogLevel.INFO, "survey", surveyMsg)
            pipelineState = pipelineState.copy(steps = steps.toList())
            soundEngine.play(SoundCue.STEP_DONE)

            // Step 4: In-Place Low-Storage Shader Extraction (Chaquopy Python + Custom Tool Packs)
            val t3 = System.currentTimeMillis()
            BuildForegroundService.updateProgress(this@MainActivity, "Building ${dump.displayName}", "4/6: Extract Shaders In Place", 3, steps.size)
            steps[3] = steps[3].copy(status = StepStatus.RUNNING, detail = "Running shader extraction...", progress = 0f)
            pipelineState = pipelineState.copy(steps = steps.toList())

            val packsDir = File(filesDir, "shellkit_store/tool_packs").absolutePath
            val shaderRes = withContext(Dispatchers.IO) {
                val pyResult = if (activePackNames.isNotEmpty() || dump.uri.scheme == "file") {
                    val path = dump.uri.path ?: ""
                    PythonBridge.runShaderSplit(path, survey.engineFamily, packsDir, activePackNames)
                } else {
                    null
                }
                pyResult ?: if (integrity.format == DumpFormat.NUP_ARCHIVE) {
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
            steps[3] = steps[3].copy(
                status = StepStatus.COMPLETED,
                detail = shaderRes.notes,
                progress = null,
                durationMs = System.currentTimeMillis() - t3,
            )
            appendLog(LogLevel.INFO, "shaders", shaderRes.notes)
            pipelineState = pipelineState.copy(steps = steps.toList())
            soundEngine.play(SoundCue.STEP_DONE)

            // Step 5: Pack & Validate strict .pnk v1
            val t4 = System.currentTimeMillis()
            BuildForegroundService.updateProgress(this@MainActivity, "Building ${dump.displayName}", "5/6: Pack & Validate .pnk v1", 4, steps.size)
            steps[4] = steps[4].copy(status = StepStatus.RUNNING, detail = "Writing kit.toml (STORED) & SHA-256 digests...")
            pipelineState = pipelineState.copy(steps = steps.toList())

            val outDir = cacheTracker.dirFor(CacheCategory.EXPORTED_PNK)
            val pnkFileName = "${resolvedTitleId}-${survey.gameVersion}.pnk"
            val pnkFile = File(outDir, pnkFileName)

            val verify = withContext(Dispatchers.IO) {
                val spec = PnkBuildSpec(
                    titleId = resolvedTitleId,
                    gameName = survey.gameName,
                    gameVersion = survey.gameVersion,
                    buildId = survey.buildId,
                    engineFamily = survey.engineFamily,
                    romfsMarker = survey.romfsMarker,
                    shaderIndexTsv = shaderRes.indexTsv,
                )
                val packed = PnkPacker.pack(spec, pnkFile)
                if (packed.isFailure) {
                    null to (packed.exceptionOrNull()?.message ?: "Packing failed.")
                } else {
                    PnkPacker.verifyPnk(pnkFile) to null
                }
            }

            val verifyResult = verify.first
            if (verifyResult == null || !verifyResult.passed) {
                val err = verify.second ?: verifyResult?.summary ?: ".pnk verification failed."
                steps[4] = steps[4].copy(status = StepStatus.FAILED, detail = err, durationMs = System.currentTimeMillis() - t4)
                appendLog(LogLevel.ERROR, "pnk", err)
                pipelineState = pipelineState.copy(isRunning = false, steps = steps.toList(), errorSummary = err)
                BuildForegroundService.stop(this@MainActivity)
                soundEngine.play(SoundCue.BUILD_ERROR)
                NotificationHelper.showResultNotification(this@MainActivity, ".pnk Verification Failed", err)
                storageSnapshot = cacheTracker.scan()
                return@launch
            }

            steps[4] = steps[4].copy(
                status = StepStatus.COMPLETED,
                detail = "${verifyResult.summary} (${formatBytes(verifyResult.archiveSizeBytes)})",
                durationMs = System.currentTimeMillis() - t4,
            )
            appendLog(LogLevel.INFO, "pnk", "Exported $pnkFileName (${formatBytes(verifyResult.archiveSizeBytes)})")
            pipelineState = pipelineState.copy(steps = steps.toList())
            soundEngine.play(SoundCue.STEP_DONE)

            // Step 6: Finalize & Optional Auto-Clean Cache
            val t5 = System.currentTimeMillis()
            BuildForegroundService.updateProgress(this@MainActivity, "Building ${dump.displayName}", "6/6: Export & Cache Cleanup", 5, steps.size)
            steps[5] = steps[5].copy(status = StepStatus.RUNNING, detail = "Finalizing export...")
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

            BuildForegroundService.stop(this@MainActivity)
            pipelineState = pipelineState.copy(isRunning = false, steps = steps.toList(), completedPnkName = pnkFileName)
            storageSnapshot = cacheTracker.scan()
            soundEngine.play(SoundCue.BUILD_COMPLETE)
            NotificationHelper.showResultNotification(
                this@MainActivity,
                "ShellKit .pnk Ready",
                "$pnkFileName (${formatBytes(verifyResult.archiveSizeBytes)}) verified and ready to import.",
            )
            statusBanner = cleanNote
        }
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
