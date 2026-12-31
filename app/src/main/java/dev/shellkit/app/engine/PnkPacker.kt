package dev.shellkit.app.engine

import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

data class PnkBuildSpec(
    val titleId: String,
    val gameName: String,
    val gameVersion: String,
    val buildId: String,
    val engineFamily: String,
    val romfsMarker: String?,
    val shaderIndexTsv: String,
    val extraFiles: Map<String, ByteArray> = emptyMap(),
    val exefsModules: List<String> = emptyList(),
    val shaderFactsTsv: String? = null,
    val shaderPairsTsv: String? = null,
    val psoPairsTsv: String? = null,
    val updateVersionTag: String? = null,
    val updateDisplayVersion: String? = null,
    val updateBuildId: String? = null,
    val shaderFilesTsv: String? = null,
    val upstreamGameTsv: String? = null,
    val addressSpaceBits: Int? = null,
    val exefsTotalMemoryBytes: Long? = null,
    val noNvnShaders: Boolean = false,
    val graphicsApi: String? = null,
)

data class PnkVerifyResult(
    val passed: Boolean,
    val summary: String,
    val archiveSizeBytes: Long,
    val entryCount: Int,
)

object PnkPacker {
    private const val MAX_ARCHIVE_BYTES = 64L * 1024L * 1024L
    private const val MAX_ENTRIES = 4096
    private const val DEFAULT_MEM_USED_BYTES = 0x4000000L // 64 MiB Horizon default
    private const val MAX_MEM_USED_BYTES = 0x20000000L // 512 MiB sanity cap
    private const val MEM_USED_ALIGN_BYTES = 0x200000L // 2 MiB Switch heap granularity
    private const val MEM_USED_CUSHION_BYTES = 0x800000L // 8 MiB headroom for rewriter patch areas + stacks
    private val BUILD_HEX_RE = Regex("^[0-9A-Fa-f]{16,64}$")

    private fun resolveMemUsedBytes(exefsTotalMemoryBytes: Long?): Long {
        if (exefsTotalMemoryBytes == null || exefsTotalMemoryBytes <= 0L) return DEFAULT_MEM_USED_BYTES
        val alignedWithCushion =
            ((exefsTotalMemoryBytes + MEM_USED_ALIGN_BYTES - 1L) and -(MEM_USED_ALIGN_BYTES)) + MEM_USED_CUSHION_BYTES
        return alignedWithCushion.coerceIn(DEFAULT_MEM_USED_BYTES, MAX_MEM_USED_BYTES)
    }

    private val FORBIDDEN_NAMES = setOf(
        "prod.keys", "title.keys", "dev.keys", "main", "main.npdm",
        "rtld", "sdk", "dmsh_vk.lib", "vk_prewarm.bin"
    )
    private val FORBIDDEN_EXTS = setOf(
        ".nsp", ".nsz", ".xci", ".xcz", ".nca", ".ncz", ".nso", ".nro", ".nup",
        ".spv", ".romfs", ".keys", ".key", ".pem", ".p12", ".minisign"
    )
    private val MODULE_DIRS = listOf(
        "profile", "shaders", "seeds", "display", "presets",
        "ux", "content", "mods", "readers"
    )
    private val MODULE_IMPACT = mapOf(
        "compat" to "meta",
        "profile" to "play",
        "seeds" to "play",
        "presets" to "play",
        "ux" to "play",
        "display" to "content",
        "content" to "content",
        "shaders" to "shaders",
        "mods" to "content",
        "readers" to "code",
    )

    fun checkZeroGameData(path: String): String? {
        val clean = path.replace('\\', '/').trimStart('/')
        val baseName = clean.substringAfterLast('/').lowercase(Locale.US)
        if (clean.contains("..")) return "Path traversal blocked: $path"
        if (baseName in FORBIDDEN_NAMES) return "Zero-game-data guard blocked forbidden file: $baseName"
        val badExt = FORBIDDEN_EXTS.firstOrNull { baseName.endsWith(it) }
        if (badExt != null) return "Zero-game-data guard blocked forbidden extension ($badExt): $baseName"
        return null
    }

    fun buildProvisionalGameTsv(spec: PnkBuildSpec): String {
        val titleId = spec.titleId.uppercase(Locale.US)
        return if (!spec.upstreamGameTsv.isNullOrBlank()) {
            mergeUpstreamGameTsv(spec.upstreamGameTsv, spec, titleId)
        } else {
            buildGameTsv(spec, titleId)
        }
    }

    fun mergeUpstreamGameTsv(upstreamRaw: String, spec: PnkBuildSpec, titleId: String): String {
        val lines = normalizeLf(upstreamRaw).trimEnd('\n').lines().toMutableList()
        val vTag = normalizeVersionTag(spec.gameVersion)
        val ver = normalizeVersion(spec.gameVersion)
        val mainId = normalizeBuildId(spec.buildId).lowercase(Locale.US)
        val hasBase = lines.any { it.startsWith("build\t$vTag\t") || it.contains("main=$mainId", ignoreCase = true) }
        if (!hasBase && mainId.isNotBlank()) {
            val insertAt = lines.indexOfLast { it.startsWith("build\t") }.let { if (it >= 0) it + 1 else lines.size }
            lines.add(insertAt, "build\t$vTag\t$ver\tmain=$mainId")
        }
        val updTag = spec.updateVersionTag?.trim()?.ifEmpty { null }
        val updVer = spec.updateDisplayVersion?.trim()?.ifEmpty { null }
        val updMain = spec.updateBuildId?.trim()?.ifEmpty { null }?.let { normalizeBuildId(it).lowercase(Locale.US) }
        if (updTag != null && updVer != null && updMain != null && updTag != vTag) {
            val hasUpd = lines.any { it.startsWith("build\t$updTag\t") || it.contains("main=$updMain", ignoreCase = true) }
            if (!hasUpd) {
                val insertAt = lines.indexOfLast { it.startsWith("build\t") }.let { if (it >= 0) it + 1 else lines.size }
                lines.add(insertAt, "build\t$updTag\t$updVer\tmain=$updMain")
            }
            val svIdx = lines.indexOfFirst { it.startsWith("shader_versions\t") }
            if (svIdx >= 0 && !lines[svIdx].contains(updTag)) {
                lines[svIdx] = lines[svIdx].trimEnd() + " " + updTag
            }
        }
        return normalizeLf(lines.joinToString("\n") + "\n")
    }

    fun packProfileZip(spec: PnkBuildSpec, outputZip: File, flatOutDir: File? = null): Result<File> {
        val titleId = spec.titleId.uppercase(Locale.US)
        if (!Regex("^[0-9A-F]{16}$").matches(titleId)) {
            return Result.failure(IllegalArgumentException("Invalid 16-hex Title ID: $titleId"))
        }
        val rawNormalizedShaders = normalizeShaderMap(spec.shaderIndexTsv)
        val shaderDataRows = countShaderDataRows(rawNormalizedShaders)
        if (shaderDataRows == 0 && !spec.noNvnShaders) {
            return Result.failure(
                IllegalArgumentException("No real shaders were extracted; refusing to export an empty profile.")
            )
        }
        val normalizedShaders = if (shaderDataRows == 0 && spec.noNvnShaders) {
            val apiLabel = if (spec.graphicsApi.equals("vulkan", ignoreCase = true)) "Vulkan" else "OpenGL ES / EGL"
            if (rawNormalizedShaders.trimStart().startsWith("#")) rawNormalizedShaders
            else "# no NVN shaders ($apiLabel; compiled at runtime)\n"
        } else {
            rawNormalizedShaders
        }
        val gameTsv = buildProvisionalGameTsv(spec)
        val prefix = "games/$titleId"
        val files = linkedMapOf<String, ByteArray>()
        files["game.tsv"] = gameTsv.toByteArray(Charsets.UTF_8)
        files["shader_map.tsv"] = normalizedShaders.toByteArray(Charsets.UTF_8)
        spec.shaderFactsTsv?.takeIf { it.isNotBlank() }?.let {
            files["shader_facts.tsv"] = normalizeLf(it).toByteArray(Charsets.UTF_8)
        }
        spec.shaderPairsTsv?.takeIf { it.isNotBlank() }?.let {
            files["shader_pairs.tsv"] = normalizeLf(it).toByteArray(Charsets.UTF_8)
        }
        spec.psoPairsTsv?.takeIf { it.isNotBlank() }?.let {
            files["pso_pairs.tsv"] = normalizeLf(it).toByteArray(Charsets.UTF_8)
        }
        spec.shaderFilesTsv?.takeIf { it.isNotBlank() }?.let {
            files["shader_files.tsv"] = normalizeLf(it).toByteArray(Charsets.UTF_8)
        }

        for (rel in files.keys) {
            val violation = checkZeroGameData("$prefix/$rel")
            if (violation != null) return Result.failure(IllegalArgumentException(violation))
        }

        return runCatching {
            outputZip.parentFile?.mkdirs()
            val tempFile = File(outputZip.parentFile, "${outputZip.name}.tmp")
            ZipOutputStream(FileOutputStream(tempFile)).use { zos ->
                for ((name, bytes) in files) {
                    val entry = ZipEntry("$prefix/$name")
                    entry.method = ZipEntry.DEFLATED
                    entry.time = 0L
                    zos.putNextEntry(entry)
                    zos.write(bytes)
                    zos.closeEntry()
                }
            }
            if (outputZip.exists()) outputZip.delete()
            if (!tempFile.renameTo(outputZip)) {
                tempFile.copyTo(outputZip, overwrite = true)
                tempFile.delete()
            }
            if (flatOutDir != null) {
                runCatching {
                    flatOutDir.mkdirs()
                    for ((name, bytes) in files) {
                        File(flatOutDir, name).writeBytes(bytes)
                    }
                }
            }
            outputZip
        }
    }

    private fun readBoundedBytes(input: java.io.InputStream, maxBytes: Long): ByteArray? {
        if (maxBytes < 0L) return null
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > maxBytes) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    fun verifyProfileZip(file: File): PnkVerifyResult {
        if (!file.exists()) return PnkVerifyResult(false, "File does not exist.", 0L, 0)
        val size = file.length()
        if (size > MAX_ARCHIVE_BYTES) return PnkVerifyResult(false, "Archive exceeds 64 MiB limit.", size, 0)
        return runCatching {
            ZipFile(file).use { zf ->
                val entries = zf.entries().toList().filterNot { it.isDirectory }
                if (entries.isEmpty()) return PnkVerifyResult(false, "Empty profile archive.", size, 0)
                if (entries.size > MAX_ENTRIES) {
                    return PnkVerifyResult(false, "Too many entries (${entries.size} > $MAX_ENTRIES).", size, entries.size)
                }
                for (entry in entries) {
                    val v = checkZeroGameData(entry.name)
                    if (v != null) return PnkVerifyResult(false, v, size, entries.size)
                }
                val gameEntry = entries.firstOrNull { it.name.endsWith("/game.tsv") || it.name == "game.tsv" }
                    ?: return PnkVerifyResult(false, "Missing dm/games/<TID>/game.tsv.", size, entries.size)
                val mapEntry = entries.firstOrNull { it.name.endsWith("/shader_map.tsv") || it.name == "shader_map.tsv" }
                    ?: return PnkVerifyResult(false, "Missing shader_map.tsv.", size, entries.size)
                val gameBytes = zf.getInputStream(gameEntry).use { readBoundedBytes(it, 4L * 1024L * 1024L) }
                    ?: return PnkVerifyResult(false, "game.tsv exceeds 4 MiB limit.", size, entries.size)
                val gameText = gameBytes.toString(Charsets.UTF_8)
                if (!gameText.contains("title_id\t") || !gameText.contains("build\t")) {
                    return PnkVerifyResult(false, "game.tsv missing required title_id or build row.", size, entries.size)
                }
                val mapBytes = zf.getInputStream(mapEntry).use { readBoundedBytes(it, 32L * 1024L * 1024L) }
                    ?: return PnkVerifyResult(false, "shader_map.tsv exceeds 32 MiB limit.", size, entries.size)
                val mapText = mapBytes.toString(Charsets.UTF_8)
                val shaderRows = countShaderDataRows(mapText)
                val isNoNvn = gameText.contains("no nvn shaders", ignoreCase = true)
                if (shaderRows <= 0 && !isNoNvn) {
                    return PnkVerifyResult(false, "shader_map.tsv has 0 shader rows.", size, entries.size)
                }
                val hasFilesTsv = entries.any { it.name.endsWith("/shader_files.tsv") }
                val filesNote = if (hasFilesTsv) ", shader_files.tsv included" else ""
                val shaderDesc = if (shaderRows <= 0 && isNoNvn) "no NVN shaders (runtime GL/VK)" else "$shaderRows shaders"
                PnkVerifyResult(
                    passed = true,
                    summary = "Verified Peanuts Native Profile (${entries.size} files, $shaderDesc$filesNote).",
                    archiveSizeBytes = size,
                    entryCount = entries.size,
                )
            }
        }.getOrElse { err ->
            PnkVerifyResult(false, "Profile zip verification failed: ${err.message}", size, 0)
        }
    }

    fun pack(spec: PnkBuildSpec, outputFile: File): Result<File> {
        val titleId = spec.titleId.uppercase(Locale.US)
        if (!Regex("^[0-9A-F]{16}$").matches(titleId)) {
            return Result.failure(IllegalArgumentException("Invalid 16-hex Title ID: $titleId"))
        }
        if (spec.romfsMarker.isNullOrBlank()) {
            return Result.failure(
                IllegalArgumentException("Missing verified RomFS marker; refusing to build an incomplete .pnk.")
            )
        }

        val rawNormalizedShaders = normalizeShaderMap(spec.shaderIndexTsv)
        val shaderDataRows = countShaderDataRows(rawNormalizedShaders)
        if (shaderDataRows == 0 && !spec.noNvnShaders) {
            return Result.failure(
                IllegalArgumentException("No real shaders were extracted; refusing to build an empty .pnk.")
            )
        }
        val normalizedShaders = if (shaderDataRows == 0 && spec.noNvnShaders) {
            val apiLabel = if (spec.graphicsApi.equals("vulkan", ignoreCase = true)) "Vulkan" else "OpenGL ES / EGL"
            if (rawNormalizedShaders.trimStart().startsWith("#")) rawNormalizedShaders
            else "# no NVN shaders ($apiLabel; compiled at runtime)\n"
        } else {
            rawNormalizedShaders
        }

        val payload = linkedMapOf<String, ByteArray>()
        payload["compat.toml"] = buildCompatToml(spec).toByteArray(Charsets.UTF_8)
        payload["profile/game.tsv"] = buildGameTsv(spec, titleId).toByteArray(Charsets.UTF_8)
        payload["profile/runtime.toml"] = buildRuntimeToml(spec, titleId).toByteArray(Charsets.UTF_8)

        // Peanuts Native's PnkStore.java copies all .tsv files inside profile/ flat into games/<TID>/,
        // unlocking targeted split + fast ooz Oodle decoding in Core v2!
        payload["profile/shader_map.tsv"] = normalizedShaders.toByteArray(Charsets.UTF_8)
        spec.shaderFactsTsv?.takeIf { it.isNotBlank() }?.let {
            payload["profile/shader_facts.tsv"] = normalizeLf(it).toByteArray(Charsets.UTF_8)
        }
        spec.shaderPairsTsv?.takeIf { it.isNotBlank() }?.let {
            payload["profile/shader_pairs.tsv"] = normalizeLf(it).toByteArray(Charsets.UTF_8)
        }
        spec.psoPairsTsv?.takeIf { it.isNotBlank() }?.let {
            payload["profile/pso_pairs.tsv"] = normalizeLf(it).toByteArray(Charsets.UTF_8)
        }

        // Also keep shaders/base/shader_map.tsv so kit.toml [modules.shaders] matches davdxpx/peanuts-kits pnk/1.
        payload["shaders/base/shader_map.tsv"] = normalizedShaders.toByteArray(Charsets.UTF_8)

        for ((path, bytes) in spec.extraFiles) {
            val clean = path.replace('\\', '/').trimStart('/')
            payload[clean] = bytes
        }

        for (path in payload.keys) {
            val violation = checkZeroGameData(path)
            if (violation != null) {
                return Result.failure(IllegalArgumentException(violation))
            }
        }

        val moduleDigests = computeModuleDigests(payload)
        val kitTomlBytes = buildKitToml(spec, titleId, moduleDigests).toByteArray(Charsets.UTF_8)

        outputFile.parentFile?.mkdirs()
        ZipOutputStream(FileOutputStream(outputFile)).use { zos ->
            val crc = CRC32().apply { update(kitTomlBytes) }.value
            val kitEntry = ZipEntry("kit.toml").apply {
                method = ZipEntry.STORED
                size = kitTomlBytes.size.toLong()
                compressedSize = kitTomlBytes.size.toLong()
                this.crc = crc
            }
            zos.putNextEntry(kitEntry)
            zos.write(kitTomlBytes)
            zos.closeEntry()

            for ((path, bytes) in payload.entries.sortedBy { it.key }) {
                val entry = ZipEntry(path).apply {
                    method = ZipEntry.DEFLATED
                }
                zos.putNextEntry(entry)
                zos.write(bytes)
                zos.closeEntry()
            }
        }

        return Result.success(outputFile)
    }

    fun verifyPnk(file: File): PnkVerifyResult {
        if (!file.exists()) {
            return PnkVerifyResult(false, "File does not exist.", 0L, 0)
        }
        val size = file.length()
        if (size > MAX_ARCHIVE_BYTES) {
            return PnkVerifyResult(false, "Archive exceeds 64 MiB limit.", size, 0)
        }

        return runCatching {
            ZipFile(file).use { zf ->
                val entries = zf.entries().toList()
                if (entries.isEmpty()) {
                    return@runCatching PnkVerifyResult(false, "Empty .pnk archive.", size, 0)
                }
                if (entries.size > MAX_ENTRIES) {
                    return@runCatching PnkVerifyResult(false, "Too many entries (${entries.size} > $MAX_ENTRIES).", size, entries.size)
                }

                val first = entries.first()
                if (first.name != "kit.toml") {
                    return@runCatching PnkVerifyResult(false, "First ZIP entry must be kit.toml (found ${first.name}).", size, entries.size)
                }
                if (first.method != ZipEntry.STORED) {
                    return@runCatching PnkVerifyResult(false, "kit.toml must be stored uncompressed (method 0).", size, entries.size)
                }

                val kitBytes = zf.getInputStream(first).use { readBoundedBytes(it, 1024L * 1024L) }
                    ?: return@runCatching PnkVerifyResult(false, "kit.toml exceeds 1 MiB limit.", size, entries.size)
                val kitText = kitBytes.toString(Charsets.UTF_8)
                if (kitText.contains("\r")) {
                    return@runCatching PnkVerifyResult(false, "kit.toml must use LF line endings only.", size, entries.size)
                }
                if (!kitText.trimStart().startsWith("format = \"pnk/1\"")) {
                    return@runCatching PnkVerifyResult(false, "kit.toml must start with format = \"pnk/1\".", size, entries.size)
                }

                val payload = linkedMapOf<String, ByteArray>()
                val seen = hashSetOf<String>()
                var totalUncompressed = kitBytes.size.toLong()
                for (e in entries) {
                    if (e.isDirectory) continue
                    if (!seen.add(e.name)) {
                        return@runCatching PnkVerifyResult(false, "Duplicate entry in .pnk archive: ${e.name}", size, entries.size)
                    }
                    val violation = checkZeroGameData(e.name)
                    if (violation != null) {
                        return@runCatching PnkVerifyResult(false, violation, size, entries.size)
                    }
                    if (e.name != "kit.toml" && e.name != "kit.sig" && e.name != "kit.cert") {
                        val remaining = MAX_ARCHIVE_BYTES - totalUncompressed
                        val data = zf.getInputStream(e).use { readBoundedBytes(it, remaining) }
                            ?: return@runCatching PnkVerifyResult(false, "Uncompressed payload exceeds 64 MiB limit.", size, entries.size)
                        totalUncompressed += data.size
                        payload[e.name] = data
                    }
                }

                val gameTsvBytes = payload["profile/game.tsv"]
                    ?: return@runCatching PnkVerifyResult(false, "Missing profile/game.tsv required by Peanuts Native.", size, entries.size)
                val gameTsvText = gameTsvBytes.toString(Charsets.UTF_8)
                for (reqKey in listOf("title_id\t", "name\t", "romfs_marker\t", "shader_note\t")) {
                    if (!gameTsvText.contains(reqKey)) {
                        return@runCatching PnkVerifyResult(false, "profile/game.tsv is missing required key: ${reqKey.trim()}", size, entries.size)
                    }
                }

                val shaderMapBytes = payload["profile/shader_map.tsv"]
                    ?: payload["shaders/base/shader_map.tsv"]
                    ?: return@runCatching PnkVerifyResult(false, "Missing profile/shader_map.tsv.", size, entries.size)
                val shaderRows = countShaderDataRows(shaderMapBytes.toString(Charsets.UTF_8))
                val isNoNvn = gameTsvText.contains("no nvn shaders", ignoreCase = true)
                if (shaderRows == 0 && !isNoNvn) {
                    return@runCatching PnkVerifyResult(false, "shader_map.tsv has 0 shader rows.", size, entries.size)
                }

                val expectedDigests = computeModuleDigests(payload)
                for ((mod, sha) in expectedDigests) {
                    val expectedNeedle = "sha256 = \"$sha\""
                    if (!kitText.contains(expectedNeedle)) {
                        return@runCatching PnkVerifyResult(
                            false,
                            "Module digest mismatch for [$mod] in kit.toml.",
                            size,
                            entries.size,
                        )
                    }
                }

                val shaderDesc = if (shaderRows == 0 && isNoNvn) "no NVN shaders (runtime GL/VK)" else "$shaderRows shader rows"
                PnkVerifyResult(
                    passed = true,
                    summary = "Verified .pnk v1 (${entries.size} entries, $shaderDesc, game.tsv + runtime.toml valid).",
                    archiveSizeBytes = size,
                    entryCount = entries.size,
                )
            }
        }.getOrElse { err ->
            PnkVerifyResult(false, "Invalid .pnk archive: ${err.message}", size, 0)
        }
    }

    /**
     * Canonical sha256sum-style module digest matching davdxpx/peanuts-kits.
     */
    fun computeModuleDigests(payload: Map<String, ByteArray>): Map<String, String> {
        val digests = linkedMapOf<String, String>()

        payload["compat.toml"]?.let { bytes ->
            digests["compat"] = canonicalFilesDigest(listOf("compat.toml" to bytes))
        }

        for (mod in MODULE_DIRS.sorted()) {
            val prefix = "$mod/"
            val modFiles = payload.entries
                .filter { it.key.startsWith(prefix) }
                .sortedBy { it.key }
                .map { it.key to it.value }
            if (modFiles.isNotEmpty()) {
                digests[mod] = canonicalFilesDigest(modFiles)
            }
        }
        return digests
    }

    private fun canonicalFilesDigest(files: List<Pair<String, ByteArray>>): String {
        val sb = StringBuilder()
        for ((relPath, bytes) in files.sortedBy { it.first }) {
            sb.append(sha256Hex(bytes)).append("  ").append(relPath).append('\n')
        }
        return sha256Hex(sb.toString().toByteArray(Charsets.UTF_8))
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(bytes).joinToString("") { "%02x".format(it) }
    }

    private fun normalizeBuildId(raw: String): String {
        val clean = raw.trim()
        return if (BUILD_HEX_RE.matches(clean)) clean.uppercase(Locale.US) else "0000000000000000"
    }

    private fun normalizeVersion(raw: String): String {
        val v = raw.trim()
        return if (v.isBlank() || v.equals("v0", ignoreCase = true)) "1.0.0" else v
    }

    private fun normalizeVersionTag(raw: String): String {
        val v = raw.trim().lowercase(Locale.US)
        if (Regex("^v\\d+$").matches(v)) return v
        val digits = Regex("\\bv(\\d+)\\b").find(v)?.groupValues?.getOrNull(1)
        return if (digits != null) "v$digits" else "v0"
    }

    private fun buildGameTsv(spec: PnkBuildSpec, titleId: String): String {
        val ver = normalizeVersion(spec.gameVersion)
        val vTag = normalizeVersionTag(spec.gameVersion)
        val mainId = normalizeBuildId(spec.buildId).lowercase(Locale.US)
        val cleanName = spec.gameName.replace('\t', ' ').replace('\n', ' ').trim().ifBlank { titleId }
        val marker = spec.romfsMarker.orEmpty().replace('\t', ' ').replace('\n', ' ').trim()
        val engine = normalizeEngine(spec.engineFamily)
        val modulesLine = spec.exefsModules
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals("rtld", ignoreCase = true) && !it.equals("main.npdm", ignoreCase = true) }
            .ifEmpty { if (spec.noNvnShaders) listOf("main", "sdk") else listOf("main", "subsdk0", "sdk") }
            .joinToString(" ")
        val shaderGroups = when {
            spec.noNvnShaders -> "/=romfs"
            engine == "ue4" || engine == "ue5" -> "ShaderArchive-Global-=global ShaderArchive-=game /Content/Paks/=paks /Content/Shaders/=shaders"
            engine == "unity" -> "/Data/=data /StreamingAssets/=assets"
            else -> "/Shader/=shaders"
        }

        return normalizeLf(
            buildString {
                append("title_id\t$titleId\n")
                append("program_id\t$titleId\n")
                append("name\t$cleanName\n")
                append("app_category\tpublic.app-category.action-games\n")
                append("screen_mode\tdefault\n")
                append("pad_layout\tfull\n")
                append("build\t$vTag\t$ver\tmain=$mainId\n")
                val updTag = spec.updateVersionTag?.trim()?.ifEmpty { null }
                val updVer = spec.updateDisplayVersion?.trim()?.ifEmpty { null }
                val updMain = spec.updateBuildId?.trim()?.ifEmpty { null }?.let { normalizeBuildId(it).lowercase(Locale.US) }
                if (updTag != null && updVer != null && updMain != null && updTag != vTag) {
                    append("build\t$updTag\t$updVer\tmain=$updMain\n")
                    append("package\t$updTag\n")
                    append("shader_versions\t$vTag $updTag\n")
                } else {
                    append("package\t$vTag\n")
                    append("shader_versions\t$vTag\n")
                }
                append("modules\t$modulesLine\n")
                append("romfs_marker\t$marker\n")
                when (engine) {
                    "ue4", "ue5" -> {
                        append("mem_reserve\t0x1028000000\n")
                        append("mem_alias\t0x1000000000\n")
                        append("mem_stack\t0x10000000\n")
                        append("app_pool\t0xCD500000\n")
                        append("sys_resource\t0x5000000\n")
                        append("address_space\t39\n")
                    }
                    "unity" -> {
                        append("mem_reserve\t0x140000000\n")
                        append("mem_alias\t0x118000000\n")
                        append("mem_map_limit\ton\n")
                        append("mem_stack\t0x10000000\n")
                        append("app_pool\t0xCD500000\n")
                        append("sys_resource\t0x1000000\n")
                        val unityAs = spec.addressSpaceBits?.takeIf { it in setOf(36, 39) } ?: 39
                        append("address_space\t$unityAs\n")
                    }
                    else -> {
                        val isMk11 = titleId.equals("0100F2200C984000", ignoreCase = true)
                        append("mem_reserve\t0x100000000\n")
                        append("mem_alias\t0x10000000\n")
                        append("mem_stack\t0x10000000\n")
                        append("app_pool\t0xCD500000\n")
                        val isGameMaker = spec.engineFamily.equals("gamemaker", ignoreCase = true)
                        append("sys_resource\t${if (isGameMaker || isMk11) "0x0" else "0x2000000"}\n")
                        val asBits = spec.addressSpaceBits?.takeIf { it in setOf(36, 39) } ?: if (isMk11) 36 else null
                        asBits?.let {
                            append("address_space\t$it\n")
                        }
                        if (isMk11) {
                            append("depth_mode\tzero\n")
                            append("mem_map_limit\ttrue\n")
                            append("option\tDM_NET_CLOCK\tOffline network clock\tAnswers network clock queries from the device clock so offline startup does not stall. Restart the game to apply.\trestart\n")
                            append("option\tDM_VK_IMG_UPGRADE_HELD\tHeld texture storage upgrade\tAllows compute shaders to write held display textures without flickering. Restart the game to apply.\trestart\n")
                            append("recommend\tany\tpso_async=off\n")
                            append("recommend\tany\toption.DM_NET_CLOCK=on\n")
                            append("recommend\tany\toption.DM_VK_IMG_UPGRADE_HELD=on\n")
                        }
                    }
                }
                val memUsedBytes = resolveMemUsedBytes(spec.exefsTotalMemoryBytes)
                if (memUsedBytes > DEFAULT_MEM_USED_BYTES) {
                    append("mem_used\t0x${memUsedBytes.toString(16).uppercase(Locale.US)}\n")
                }
                append("shader_groups\t$shaderGroups\n")
                if (spec.noNvnShaders) {
                    val apiLabel = if (spec.graphicsApi.equals("vulkan", ignoreCase = true)) "Vulkan" else "OpenGL ES / EGL"
                    append("shader_note\t$cleanName ($apiLabel; no NVN shaders — compiled at runtime)\n")
                } else {
                    append("shader_note\t$cleanName shaders ($engine)\n")
                }
            }
        )
    }

    private fun buildKitToml(spec: PnkBuildSpec, titleId: String, moduleDigests: Map<String, String>): String {
        val engine = normalizeEngine(spec.engineFamily)
        val ver = normalizeVersion(spec.gameVersion)
        val mainId = normalizeBuildId(spec.buildId)
        val released = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

        val sb = StringBuilder()
        sb.append("format = \"pnk/1\"\n")
        sb.append("id = \"peanuts/${titleId.lowercase(Locale.US)}\"\n")
        sb.append("title_id = \"$titleId\"\n")
        sb.append("name = \"${escapeToml(spec.gameName)}\"\n")
        sb.append("version = \"${escapeToml(ver)}\"\n")
        sb.append("released = \"$released\"\n")
        sb.append("license = \"GPL-3.0-only\"\n")
        sb.append("source = \"https://github.com/davdxpx/peanuts-kits/tree/main/kits/$titleId\"\n\n")

        sb.append("[abi]\n")
        sb.append("core_api = 2\n")
        sb.append("min_app = \"0.2.3\"\n")
        sb.append("profile_schema = 8\n")
        sb.append("shader_chain = 2\n\n")

        sb.append("[game]\n")
        sb.append("program_id = \"$titleId\"\n")
        sb.append("engine = \"$engine\"\n")
        if (!spec.romfsMarker.isNullOrBlank()) {
            sb.append("romfs_marker = \"${escapeToml(spec.romfsMarker)}\"\n")
        }

        sb.append("\n[builds.\"${escapeToml(ver)}\"]\n")
        sb.append("main = \"$mainId\"\n")
        sb.append("status = \"experimental\"\n")
        sb.append("shaders = \"base\"\n\n")
        val updVerKit = spec.updateDisplayVersion?.trim()?.ifEmpty { null }
        val updMainKit = spec.updateBuildId?.trim()?.ifEmpty { null }?.let { normalizeBuildId(it) }
        if (updVerKit != null && updMainKit != null && updVerKit != ver) {
            sb.append("[builds.\"${escapeToml(updVerKit)}\"]\n")
            sb.append("main = \"$updMainKit\"\n")
            sb.append("status = \"experimental\"\n")
            sb.append("shaders = \"base\"\n\n")
        }

        sb.append("[capabilities]\n")
        sb.append("runtime_tuning = true\n")
        sb.append("typed_patches = false\n")
        sb.append("raw_code_cuts = false\n")
        sb.append("content_recipes = false\n")
        sb.append("native_screen_fill = false\n")
        sb.append("custom_readers = false\n")
        sb.append("anchors = false\n\n")

        sb.append("[modules]\n")
        for ((mod, sha) in moduleDigests.entries.sortedBy { it.key }) {
            val impact = MODULE_IMPACT[mod] ?: "play"
            sb.append("$mod = { sha256 = \"$sha\", impact = \"$impact\" }\n")
        }
        return normalizeLf(sb.toString())
    }

    private fun buildRuntimeToml(spec: PnkBuildSpec, titleId: String): String {
        val engine = normalizeEngine(spec.engineFamily)
        val ver = normalizeVersion(spec.gameVersion)
        val vTag = normalizeVersionTag(spec.gameVersion)
        val mainId = normalizeBuildId(spec.buildId).lowercase(Locale.US)
        val preset = when (engine) {
            "ue3" -> "ue3_v1"
            "ue4" -> "ue4_v1"
            "ue5" -> "ue5_v1"
            "unity" -> "unity_modern_v1"
            "nintendo" -> "nintendo_sead_v1"
            else -> "custom_v1"
        }
        val runtimeFamily = when (engine) {
            "ue3" -> "ue3"
            "ue4" -> "ue4"
            "ue5" -> "ue5"
            "unity" -> "unity_modern"
            "nintendo" -> "nintendo_sead"
            else -> "custom"
        }
        val marker = spec.romfsMarker?.takeIf { it.isNotBlank() } ?: ""

        return normalizeLf(
            buildString {
                append("format = \"pnk-runtime/1\"\n")
                append("driver_rules = []\n")
                append("options = []\n\n")

                append("[engine]\n")
                append("family = \"$runtimeFamily\"\n")
                append("preset = \"$preset\"\n\n")

                val memReserveVal = when (engine) {
                    "ue4", "ue5" -> 0x1028000000L
                    "unity" -> 0x140000000L
                    else -> 0x100000000L
                }
                val memAliasVal = when (engine) {
                    "ue4", "ue5" -> 0x1000000000L
                    "unity" -> 0x118000000L
                    else -> 0x10000000L
                }
                val sysResourceVal = when (engine) {
                    "ue4", "ue5" -> 0x5000000L
                    "unity" -> 0x1000000L
                    else -> 0x2000000L
                }
                val asBitsVal = when (engine) {
                    "ue4", "ue5" -> 39
                    "unity" -> spec.addressSpaceBits?.takeIf { it in setOf(36, 39) } ?: 39
                    else -> spec.addressSpaceBits?.takeIf { it in setOf(36, 39) } ?: 36
                }
                val memMapLimitVal = true

                val memUsedVal = resolveMemUsedBytes(spec.exefsTotalMemoryBytes)

                append("[memory]\n")
                append("mem_reserve = $memReserveVal\n")
                append("mem_alias = $memAliasVal\n")
                append("sys_resource = $sysResourceVal\n")
                append("app_pool = 3444572160\n")
                append("mem_stack = 268435456\n")
                append("mem_used = $memUsedVal\n")
                append("address_space_bits = $asBitsVal\n")
                append("stdalloc_cap = 0\n")
                append("mem_map_limit = $memMapLimitVal\n\n")

                append("[pacing]\n")
                append("fps_limit = 0\n")
                append("fps_limit_max = 0\n")
                append("fps_limit_min = 0\n")
                append("fps_target = 0\n")
                append("fps_modes = []\n")
                append("present_interval = \"game\"\n")
                append("fps_limit_present = false\n")
                append("fps_hold = true\n")
                append("fps_owned_default = false\n")
                append("fps_step_elapsed = false\n\n")

                append("[display_defaults]\n")
                append("op_mode = \"auto\"\n")
                append("perf_mode = \"follow\"\n")
                append("screen_mode = \"default\"\n")
                append("screen_mode_free = false\n")
                append("needs_firmware_fonts = false\n")
                append("movie_nv12_colorspace = 0\n")
                append("avc_low_latency = true\n\n")

                append("[policies.gpu]\n")
                append("tex_residency = \"standard\"\n")
                append("tex_upload_track = \"follow\"\n")
                append("tex_linger = \"off\"\n")
                append("tex_soft_mips = 0\n")
                append("render_pass = \"dynamic\"\n")
                append("barrier_mode = \"coalesced\"\n")
                append("pso_prep = \"seeded_and_learned\"\n")
                val isMk11 = titleId.equals("0100F2200C984000", ignoreCase = true)
                append("pso_async = \"${if (isMk11) "off" else "async_skip_warm"}\"\n")
                append("sparse_textures = \"auto\"\n")
                append("render_cond = true\n")
                append("gpu_timestamps = \"segment\"\n")
                append("image_raw32 = false\n")
                append("tbuf_copy = true\n")
                append("mem_fileback = true\n")
                append("pool_giveback = \"sync\"\n")
                append("push_desc_qcom_old = true\n")
                append("sb_gw = false\n")
                append("fg_grid = false\n")
                append("fg_compositor_rotate = false\n\n")

                append("[policies.nvn]\n")
                append("replay_threading = \"worker\"\n")
                append("dirty_block_kb = 64\n")
                append("vconv_range = true\n\n")

                append("[policies.host]\n")
                append("thread_pacing = \"power_save\"\n")
                append("spin_budget_us = 25\n")
                append("core_preempt = \"off\"\n")
                append("alloc_big_align = true\n")
                append("audio_clock = \"frames\"\n")
                append("audio_feeder_ring = true\n")
                append("ikb_appear_delay = 0\n")
                append("ikb_word_guard = false\n\n")

                append("[policies.power]\n")
                append("gpu_floor = \"off\"\n")
                append("adpf = \"hint_only\"\n")
                append("thermal_cap_30fps = false\n\n")

                val updTagRt = spec.updateVersionTag?.trim()?.ifEmpty { null }
                val updVerRt = spec.updateDisplayVersion?.trim()?.ifEmpty { null }
                val updMainRt = spec.updateBuildId?.trim()?.ifEmpty { null }?.let { normalizeBuildId(it).lowercase(Locale.US) }
                val hasUpdateRt = updTagRt != null && updVerRt != null && updMainRt != null && updTagRt != vTag
                val pkgTagRt = if (hasUpdateRt) updTagRt!! else vTag

                append("[metadata]\n")
                append("title_id = \"$titleId\"\n")
                append("program_id = \"$titleId\"\n")
                append("name = \"${escapeToml(spec.gameName)}\"\n")
                append("package = \"$pkgTagRt\"\n")
                if (marker.isNotEmpty()) {
                    append("romfs_marker = \"${escapeToml(marker)}\"\n")
                }
                append("shader_note = \"${escapeToml(spec.gameName)} shaders\"\n")
                append("baseline = 0\n")
                append("builds = [\n")
                append("    \"$vTag\\t${escapeToml(ver)}\\tmain=$mainId\",\n")
                if (hasUpdateRt) {
                    append("    \"$updTagRt\\t${escapeToml(updVerRt!!)}\\tmain=$updMainRt\",\n")
                }
                append("]\n")
                append("android_builds = []\n")
                append("cheats = []\n")
                append("devtools = []\n")
                append("graphics_scale = []\n")
                append("scene_arg = []\n\n")

                append("[legacy_env]\n")
            }
        )
    }

    private fun buildCompatToml(spec: PnkBuildSpec): String {
        val ver = normalizeVersion(spec.gameVersion)
        return normalizeLf(
            buildString {
                append("format = \"pnk-compat/1\"\n\n")
                append("[overall]\n")
                append("status = \"boots\"\n")
                append("confidence = \"experimental\"\n")
                append("tested_versions = [\"${escapeToml(ver)}\"]\n")
                append("recommended_version = \"${escapeToml(ver)}\"\n")
                append("summary = \"Experimental pnk/1 kit for ${escapeToml(spec.gameName)}.\"\n")
            }
        )
    }

    internal fun countShaderDataRows(tsv: String): Int {
        return normalizeLf(tsv).lines().count { line ->
            val s = line.trim()
            s.isNotEmpty() &&
                !s.startsWith("#") &&
                !s.startsWith("hash\t") &&
                !s.startsWith("package\t") &&
                !s.startsWith("key\t") &&
                !s.startsWith("path\t")
        }
    }

    /**
     * Preserves real Peanuts Native shader_split.py shader_map.tsv verbatim (LF-normalized),
     * while still normalizing legacy 2-column or path\tsize tables for unit tests.
     */
    private fun normalizeShaderMap(rawTsv: String): String {
        val lf = normalizeLf(rawTsv)
        val nonBlank = lf.lines().filter { it.isNotBlank() }
        if (nonBlank.isEmpty()) return "hash\tname\n"

        // Real Peanuts Native shader_split.py output starts with `#` comments or has >= 4 tab columns.
        val firstData = nonBlank.firstOrNull { !it.trimStart().startsWith("#") } ?: return lf
        if (nonBlank.first().trimStart().startsWith("#") || firstData.split("\t").size >= 4 || firstData.startsWith("hash\tname")) {
            return if (lf.endsWith("\n")) lf else "$lf\n"
        }

        val out = StringBuilder("hash\tname\n")
        for (ln in nonBlank) {
            if (ln.startsWith("path\t") || ln.startsWith("hash\t")) continue
            val cols = ln.split("\t")
            val name = cols.firstOrNull()?.trim().orEmpty()
            if (name.isBlank()) continue
            val hash = sha256Hex(name.toByteArray(Charsets.UTF_8)).take(16)
            out.append(hash).append('\t').append(name).append('\n')
        }
        return out.toString()
    }

    private fun normalizeEngine(raw: String): String {
        return when (raw.lowercase(Locale.US)) {
            "nintendo", "ue4", "ue5", "unity", "custom" -> raw.lowercase(Locale.US)
            "tiger", "telltale" -> "custom"
            else -> "custom"
        }
    }

    private fun normalizeLf(s: String): String = s.replace("\r\n", "\n").replace("\r", "\n")

    private fun escapeToml(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"")
}
