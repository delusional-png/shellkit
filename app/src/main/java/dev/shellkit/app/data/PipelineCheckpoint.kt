package dev.shellkit.app.data

import java.io.File

data class PipelineCheckpoint(
    val dumpUriString: String,
    val dumpDisplayName: String,
    val dumpSizeBytes: Long,
    val completedStepIndex: Int,
    val titleId: String = "",
    val gameName: String = "",
    val gameVersion: String = "v0",
    val engineFamily: String = "",
    val romfsMarker: String = "",
    val savedAtEpochMs: Long = System.currentTimeMillis(),
)

class PipelineCheckpointStore(private val checkpointFile: File) {

    fun load(): PipelineCheckpoint? {
        if (!checkpointFile.exists()) return null
        val map = mutableMapOf<String, String>()
        checkpointFile.readLines(Charsets.UTF_8).forEach { line ->
            val idx = line.indexOf('=')
            if (idx > 0) {
                map[line.substring(0, idx)] = line.substring(idx + 1)
            }
        }
        val uri = map["dumpUriString"] ?: return null
        val name = map["dumpDisplayName"] ?: return null
        val size = map["dumpSizeBytes"]?.toLongOrNull() ?: 0L
        val step = map["completedStepIndex"]?.toIntOrNull() ?: return null
        val savedAt = map["savedAtEpochMs"]?.toLongOrNull() ?: 0L
        return PipelineCheckpoint(
            dumpUriString = uri,
            dumpDisplayName = name,
            dumpSizeBytes = size,
            completedStepIndex = step,
            titleId = map["titleId"].orEmpty(),
            gameName = map["gameName"].orEmpty(),
            gameVersion = map["gameVersion"].orEmpty().ifBlank { "v0" },
            engineFamily = map["engineFamily"].orEmpty(),
            romfsMarker = map["romfsMarker"].orEmpty(),
            savedAtEpochMs = savedAt,
        )
    }

    fun save(cp: PipelineCheckpoint) {
        checkpointFile.parentFile?.mkdirs()
        val lines = listOf(
            "dumpUriString=${clean(cp.dumpUriString)}",
            "dumpDisplayName=${clean(cp.dumpDisplayName)}",
            "dumpSizeBytes=${cp.dumpSizeBytes}",
            "completedStepIndex=${cp.completedStepIndex}",
            "titleId=${clean(cp.titleId)}",
            "gameName=${clean(cp.gameName)}",
            "gameVersion=${clean(cp.gameVersion)}",
            "engineFamily=${clean(cp.engineFamily)}",
            "romfsMarker=${clean(cp.romfsMarker)}",
            "savedAtEpochMs=${cp.savedAtEpochMs}",
        )
        checkpointFile.writeText(lines.joinToString("\n"), Charsets.UTF_8)
    }

    fun clear() {
        if (checkpointFile.exists()) checkpointFile.delete()
    }

    private fun clean(s: String): String = s.replace("\n", " ").replace("\r", " ")
}
