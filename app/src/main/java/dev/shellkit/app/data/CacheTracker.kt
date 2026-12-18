package dev.shellkit.app.data

import java.io.File

enum class CacheCategory(
    val dirName: String,
    val label: String,
    val isTemporary: Boolean,
) {
    NUP_TEMP("nup_temp", "Temp .nup Workspace", true),
    HEADS_SURVEY("heads_survey", "Survey & ExeFS Heads", true),
    SHADER_WORK("shader_work", "Shader Split Scratch", true),
    BUILD_LOGS("build_logs", "Build Logs", true),
    EXPORTED_PNK("exported_pnk", "Exported .pnk Kits", false),
}

data class CategoryUsage(
    val category: CacheCategory,
    val bytes: Long,
    val fileCount: Int,
)

data class StorageSnapshot(
    val categories: List<CategoryUsage>,
    val freeDeviceBytes: Long,
    val totalDeviceBytes: Long,
) {
    val totalCacheBytes: Long
        get() = categories.filter { it.category.isTemporary }.sumOf { it.bytes }
    val totalExportedBytes: Long
        get() = categories.filter { !it.category.isTemporary }.sumOf { it.bytes }
}

class CacheTracker(
    private val cacheRoot: File,
    private val filesRoot: File,
    private val freeSpaceProvider: () -> Pair<Long, Long> = { 0L to 0L },
) {
    fun dirFor(category: CacheCategory): File {
        val base = if (category.isTemporary) cacheRoot else filesRoot
        return File(base, category.dirName)
    }

    fun scan(): StorageSnapshot {
        val usages = CacheCategory.entries.map { cat ->
            val dir = dirFor(cat)
            val (bytes, count) = measureDir(dir)
            CategoryUsage(cat, bytes, count)
        }
        val (free, total) = freeSpaceProvider()
        return StorageSnapshot(usages, free, total)
    }

    fun clearCategory(category: CacheCategory): Long {
        val dir = dirFor(category)
        val (before, _) = measureDir(dir)
        if (dir.exists()) {
            dir.listFiles()?.forEach { it.deleteRecursively() }
        }
        return before
    }

    fun clearAllCache(): Long {
        var freed = 0L
        CacheCategory.entries
            .filter { it.isTemporary }
            .forEach { freed += clearCategory(it) }
        return freed
    }

    private fun measureDir(dir: File): Pair<Long, Int> {
        if (!dir.exists()) return 0L to 0
        var bytes = 0L
        var count = 0
        dir.walkTopDown().forEach { file ->
            if (file.isFile) {
                bytes += file.length()
                count += 1
            }
        }
        return bytes to count
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format("%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format("%.1f MB", mb)
    val gb = mb / 1024.0
    return String.format("%.2f GB", gb)
}
