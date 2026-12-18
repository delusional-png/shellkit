package dev.shellkit.app.engine

import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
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

    private val FORBIDDEN_NAMES = setOf(
        "prod.keys", "title.keys", "dev.keys", "main.npdm", "vk_prewarm.bin"
    )
    private val FORBIDDEN_EXTS = setOf(
        ".nsp", ".nsz", ".xci", ".xcz", ".nca", ".ncz", ".nso", ".nro", ".nup",
        ".spv", ".keys", ".key", ".pem", ".p12", ".minisign"
    )
    private val MODULE_DIRS = setOf(
        "profile", "shaders", "seeds", "display", "presets",
        "ux", "content", "compat", "mods", "readers"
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
        payload["profile/runtime.toml"] = buildRuntimeToml(spec).toByteArray(Charsets.UTF_8)
        payload["compat.toml"] = buildCompatToml(spec).toByteArray(Charsets.UTF_8)
        payload["shaders/index.tsv"] = normalizeLf(spec.shaderIndexTsv).toByteArray(Charsets.UTF_8)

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
                val expectedLine = "$mod = \"$sha\""
                if (!kitText.contains(expectedLine)) {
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

    private fun computeModuleDigests(payload: Map<String, ByteArray>): Map<String, String> {
        val grouped = linkedMapOf<String, MutableList<Pair<String, ByteArray>>>()
        for ((path, bytes) in payload.entries.sortedBy { it.key }) {
            val top = path.substringBefore('/', "")
            if (top in MODULE_DIRS) {
                grouped.getOrPut(top) { mutableListOf() }.add(path to bytes)
            }
        }
        val digests = linkedMapOf<String, String>()
        for ((mod, list) in grouped.entries.sortedBy { it.key }) {
            val md = MessageDigest.getInstance("SHA-256")
            for ((path, bytes) in list.sortedBy { it.first }) {
                md.update(path.toByteArray(Charsets.UTF_8))
                md.update(0)
                md.update(bytes)
            }
            digests[mod] = md.digest().joinToString("") { "%02x".format(it) }
        }
        return digests
    }

    private fun buildKitToml(spec: PnkBuildSpec, titleId: String, moduleDigests: Map<String, String>): String {
        val engine = normalizeEngine(spec.engineFamily)
        val ver = spec.gameVersion.ifBlank { "v0" }
        val mainId = spec.buildId.ifBlank { "unknown" }
        val sb = StringBuilder()
        sb.append("format = \"pnk/1\"\n\n")
        sb.append("[abi]\n")
        sb.append("core_api = 2\n")
        sb.append("min_app = \"0.3.0\"\n")
        sb.append("profile_schema = 8\n")
        sb.append("shader_chain = 2\n")
        sb.append("engine_baseline = 4\n\n")
        sb.append("[game]\n")
        sb.append("program_id = \"$titleId\"\n")
        sb.append("name = \"${escapeToml(spec.gameName)}\"\n")
        sb.append("engine = \"$engine\"\n")
        if (!spec.romfsMarker.isNullOrBlank()) {
            sb.append("romfs_marker = \"${escapeToml(spec.romfsMarker)}\"\n")
        }
        sb.append("\n[builds.\"$ver\"]\n")
        sb.append("main = \"${escapeToml(mainId)}\"\n")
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
        for ((mod, sha) in moduleDigests) {
            sb.append("$mod = \"$sha\"\n")
        }
        return normalizeLf(sb.toString())
    }

    private fun buildRuntimeToml(spec: PnkBuildSpec): String {
        val engine = normalizeEngine(spec.engineFamily)
        return buildString {
            append("format = \"pnk-runtime/1\"\n\n")
            append("[engine]\n")
            append("family = \"$engine\"\n")
            append("preset = \"default\"\n\n")
            append("[pacing]\n")
            append("fps_target = 30\n")
        }
    }

    private fun buildCompatToml(spec: PnkBuildSpec): String {
        return buildString {
            append("format = \"pnk-compat/1\"\n")
            append("grade = \"untested\"\n")
            append("confidence = \"experimental\"\n")
            append("game = \"${escapeToml(spec.gameName)}\"\n")
        }
    }

    private fun normalizeEngine(raw: String): String {
        return when (raw.lowercase(Locale.US)) {
            "nintendo", "ue4", "ue5", "unity", "custom" -> raw.lowercase(Locale.US)
            "tiger", "telltale" -> "custom"
            else -> "unknown"
        }
    }

    private fun normalizeLf(s: String): String = s.replace("\r\n", "\n").replace("\r", "\n")

    private fun escapeToml(s: String): String = s.replace("\\", "\\\\").replace("\"", "\\\"")
}
