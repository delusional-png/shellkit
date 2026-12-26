package dev.shellkit.app.data

import dev.shellkit.app.BuildConfig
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
        const val DEFAULT_UPSTREAM_REPO = "igawa6/peanuts-native"
        const val DEFAULT_UPSTREAM_BRANCH = "dev"

        private const val MAX_PACK_FILES = 256
        private const val MAX_PACK_UNCOMPRESSED_BYTES = 16L * 1024L * 1024L // 16 MiB
        private const val MAX_SINGLE_PY_BYTES = 4L * 1024L * 1024L // 4 MiB
        private val REPO_SLUG_REGEX = Regex("^[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+$")
        private val BRANCH_NAME_REGEX = Regex("^[A-Za-z0-9._/-]{1,128}$")
        private val ALLOWED_PACK_EXTENSIONS = setOf(".py", ".txt", ".toml", ".tsv", ".json")
        // Keep ShellKit's low-RAM romfs.py patch pinned to built-in so upstream updates cannot regress OOM protection.
        private val PINNED_BUILTIN_MODULES = setOf("romfs.py")
        private val ALLOWED_GITHUB_HOSTS = setOf(
            "codeload.github.com",
            "github.com",
            "raw.githubusercontent.com",
            "api.github.com",
            "objects.githubusercontent.com",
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
                    file.isDirectory && !file.name.endsWith(".tmp") -> {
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
        if (!meta.isFile) return "Built-in Peanuts Native packer"
        val text = runCatching { meta.readText().trim() }.getOrDefault("")
        val enabled = loadEnabledIds().contains(UPSTREAM_EXTRACTOR_PACK_ID)
        return if (text.isNotEmpty()) {
            if (enabled) "Updated: $text" else "Downloaded (disabled): $text"
        } else {
            "Built-in Peanuts Native packer"
        }
    }

    /**
     * Downloads the latest Peanuts Native `packer/` Python modules as a single branch zip archive
     * from GitHub (`codeload.github.com`) so updates take 1 request (zero REST API rate limits)
     * and remain atomic. Keeps ShellKit's low-RAM `romfs.py` patch pinned to built-in.
     */
    fun updateExtractorFromGithub(
        repoSlug: String = DEFAULT_UPSTREAM_REPO,
        branch: String = DEFAULT_UPSTREAM_BRANCH,
        onProgress: (String) -> Unit = {},
    ): Result<ToolPackInfo> {
        val cleanRepo = repoSlug.trim().removePrefix("https://github.com/").trim('/')
        val cleanBranch = branch.trim().ifBlank { DEFAULT_UPSTREAM_BRANCH }
        if (!REPO_SLUG_REGEX.matches(cleanRepo) || cleanRepo.contains("..")) {
            return Result.failure(IllegalArgumentException("Invalid GitHub repo format. Expected owner/repo."))
        }
        if (!BRANCH_NAME_REGEX.matches(cleanBranch) || cleanBranch.contains("..") || cleanBranch.startsWith("/") || cleanBranch.endsWith("/")) {
            return Result.failure(IllegalArgumentException("Invalid GitHub branch name."))
        }

        return runCatching {
            packsDir.mkdirs()
            val stagingDir = File(packsDir, "${UPSTREAM_EXTRACTOR_PACK_ID}.tmp")
            val destDir = File(packsDir, UPSTREAM_EXTRACTOR_PACK_ID)
            if (stagingDir.exists()) stagingDir.deleteRecursively()
            stagingDir.mkdirs()

            val canonicalStaging = stagingDir.canonicalFile
            val zipUrl = "https://codeload.github.com/$cleanRepo/zip/refs/heads/$cleanBranch"
            onProgress("Downloading $cleanRepo@$cleanBranch archive...")

            var downloaded = 0
            var totalBytes = 0L

            val conn = openSafeGitHubConnection(zipUrl)
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("GitHub archive download failed (HTTP $code) for $cleanRepo@$cleanBranch.")
                }
                ZipInputStream(conn.inputStream).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (!entry.isDirectory) {
                            val normalized = entry.name.replace('\\', '/')
                            // Archive paths look like "<repo>-<branch>/packer/<rel>"
                            val slashIdx = normalized.indexOf('/')
                            val repoRel = if (slashIdx >= 0) normalized.substring(slashIdx + 1) else normalized
                            if (repoRel.startsWith("packer/") && repoRel.endsWith(".py", ignoreCase = true)) {
                                val packerRel = repoRel.removePrefix("packer/")
                                val topName = packerRel.substringAfterLast('/')
                                if (packerRel !in PINNED_BUILTIN_MODULES &&
                                    !packerRel.contains("..") &&
                                    !packerRel.startsWith("/") &&
                                    (packerRel.indexOf('/') < 0 ||
                                        packerRel.startsWith("formats/") ||
                                        packerRel.startsWith("games/"))
                                ) {
                                    downloaded += 1
                                    require(downloaded <= MAX_PACK_FILES) {
                                        "Archive exceeded maximum allowed file count ($MAX_PACK_FILES)."
                                    }
                                    val outFile = File(stagingDir, packerRel).canonicalFile
                                    require(outFile.path.startsWith(canonicalStaging.path + File.separator)) {
                                        "Blocked unsafe path inside upstream archive: $packerRel"
                                    }
                                    outFile.parentFile?.mkdirs()
                                    if (downloaded % 10 == 1) {
                                        onProgress("Extracting packer/$topName ($downloaded files)...")
                                    }
                                    totalBytes = copyBounded(zis, outFile, totalBytes, MAX_PACK_UNCOMPRESSED_BYTES)
                                }
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            } catch (t: Throwable) {
                stagingDir.deleteRecursively()
                throw t
            } finally {
                conn.disconnect()
            }

            if (downloaded < 5 || !File(stagingDir, "shader_split.py").isFile) {
                stagingDir.deleteRecursively()
                throw IllegalStateException("Could not find packer/shader_split.py in $cleanRepo@$cleanBranch.")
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

    private fun openSafeGitHubConnection(startUrl: String): HttpURLConnection {
        var currentUrl = startUrl
        var redirects = 0
        while (redirects < 5) {
            val parsed = URL(currentUrl)
            require(parsed.protocol.equals("https", ignoreCase = true)) {
                "Blocked non-HTTPS URL: $currentUrl"
            }
            val host = parsed.host.lowercase(Locale.US)
            require(host in ALLOWED_GITHUB_HOSTS) {
                "Blocked unexpected host: $host"
            }
            val conn = (parsed.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "ShellKit-Android/${BuildConfig.VERSION_NAME}")
            }
            val code = conn.responseCode
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("Redirect missing Location header.")
                }
                currentUrl = URL(parsed, location).toString()
                redirects += 1
                continue
            }
            return conn
        }
        throw IllegalStateException("Too many redirects while downloading from GitHub.")
    }

    private fun copyBounded(
        input: InputStream,
        outFile: File,
        currentTotal: Long,
        maxTotalBytes: Long,
    ): Long {
        var total = currentTotal
        val buf = ByteArray(16 * 1024)
        outFile.outputStream().use { out ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxTotalBytes) {
                    throw IllegalArgumentException(
                        "Tool pack exceeded maximum uncompressed size (${maxTotalBytes / (1024 * 1024)} MiB)."
                    )
                }
                out.write(buf, 0, n)
            }
        }
        return total
    }

    private fun isSafePackId(id: String): Boolean {
        if (id.isBlank() || id == "." || id == "..") return false
        if (id.contains('/') || id.contains('\\') || id.contains("..")) return false
        if (id.startsWith('.')) return false
        return true
    }

    private fun resolveInsidePacksDir(id: String): File {
        require(isSafePackId(id)) { "Invalid tool pack identifier: $id" }
        val canonicalRoot = packsDir.canonicalFile
        val target = File(canonicalRoot, id).canonicalFile
        require(target.path.startsWith(canonicalRoot.path + File.separator)) {
            "Blocked path outside tool packs directory: $id"
        }
        return target
    }

    fun importPack(displayName: String, input: InputStream): Result<ToolPackInfo> {
        packsDir.mkdirs()
        val baseName = displayName.substringAfterLast('/').substringAfterLast('\\')
        val cleanName = baseName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return runCatching {
            when {
                cleanName.endsWith(".py", ignoreCase = true) -> {
                    require(isSafePackId(cleanName)) { "Invalid Python reader filename: $displayName" }
                    val target = resolveInsidePacksDir(cleanName)
                    val tmp = File(packsDir, "$cleanName.tmp")
                    try {
                        val size = copyBounded(input, tmp, 0L, MAX_SINGLE_PY_BYTES)
                        require(size > 0L) { "Python reader file is empty." }
                        if (target.exists()) target.delete()
                        if (!tmp.renameTo(target)) {
                            tmp.copyTo(target, overwrite = true)
                            tmp.delete()
                        }
                    } catch (t: Throwable) {
                        tmp.delete()
                        throw t
                    }
                    setEnabled(cleanName, true)
                    ToolPackInfo(
                        id = cleanName,
                        name = cleanName,
                        kind = ToolPackKind.PYTHON_READER,
                        sizeBytes = target.length(),
                        enabled = true,
                        entryCount = 1,
                    )
                }
                cleanName.endsWith(".zip", ignoreCase = true) -> {
                    val rawId = cleanName
                        .removeSuffix(".sktool.zip")
                        .removeSuffix(".zip")
                        .trim('.')
                        .ifBlank { "custom_pack" }
                    val packId = if (isSafePackId(rawId)) rawId else "custom_pack"
                    val destDir = resolveInsidePacksDir(packId)
                    val stagingDir = File(packsDir, "$packId.tmp")
                    if (stagingDir.exists()) stagingDir.deleteRecursively()
                    stagingDir.mkdirs()

                    var count = 0
                    var totalBytes = 0L
                    val canonicalStaging = stagingDir.canonicalFile
                    try {
                        ZipInputStream(input).use { zis ->
                            var entry = zis.nextEntry
                            while (entry != null) {
                                if (!entry.isDirectory) {
                                    count += 1
                                    require(count <= MAX_PACK_FILES) {
                                        "Tool pack exceeded maximum file count ($MAX_PACK_FILES)."
                                    }
                                    val outFile = File(stagingDir, entry.name).canonicalFile
                                    require(outFile.path.startsWith(canonicalStaging.path + File.separator)) {
                                        "Blocked unsafe path inside tool pack: ${entry.name}"
                                    }
                                    val lower = outFile.name.lowercase(Locale.US)
                                    val allowedExt = ALLOWED_PACK_EXTENSIONS.any { lower.endsWith(it) }
                                    require(allowedExt) {
                                        "Blocked unsupported file inside tool pack: ${outFile.name} (only .py and text metadata files are allowed)."
                                    }
                                    outFile.parentFile?.mkdirs()
                                    totalBytes = copyBounded(zis, outFile, totalBytes, MAX_PACK_UNCOMPRESSED_BYTES)
                                }
                                zis.closeEntry()
                                entry = zis.nextEntry
                            }
                        }
                        if (count == 0) {
                            throw IllegalArgumentException("Archive contained no files.")
                        }
                        if (destDir.exists()) destDir.deleteRecursively()
                        if (!stagingDir.renameTo(destDir)) {
                            stagingDir.copyRecursively(destDir, overwrite = true)
                            stagingDir.deleteRecursively()
                        }
                    } catch (t: Throwable) {
                        stagingDir.deleteRecursively()
                        throw t
                    }
                    setEnabled(packId, true)
                    ToolPackInfo(
                        id = packId,
                        name = packId,
                        kind = ToolPackKind.TOOL_BUNDLE,
                        sizeBytes = totalBytes,
                        enabled = true,
                        entryCount = count,
                    )
                }
                else -> throw IllegalArgumentException(
                    "Unsupported file. Import a .py reader or .sktool.zip bundle."
                )
            }
        }
    }

    fun setEnabled(id: String, enabled: Boolean) {
        val current = loadEnabledIds().toMutableSet()
        if (enabled) current.add(id) else current.remove(id)
        saveEnabledIds(current)
    }

    fun deletePack(id: String): Boolean {
        val target = runCatching { resolveInsidePacksDir(id) }.getOrNull() ?: return false
        val removed = !target.exists() || target.deleteRecursively()
        setEnabled(id, false)
        return removed
    }

    fun resetToBuiltIn(): Int {
        val existing = listPacks()
        existing.forEach { pack ->
            runCatching { resolveInsidePacksDir(pack.id).deleteRecursively() }
        }
        saveEnabledIds(emptySet())
        return existing.size
    }
}
