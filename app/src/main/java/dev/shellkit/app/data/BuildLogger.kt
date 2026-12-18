package dev.shellkit.app.data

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

class BuildLogger(private val logsDir: File) {
    private val entries = mutableListOf<LogEntry>()
    private var currentFile: File? = null

    @Synchronized
    fun startNewRun(runLabel: String): File {
        logsDir.mkdirs()
        entries.clear()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val safeLabel = runLabel.replace(Regex("[^A-Za-z0-9._-]"), "_").take(40)
        val file = File(logsDir, "run-$stamp-$safeLabel.log")
        currentFile = file
        log(LogLevel.INFO, "pipeline", "Started run: $runLabel")
        return file
    }

    @Synchronized
    fun log(level: LogLevel, tag: String, rawMessage: String): LogEntry {
        val clean = redactSensitive(rawMessage)
        val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        val entry = LogEntry(ts, level, tag, clean)
        entries.add(entry)
        currentFile?.appendText(entry.formatLine() + "
")
        return entry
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
        return entries
            .filter { levelFilter == null || it.level == levelFilter }
            .filter {
                q.isEmpty() ||
                    it.message.lowercase(Locale.US).contains(q) ||
                    it.tag.lowercase(Locale.US).contains(q)
            }
            .joinToString("
") { it.formatLine() }
    }

    fun savedLogFiles(): List<File> {
        if (!logsDir.exists()) return emptyList()
        return logsDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".log") }
            ?.sortedByDescending { it.lastModified() }
            ?: emptyList()
    }

    companion object {
        private val HEX_KEY_ASSIGN = Regex("(?i)([a-z0-9_]+key[a-z0-9_]*\s*=\s*)[0-9a-f]{16,64}")
        private val LONG_HEX_SECRET = Regex("(?i)\b[0-9a-f]{32,64}\b")
        private val LOCAL_STORAGE_PATH = Regex("/storage/emulated/\d+/[^\s"']+")

        fun redactSensitive(input: String): String {
            var out = HEX_KEY_ASSIGN.replace(input, "$1[REDACTED_KEY]")
            out = LOCAL_STORAGE_PATH.replace(out, "[LOCAL_PATH]")
            // Preserve 16-hex Title IDs (length 16), redact 32/64-hex key material when labeled or bare.
            if (out.contains("prod.keys", ignoreCase = true) || out.contains("title.keys", ignoreCase = true)) {
                out = LONG_HEX_SECRET.replace(out, "[REDACTED]")
            }
            return out
        }
    }
}
