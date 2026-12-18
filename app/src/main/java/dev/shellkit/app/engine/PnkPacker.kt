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
    private val BUILD_HEX_RE = Regex("^[0-9A-Fa-f]{16,64}$")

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

    fun pack(spec: PnkBuildSpec, outputFile: File): Result<File> {
        val titleId = spec.titleId.uppercase(Locale.US)
        if (!Regex("^[0-9A-F]{16}$").matches(titleId)) {
            return Result.failure(IllegalArgumentException("Invalid 16-hex Title ID: $titleId"))
        }

        val payload = linkedMapOf<String, ByteArray>()
        payload["compat.toml"] = buildCompatToml(spec).toByteArray(Charsets.UTF_8)
        payload["profile/runtime.toml"] = buildRuntimeToml(spec).toByteArray(Charsets.UTF_8)
        payload["shaders/base/shader_map.tsv"] = normalizeShaderMap(spec.shaderIndexTsv).toByteArray(Charsets.UTF_8)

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

        ZipFile(file).use { zf ->
            val entries = zf.entries().toList()
            if (entries.isEmpty()) {
                return PnkVerifyResult(false, "Empty .pnk archive.", size, 0)
            }
            if (entries.size > MAX_ENTRIES) {
                return PnkVerifyResult(false, "Too many entries (${entries.size} > $MAX_ENTRIES).", size, entries.size)
            }

            val first = entries.first()
            if (first.name != "kit.toml") {
                return PnkVerifyResult(false, "First ZIP entry must be kit.toml (found ${first.name}).", size, entries.size)
            }
            if (first.method != ZipEntry.STORED) {
                return PnkVerifyResult(false, "kit.toml must be stored uncompressed (method 0).", size, entries.size)
            }

            val kitText = zf.getInputStream(first).bufferedReader(Charsets.UTF_8).readText()
            if (kitText.contains("\r")) {
                return PnkVerifyResult(false, "kit.toml must use LF line endings only.", size, entries.size)
            }
            if (!kitText.trimStart().startsWith("format = \"pnk/1\"")) {
                return PnkVerifyResult(false, "kit.toml must start with format = \"pnk/1\".", size, entries.size)
            }

            val payload = linkedMapOf<String, ByteArray>()
            for (e in entries) {
                if (e.isDirectory) continue
                val violation = checkZeroGameData(e.name)
                if (violation != null) {
                    return PnkVerifyResult(false, violation, size, entries.size)
                }
                if (e.name != "kit.toml" && e.name != "kit.sig" && e.name != "kit.cert") {
                    payload[e.name] = zf.getInputStream(e).readBytes()
                }
            }

            val expectedDigests = computeModuleDigests(payload)
            for ((mod, sha) in expectedDigests) {
                val expectedNeedle = "sha256 = \"$sha\""
                if (!kitText.contains(expectedNeedle)) {
                    return PnkVerifyResult(
                        false,
                        "Module digest mismatch for [$mod] in kit.toml.",
                        size,
                        entries.size,
                    )
                }
            }

            return PnkVerifyResult(
                passed = true,
                summary = "Verified .pnk v1 (${entries.size} entries, zero game data, module digests valid).",
                archiveSizeBytes = size,
                entryCount = entries.size,
            )
        }
    }

    /**
     * Canonical sha256sum-style module digest matching davdxpx/peanuts-kits validate_kits.py.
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

    private fun buildKitToml(spec: PnkBuildSpec, titleId: String, moduleDigests: Map<String, String>): String {
        val engine = normalizeEngine(spec.engineFamily)
        val ver = normalizeVersion(spec.gameVersion)
        val mainId = normalizeBuildId(spec.buildId)
        val released = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

        val sb = StringBuilder()
        sb.append("format = \"pnk/1\"\n")
        sb.append("id = \"shellkit/${titleId.lowercase(Locale.US)}\"\n")
        sb.append("title_id = \"$titleId\"\n")
        sb.append("name = \"${escapeToml(spec.gameName)}\"\n")
        sb.append("version = \"${escapeToml(ver)}\"\n")
        sb.append("released = \"$released\"\n")
        sb.append("authors = [\"shellkit\"]\n")
        sb.append("license = \"GPL-3.0-only\"\n")
        sb.append("summary = \"Generated by ShellKit (zero game data) matching pnk/1 and pnk-runtime/1 schemas.\"\n\n")

        sb.append("[abi]\n")
        sb.append("core_api = 2\n")
        sb.append("min_app = \"0.3.0\"\n")
        sb.append("profile_schema = 8\n")
        sb.append("shader_chain = 2\n")
        sb.append("engine_baseline = 4\n\n")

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

    private fun buildRuntimeToml(spec: PnkBuildSpec): String {
        val engine = normalizeEngine(spec.engineFamily)
        val preset = when (engine) {
            "ue4" -> "ue4_lean_v1"
            "ue5" -> "ue5_lean_v1"
            "unity" -> "unity_default_v1"
            else -> "default"
        }
        return normalizeLf(
            buildString {
                append("format = \"pnk-runtime/1\"\n\n")
                append("[engine]\n")
                append("family = \"$engine\"\n")
                append("preset = \"$preset\"\n\n")
                append("[memory]\n")
                append("app_pool_bytes = 0xCD500000\n")
                append("heap_size_bytes = 0x40000000\n")
                append("stack_size_kb = 1024\n")
                append("mem_mode = \"standard\"\n\n")
                append("[policies.gpu]\n")
                append("tex_residency = \"standard\"\n")
                append("tex_coherency = \"gpu_only\"\n")
                append("tex_linger = \"off\"\n")
                append("barrier_mode = \"coalesced\"\n")
                append("pso_prewarm = \"async_seeded\"\n")
                append("sparse_textures = \"auto\"\n\n")
                append("[policies.nvn]\n")
                append("cmd_batching = \"aggressive\"\n")
                append("dirty_scan = \"off\"\n\n")
                append("[policies.host]\n")
                append("thread_pacing = \"power_save\"\n")
                append("spin_budget_us = 25\n")
                append("audio_sync = \"adaptive\"\n")
                append("fs_prefetch = \"streaming\"\n")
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
                append("summary = \"ShellKit generated pnk/1 kit for ${escapeToml(spec.gameName)}.\"\n")
            }
        )
    }

    private fun normalizeShaderMap(rawTsv: String): String {
        val lines = normalizeLf(rawTsv).lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return "hash\tname\n"
        if (lines.first().startsWith("hash\tname")) {
            return lines.joinToString("\n") + "\n"
        }
        val out = StringBuilder("hash\tname\n")
        for (ln in lines) {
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
