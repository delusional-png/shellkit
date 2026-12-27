package dev.shellkit.app.data

import android.os.Build
import dev.shellkit.app.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class LogLevel { INFO, WARN, ERROR }

data class LogEntry(
    val timestamp: String,
    val level: LogLevel,
    val tag: String,
    val message: String,
) {
    fun formatLine(): String = "[$timestamp] [${level.name}] [$tag] $message"
}

data class SavedBuildLog(
    val fileName: String,
    val sizeBytes: Long,
    val modifiedAtEpochMs: Long,
)

class BuildLogger(private val logsDir: File) {
    private val entries = mutableListOf<LogEntry>()
    private var currentFile: File? = null

    @Synchronized
    fun startNewRun(runLabel: String): File {
        logsDir.mkdirs()
        entries.clear()
        val cleanLabel = redactSensitive(runLabel)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val safeLabel = cleanLabel.replace(Regex("[^A-Za-z0-9._-]"), "_").take(40)
        val file = File(logsDir, "run-$stamp-$safeLabel.log")
        currentFile = file
        log(LogLevel.INFO, "pipeline", "Started run: $cleanLabel")
        log(LogLevel.INFO, "env", environmentSummary())
        return file
    }

    @Synchronized
    fun log(level: LogLevel, tag: String, rawMessage: String): LogEntry {
        val clean = redactSensitive(rawMessage)
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val entry = LogEntry(ts, level, tag, clean)
        entries.add(entry)
        runCatching { currentFile?.appendText(entry.formatLine() + "\n") }
        return entry
    }

    @Synchronized
    fun recordCrash(source: String, detail: String): File {
        logsDir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val safeSrc = source.replace(Regex("[^A-Za-z0-9._-]"), "_").take(24)
        val crashFile = File(logsDir, "crash-$stamp-$safeSrc.log")
        val cleanDetail = redactSensitive(detail)
        val recentTail = if (entries.isNotEmpty()) {
            "\n--- Last ${minOf(entries.size, 30)} build log lines ---\n" +
                entries.takeLast(30).joinToString("\n") { it.formatLine() } + "\n"
        } else {
            ""
        }
        val payload = "[$stamp] [ERROR] [crash:$safeSrc]\n${environmentSummary()}\n$cleanDetail\n$recentTail"
        runCatching { crashFile.writeText(payload, Charsets.UTF_8) }
        runCatching {
            val active = currentFile
            if (active != null && active.isFile) {
                active.appendText("\n$payload")
            }
        }
        return crashFile
    }

    @Synchronized
    fun snapshot(): List<LogEntry> = entries.toList()

    @Synchronized
    fun clearMemory() {
        entries.clear()
    }

    @Synchronized
    fun exportText(levelFilter: LogLevel? = null, query: String = ""): String {
        val q = query.trim().lowercase(Locale.US)
        if (entries.isEmpty()) {
            val latest = savedLogFiles().firstOrNull() ?: return ""
            val raw = runCatching { latest.readText(Charsets.UTF_8) }.getOrDefault("")
            if (levelFilter == null && q.isEmpty()) return raw
            return raw.lineSequence()
                .filter { line -> levelFilter == null || line.contains("[${levelFilter.name}]") }
                .filter { line -> q.isEmpty() || line.lowercase(Locale.US).contains(q) }
                .joinToString("\n")
        }
        return entries
            .filter { levelFilter == null || it.level == levelFilter }
            .filter {
                q.isEmpty() ||
                    it.message.lowercase(Locale.US).contains(q) ||
                    it.tag.lowercase(Locale.US).contains(q)
            }
            .joinToString("\n") { it.formatLine() }
    }

    fun savedLogFiles(): List<File> {
        if (!logsDir.exists()) return emptyList()
        return logsDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".log") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }

    fun listSavedLogs(): List<SavedBuildLog> = savedLogFiles().map { file ->
        SavedBuildLog(
            fileName = file.name,
            sizeBytes = file.length(),
            modifiedAtEpochMs = file.lastModified(),
        )
    }

    fun readSavedLog(fileName: String): String {
        val safeName = File(fileName).name
        if (!safeName.endsWith(".log") || safeName.contains("..")) return ""
        val target = File(logsDir, safeName)
        return if (target.isFile) runCatching { target.readText(Charsets.UTF_8) }.getOrDefault("") else ""
    }

    @Synchronized
    fun deleteSavedLog(fileName: String): Boolean {
        val safeName = File(fileName).name
        if (!safeName.endsWith(".log") || safeName.contains("..")) return false
        val target = File(logsDir, safeName)
        if (currentFile?.name == safeName) {
            currentFile = null
            entries.clear()
        }
        return target.isFile && target.delete()
    }

    @Synchronized
    fun deleteAllSavedLogs(): Int {
        currentFile = null
        entries.clear()
        var deleted = 0
        for (file in savedLogFiles()) {
            if (file.delete()) deleted++
        }
        return deleted
    }

    @Synchronized
    fun copyCurrentLogTo(destFile: File): Boolean {
        val src = currentFile ?: savedLogFiles().firstOrNull() ?: return false
        if (!src.isFile) return false
        return runCatching {
            destFile.parentFile?.mkdirs()
            src.copyTo(destFile, overwrite = true)
            true
        }.getOrDefault(false)
    }

    companion object {
        private val HEX_KEY_ASSIGN = Regex("(?i)([a-z0-9_]+key[a-z0-9_]*\\s*=\\s*)[0-9a-f]{16,64}")
        private val LONG_HEX_SECRET = Regex("(?i)\\b[0-9a-f]{32,64}\\b")
        private val LOCAL_STORAGE_PATH = Regex(
            "(?:/storage/emulated/\\d+|/data/user/\\d+|/data/data|/sdcard|/mnt/media_rw)/[^\\s\"']+"
        )
        private val CONTENT_URI_PATTERN = Regex("content://[^\\s\"']+")
        private val KEY_CONTEXT_PATTERN = Regex("(?i)\\b(prod\\.keys|title\\.keys|master_key|header_key|aes_key|key_area|titlekek)\\b")
        // Redact external Switch dump filenames (.nsp/.xci/.nsz/.xcz) including multi-word names,
        // while keeping internal container entries (.nca, .cnmt, .pak, .bin, .tsv, etc.) intact.
        private val EXTERNAL_DUMP_NAME = Regex(
            "(?i)(^|:\\s*|[\"'/\\\\(])([^:\\r\\n\"'/\\\\|]+?)\\.(nsp|xci|nsz|xcz)(?=\\b|[\\s\"')\\],;:|]|$)"
        )

        fun environmentSummary(): String {
            val edition = if (BuildConfig.PNK_ONLY) "PNK-Only" else "Full"
            val appPart = "ShellKit $edition ${BuildConfig.VERSION_NAME} (code=${BuildConfig.VERSION_CODE}, ${BuildConfig.APPLICATION_ID})"
            val devicePart = runCatching {
                val sdk = Build.VERSION.SDK_INT
                if (sdk <= 0) {
                    "JVM/test"
                } else {
                    val mfg = Build.MANUFACTURER?.trim().orEmpty()
                    val model = Build.MODEL?.trim().orEmpty()
                    val deviceName = when {
                        mfg.isNotEmpty() && model.isNotEmpty() && model.startsWith(mfg, ignoreCase = true) -> model
                        mfg.isNotEmpty() && model.isNotEmpty() -> "$mfg $model"
                        model.isNotEmpty() -> model
                        mfg.isNotEmpty() -> mfg
                        else -> "Android device"
                    }
                    val release = Build.VERSION.RELEASE?.trim().orEmpty().ifEmpty { "?" }
                    val abi = Build.SUPPORTED_ABIS?.firstOrNull()?.takeIf { it.isNotBlank() } ?: "unknown"
                    "$deviceName (Android $release, API $sdk, $abi)"
                }
            }.getOrDefault("unknown")
            return "App: $appPart | Device: $devicePart"
        }

        fun redactSensitive(input: String): String {
            var out = HEX_KEY_ASSIGN.replace(input) { match ->
                match.groupValues[1] + "[REDACTED_KEY]"
            }
            out = LOCAL_STORAGE_PATH.replace(out, "[LOCAL_PATH]")
            out = CONTENT_URI_PATTERN.replace(out, "[CONTENT_URI]")
            out = EXTERNAL_DUMP_NAME.replace(out) { match ->
                match.groupValues[1] + "[REDACTED_DUMP]." + match.groupValues[3].lowercase(Locale.US)
            }
            if (KEY_CONTEXT_PATTERN.containsMatchIn(out)) {
                out = LONG_HEX_SECRET.replace(out, "[REDACTED]")
            }
            return out
        }
    }
}
