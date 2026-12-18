package dev.shellkit.app.data

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class BuildHistoryEntry(
    val id: String,
    val fileName: String,
    val gameName: String,
    val titleId: String,
    val gameVersion: String,
    val engineFamily: String,
    val sizeBytes: Long,
    val builtAtEpochMs: Long,
    val iconPath: String = "",
)

class BuildHistoryStore(private val storeFile: File) {

    fun listEntries(): List<BuildHistoryEntry> {
        if (!storeFile.exists()) return emptyList()
        return storeFile.readLines(Charsets.UTF_8)
            .mapNotNull { decodeLine(it) }
            .sortedByDescending { it.builtAtEpochMs }
    }

    fun addEntry(entry: BuildHistoryEntry) {
        val current = listEntries()
            .filterNot { it.id == entry.id || it.fileName == entry.fileName }
            .toMutableList()
        current.add(0, entry)
        persist(current.take(200))
    }

    fun removeEntry(id: String): Boolean {
        val current = listEntries()
        val updated = current.filterNot { it.id == id }
        if (updated.size == current.size) return false
        persist(updated)
        return true
    }

    fun clearAll() {
        if (storeFile.exists()) storeFile.delete()
    }

    private fun persist(entries: List<BuildHistoryEntry>) {
        storeFile.parentFile?.mkdirs()
        val body = entries.joinToString("\n") { encodeLine(it) }
        storeFile.writeText(body, Charsets.UTF_8)
    }

    private fun encodeLine(e: BuildHistoryEntry): String {
        return listOf(
            escape(e.id),
            escape(e.fileName),
            escape(e.gameName),
            escape(e.titleId),
            escape(e.gameVersion),
            escape(e.engineFamily),
            e.sizeBytes.toString(),
            e.builtAtEpochMs.toString(),
            escape(e.iconPath),
        ).joinToString("\t")
    }

    private fun decodeLine(line: String): BuildHistoryEntry? {
        if (line.isBlank()) return null
        val parts = line.split("\t")
        if (parts.size < 8) return null
        val size = parts[6].toLongOrNull() ?: return null
        val ts = parts[7].toLongOrNull() ?: return null
        val icon = if (parts.size >= 9) unescape(parts[8]) else ""
        return BuildHistoryEntry(
            id = unescape(parts[0]),
            fileName = unescape(parts[1]),
            gameName = unescape(parts[2]),
            titleId = unescape(parts[3]),
            gameVersion = unescape(parts[4]),
            engineFamily = unescape(parts[5]),
            sizeBytes = size,
            builtAtEpochMs = ts,
            iconPath = icon,
        )
    }

    private fun escape(raw: String): String {
        return raw.replace("\\", "\\\\").replace("\t", " ").replace("\n", " ").replace("\r", " ")
    }

    private fun unescape(raw: String): String {
        return raw.replace("\\\\", "\\")
    }
}

fun formatHistoryTimestamp(epochMs: Long): String {
    val fmt = SimpleDateFormat("MMM d, HH:mm", Locale.US)
    return fmt.format(Date(epochMs))
}
