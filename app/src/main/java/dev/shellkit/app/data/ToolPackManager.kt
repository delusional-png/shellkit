package dev.shellkit.app.data

import org.json.JSONArray
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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
    companion object {
        const val UPSTREAM_EXTRACTOR_PACK_ID = "upstream_peanuts_packer"
        const val DEFAULT_UPSTREAM_REPO = "davdxpx/peanuts-native"
        const val DEFAULT_UPSTREAM_BRANCH = "core-v2"

        private val CORE_PACKER_FILES = listOf(
            "shader_split.py",
            "shader_readers.py",
            "uepak.py",
            "unityfs.py",
            "romfs.py",
            "romfs_image.py",
            "nso.py",
            "nso_syms.py",
            "nsp.py",
            "nup.py",
            "cnmt.py",
            "ooz_split.py",
            "split_pool.py",
            "ue_ondevice.py",
            "boot_nro.py",
            "nro_collect.py",
            "cpk.py",
            "cra.py",
            "d3cpk.py",
            "drp.py",
            "eabig.py",
            "frostbite.py",
            "gl_shaders.py",
            "hvp.py",
            "mvgl.py",
            "smash_arc.py",
            "ttdat.py",
            "vbf.py",
            "vk_shaders.py",
            "ycd.py",
        )
    }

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
                            name = if (file.name == UPSTREAM_EXTRACTOR_PACK_ID) {
                                "GitHub Extractor Override"
                            } else {
                                file.name
                            },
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

    fun upstreamExtractorStatus(): String {
        val meta = File(packsDir, "$UPSTREAM_EXTRACTOR_PACK_ID/.source.txt")
        if (!meta.isFile) return "Built-in Peanuts Native packer (88 modules)"
        val text = runCatching { meta.readText().trim() }.getOrDefault("")
        val enabled = loadEnabledIds().contains(UPSTREAM_EXTRACTOR_PACK_ID)
        return if (text.isNotEmpty()) {
            if (enabled) "Updated: $text" else "Downloaded (disabled): $text"
        } else {
            "Built-in Peanuts Native packer (88 modules)"
        }
    }

    /**
     * Downloads the latest Peanuts Native `packer/` + `packer/formats/` Python scripts
     * from GitHub so future brand-new game engines and archive formats work without rebuilding the APK.
     */
    fun updateExtractorFromGithub(
        repoSlug: String = DEFAULT_UPSTREAM_REPO,
        branch: String = DEFAULT_UPSTREAM_BRANCH,
        onProgress: (String) -> Unit = {},
    ): Result<ToolPackInfo> {
        val cleanRepo = repoSlug.trim().removePrefix("https://github.com/").trim('/')
        val cleanBranch = branch.trim().ifBlank { DEFAULT_UPSTREAM_BRANCH }
        if (!Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$").matches(cleanRepo)) {
            return Result.failure(IllegalArgumentException("Invalid GitHub repo format. Expected owner/repo."))
        }

        return runCatching {
            packsDir.mkdirs()
            val stagingDir = File(packsDir, "${UPSTREAM_EXTRACTOR_PACK_ID}.tmp")
            val destDir = File(packsDir, UPSTREAM_EXTRACTOR_PACK_ID)
            if (stagingDir.exists()) stagingDir.deleteRecursively()
            val formatsDir = File(stagingDir, "formats")
            formatsDir.mkdirs()

            var downloaded = 0
            var totalBytes = 0L

            // 1. Download core packer/*.py modules
            val rawBase = "https://raw.githubusercontent.com/$cleanRepo/$cleanBranch/packer"
            for (fn in CORE_PACKER_FILES) {
                onProgress("Fetching packer/$fn...")
                val bytes = httpGetBytes("$rawBase/$fn")
                if (bytes != null && bytes.isNotEmpty()) {
                    val out = File(stagingDir, fn)
                    out.writeBytes(bytes)
                    downloaded += 1
                    totalBytes += bytes.size
                }
            }

            // 2. Discover and download all packer/formats/*.py readers via GitHub Contents API
            onProgress("Checking packer/formats/ readers...")
            val apiUrl = "https://api.github.com/repos/$cleanRepo/contents/packer/formats?ref=$cleanBranch"
            val apiBody = httpGetBytes(apiUrl)?.toString(Charsets.UTF_8)
            if (!apiBody.isNullOrBlank() && apiBody.trimStart().startsWith("[")) {
                val arr = JSONArray(apiBody)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val name = obj.optString("name", "")
                    val dlUrl = obj.optString("download_url", "")
                    if (name.endsWith(".py") && dlUrl.startsWith("https://")) {
                        onProgress("Fetching formats/$name...")
                        val bytes = httpGetBytes(dlUrl)
                        if (bytes != null && bytes.isNotEmpty()) {
                            File(formatsDir, name).writeBytes(bytes)
                            downloaded += 1
                            totalBytes += bytes.size
                        }
                    }
                }
            }

            if (downloaded < 5 || !File(stagingDir, "shader_split.py").isFile) {
                stagingDir.deleteRecursively()
                throw IllegalStateException("Could not download shader_split.py from $cleanRepo@$cleanBranch.")
            }

            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())
            File(stagingDir, ".source.txt").writeText("$cleanRepo@$cleanBranch ($downloaded files, $stamp)")

            if (destDir.exists()) destDir.deleteRecursively()
            if (!stagingDir.renameTo(destDir)) {
                stagingDir.copyRecursively(destDir, overwrite = true)
                stagingDir.deleteRecursively()
            }
            setEnabled(UPSTREAM_EXTRACTOR_PACK_ID, true)
            ToolPackInfo(
                id = UPSTREAM_EXTRACTOR_PACK_ID,
                name = "GitHub Extractor Override",
                kind = ToolPackKind.TOOL_BUNDLE,
                sizeBytes = totalBytes,
                enabled = true,
                entryCount = downloaded,
            )
        }
    }

    private fun httpGetBytes(urlStr: String): ByteArray? {
        return runCatching {
            val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12_000
                readTimeout = 20_000
                setRequestProperty("User-Agent", "ShellKit-Android/0.9")
                setRequestProperty("Accept", "application/vnd.github+json")
            }
            try {
                if (conn.responseCode in 200..299) {
                    conn.inputStream.use { it.readBytes() }
                } else {
                    null
                }
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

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
