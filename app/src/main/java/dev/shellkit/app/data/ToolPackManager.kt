package dev.shellkit.app.data

import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

enum class ToolPackKind(val label: String) {
    PYTHON_READER("Python Reader (.py)"),
    TOOL_BUNDLE("Tool Pack (.sktool.zip)"),
}

data class ToolPackInfo(
    val id: String,
    val name: String,
    val kind: ToolPackKind,
    val sizeBytes: Long,
    val enabled: Boolean,
    val entryCount: Int,
)

class ToolPackManager(
    private val packsDir: File,
    private val loadEnabledIds: () -> Set<String> = { emptySet() },
    private val saveEnabledIds: (Set<String>) -> Unit = {},
) {
    fun listPacks(): List<ToolPackInfo> {
        if (!packsDir.exists()) return emptyList()
        val enabledIds = loadEnabledIds()
        return packsDir.listFiles()
            ?.sortedBy { it.name.lowercase() }
            ?.mapNotNull { file ->
                when {
                    file.isFile && file.name.endsWith(".py", ignoreCase = true) -> ToolPackInfo(
                        id = file.name,
                        name = file.name,
                        kind = ToolPackKind.PYTHON_READER,
                        sizeBytes = file.length(),
                        enabled = enabledIds.contains(file.name),
                        entryCount = 1,
                    )
                    file.isDirectory -> {
                        val files = file.walkTopDown().filter { it.isFile }.toList()
                        val bytes = files.sumOf { it.length() }
                        ToolPackInfo(
                            id = file.name,
                            name = file.name,
                            kind = ToolPackKind.TOOL_BUNDLE,
                            sizeBytes = bytes,
                            enabled = enabledIds.contains(file.name),
                            entryCount = files.size,
                        )
                    }
                    else -> null
                }
            }
            ?: emptyList()
    }

    fun activePacks(): List<ToolPackInfo> = listPacks().filter { it.enabled }

    fun importPack(displayName: String, input: InputStream): Result<ToolPackInfo> {
        packsDir.mkdirs()
        val cleanName = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return when {
            cleanName.endsWith(".py", ignoreCase = true) -> {
                val target = File(packsDir, cleanName)
                target.outputStream().use { out -> input.copyTo(out) }
                setEnabled(cleanName, true)
                Result.success(
                    ToolPackInfo(
                        id = cleanName,
                        name = cleanName,
                        kind = ToolPackKind.PYTHON_READER,
                        sizeBytes = target.length(),
                        enabled = true,
                        entryCount = 1,
                    )
                )
            }
            cleanName.endsWith(".zip", ignoreCase = true) -> {
                val packId = cleanName
                    .removeSuffix(".sktool.zip")
                    .removeSuffix(".zip")
                    .ifBlank { "custom_pack" }
                val destDir = File(packsDir, packId)
                if (destDir.exists()) destDir.deleteRecursively()
                destDir.mkdirs()

                var count = 0
                var totalBytes = 0L
                val canonicalDest = destDir.canonicalFile
                ZipInputStream(input).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory) {
                            val outFile = File(destDir, entry.name).canonicalFile
                            require(outFile.path.startsWith(canonicalDest.path + File.separator)) {
                                "Blocked unsafe path inside tool pack: ${entry.name}"
                            }
                            val lower = outFile.name.lowercase()
                            require(!lower.endsWith(".keys") && !lower.endsWith(".nsp") && !lower.endsWith(".xci")) {
                                "Tool packs cannot contain keys or game dumps."
                            }
                            outFile.parentFile?.mkdirs()
                            outFile.outputStream().use { out ->
                                totalBytes += zis.copyTo(out)
                            }
                            count += 1
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
                if (count == 0) {
                    destDir.deleteRecursively()
                    return Result.failure(IllegalArgumentException("Archive contained no files."))
                }
                setEnabled(packId, true)
                Result.success(
                    ToolPackInfo(
                        id = packId,
                        name = packId,
                        kind = ToolPackKind.TOOL_BUNDLE,
                        sizeBytes = totalBytes,
                        enabled = true,
                        entryCount = count,
                    )
                )
            }
            else -> Result.failure(
                IllegalArgumentException("Unsupported file. Import a .py reader or .sktool.zip bundle.")
            )
        }
    }

    fun setEnabled(id: String, enabled: Boolean) {
        val current = loadEnabledIds().toMutableSet()
        if (enabled) current.add(id) else current.remove(id)
        saveEnabledIds(current)
    }

    fun deletePack(id: String): Boolean {
        val target = File(packsDir, id)
        val removed = !target.exists() || target.deleteRecursively()
        setEnabled(id, false)
        return removed
    }

    fun resetToBuiltIn(): Int {
        val existing = listPacks()
        existing.forEach { File(packsDir, it.id).deleteRecursively() }
        saveEnabledIds(emptySet())
        return existing.size
    }
}
