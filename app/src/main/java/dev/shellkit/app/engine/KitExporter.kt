package dev.shellkit.app.engine

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone
import java.util.TreeMap
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

enum class KitFormat(val label: String, val extension: String) {
    BUILD_KIT("Build Kit (.zip)", "zip"),
    PNK_V1("PNK Kit (v1)", "pnk"),
}

enum class KitFpsCapMode(
    val chipLabel: String,
    val maxFps: Int,
    val note: String,
) {
    GAME_OWNED(
        chipLabel = "Game owned",
        maxFps = 0,
        note = "Safe default. Keeps the game's native Switch frame rate — no speed-up or slow-down on frame-counted games.",
    ),
    OPT_IN_60(
        chipLabel = "Up to 60 fps",
        maxFps = 60,
        note = "Unlocks Game owned + 60/45/40/30/20 fps caps in Peanuts Native (present-paced). For delta-time games; switch back to Game owned if speed changes.",
    ),
    OPT_IN_90(
        chipLabel = "Up to 90 fps",
        maxFps = 90,
        note = "Unlocks Game owned + 90/60/45/40/30/20 fps caps on high-Hz displays (present-paced). For delta-time games.",
    ),
    OPT_IN_120(
        chipLabel = "Up to 120 fps",
        maxFps = 120,
        note = "Unlocks Game owned + 120/90/60/45/40/30/20 fps caps on high-Hz displays (present-paced). For delta-time games.",
    ),
}

data class DiscoveredProfile(
    val titleId: String,
    val name: String,
    val dirPath: String,
    val versions: List<String>,
    val shaderCount: Int,
    val hasGameTsv: Boolean,
    val hasShaderMap: Boolean,
    val detectedEngine: String,
    val totalBytes: Long,
)

data class KitExportOptions(
    val kitVersion: String = "1.0.0",
    val sourceLabel: String = "",
    val authorName: String = "",
    val engineOverride: String = "auto",
    val indexColumnCount: Int = 57,
    val profileBinTarget: ProfileBinTarget = ProfileBinTarget.PEANUTS_0_2_2_1,
    val fpsCapMode: KitFpsCapMode = KitFpsCapMode.GAME_OWNED,
)

data class KitExportResult(
    val format: KitFormat,
    val outputFile: File,
    val publicCopyPath: String?,
    val sha256: String,
    val sizeBytes: Long,
    val fileCount: Int,
    val verified: Boolean,
    val warnings: List<String>,
    val summary: String,
)

data class ExportedKitItem(
    val file: File,
    val format: KitFormat,
    val titleId: String,
    val sizeBytes: Long,
    val modifiedAtEpochMs: Long,
    val publicPath: String?,
)

data class KitVerifyReport(
    val ok: Boolean,
    val format: KitFormat,
    val titleId: String,
    val summary: String,
    val errors: List<String>,
    val warnings: List<String>,
)

/**
 * Exports extracted ShellKit profile folders (`game.tsv` + shader TSVs) into:
 * 1. Official Peanuts Native Unsigned Build Kits (`kit-<TID>-unsigned.zip`),
 *    matching `dev.peanuts.build.Kits.unsignedInfo` and `app/build.gradle` `nxKits`.
 * 2. Next-gen `.pnk` v1 Kits (`<TID>-<version>.pnk`),
 *    matching `davdxpx/pnk-crates` (`pnk-format` container + manifest + canonical module digests).
 */
object KitExporter {

    private const val KIT_GAMES_PREFIX = "dm/games/"
    private const val MAX_KIT_BYTES = 64L shl 20
    private const val MAX_UNPACKED_BYTES = 256L shl 20
    private const val MAX_HELD_BYTES = 16L shl 20
    private const val MAX_FIELD_LEN = 80
    private const val INDEX_CODE_COL = 48
    private const val INDEX_OPTIONS_COL = 20
    private val INDEX_WRITES_COLS = intArrayOf(33, 36, 39, 49, 55)
    private val TID_REGEX = Regex("^[0-9A-F]{16}$")
    private val KEY_REGEX = Regex("^[a-z][a-z0-9_]*$")
    private val HEX_BUILD_REGEX = Regex("^[0-9a-fA-F]{1,64}$")

    private val BUILD_KIT_SKIP_NAMES = setOf(
        "README.md",
        "vk_prewarm.bin",
        "vk_programs.bin",
        "pc_build.tsv",
        "patches.tsv",
        "shellkit_build.log",
        ".DS_Store",
    )

    private val PNK_KNOWN_MODULES = setOf(
        "profile", "shaders", "seeds", "display", "presets",
        "ux", "content", "compat", "mods", "readers",
    )

    private val PNK_SHADER_FILES = setOf(
        "shader_map.tsv",
        "shader_facts.tsv",
        "shader_pairs.tsv",
        "pso_pairs.tsv",
        "shader_files.tsv",
        "bf_want.tsv",
        "shader_map.tsv.conflicts.tsv",
        "shader_optional.tsv",
        "pso_manifest.tsv",
    )

    private val FIXED_KIT_TIME_MS: Long = GregorianCalendar(TimeZone.getTimeZone("UTC")).apply {
        clear()
        set(1980, GregorianCalendar.FEBRUARY, 1, 0, 0, 0)
    }.timeInMillis

    private data class ParsedGameTsv(
        val titleId: String,
        val programId: String,
        val name: String,
        val romfsMarker: String,
        val opMode: String,
        val builds: List<BuildRow>,
        val rawMap: Map<String, List<List<String>>>,
        val cleanText: String,
    )

    private data class BuildRow(
        val versionTag: String,
        val displayVersion: String,
        val mainId: String,
        val sdkId: String?,
        val moduleTokens: List<String>,
    )

    /**
     * Scans one or more profile root directories (e.g. `Download/ShellKit_Profiles` and `filesDir/profiles`)
     * and returns discovered `<TITLE_ID>` folders that contain a `game.tsv`.
     */
    fun discoverProfiles(searchRoots: List<File>): List<DiscoveredProfile> {
        val seen = LinkedHashMap<String, DiscoveredProfile>()
        for (root in searchRoots) {
            if (!root.isDirectory) continue
            val children = root.listFiles()?.sortedBy { it.name.uppercase(Locale.US) } ?: continue
            for (dir in children) {
                if (!dir.isDirectory) continue
                val gameTsvFile = File(dir, "game.tsv")
                if (!gameTsvFile.isFile) continue
                val parsed = runCatching { parseGameTsv(gameTsvFile.readBytes()) }.getOrNull() ?: continue
                val tid = parsed.titleId
                if (seen.containsKey(tid)) continue
                val shaderMap = File(dir, "shader_map.tsv")
                val shaderCount = if (shaderMap.isFile) countShaderRows(shaderMap) else 0
                val totalBytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
                seen[tid] = DiscoveredProfile(
                    titleId = tid,
                    name = parsed.name.ifBlank { tid },
                    dirPath = dir.absolutePath,
                    versions = parsed.builds.map { it.displayVersion.ifBlank { it.versionTag } }.distinct(),
                    shaderCount = shaderCount,
                    hasGameTsv = true,
                    hasShaderMap = shaderMap.isFile && shaderMap.length() > 0L,
                    detectedEngine = detectEngine(parsed, dir),
                    totalBytes = totalBytes,
                )
            }
        }
        return seen.values.sortedBy { it.name.lowercase(Locale.US) }
    }

    /**
     * Lists exported Build Kits (`.zip`) and `.pnk` Kits inside the app's kit export directory.
     */
    fun listExportedKits(kitsDir: File, publicKitsRoot: File?): List<ExportedKitItem> {
        if (!kitsDir.isDirectory) return emptyList()
        val files = kitsDir.listFiles()?.filter {
            it.isFile && (it.name.endsWith(".zip", ignoreCase = true) || it.name.endsWith(".pnk", ignoreCase = true))
        } ?: return emptyList()

        return files.sortedByDescending { it.lastModified() }.map { f ->
            val fmt = if (f.name.endsWith(".pnk", ignoreCase = true)) KitFormat.PNK_V1 else KitFormat.BUILD_KIT
            val tidMatch = Regex("[0-9A-Fa-f]{16}").find(f.name)?.value?.uppercase(Locale.US) ?: "UNKNOWN"
            val subDir = if (fmt == KitFormat.PNK_V1) "pnk-kits" else "build-kits"
            val pubFile = publicKitsRoot?.let { File(File(it, subDir), f.name) }
            ExportedKitItem(
                file = f,
                format = fmt,
                titleId = tidMatch,
                sizeBytes = f.length(),
                modifiedAtEpochMs = f.lastModified(),
                publicPath = pubFile?.takeIf { it.isFile }?.absolutePath,
            )
        }
    }

    /**
     * Exports an official Peanuts Native Unsigned Build Kit (`kit-<TID>-unsigned.zip`).
     * Strictly follows `dev.peanuts.build.Kits.unsignedInfo` so Peanuts Native accepts it
     * when "Allow unsigned build kits" is enabled.
     */
    fun exportUnsignedBuildKit(
        profileDir: File,
        outputDir: File,
        publicCopyDir: File? = null,
        options: KitExportOptions = KitExportOptions(),
    ): KitExportResult {
        val gameTsvFile = File(profileDir, "game.tsv")
        require(gameTsvFile.isFile) { "Missing game.tsv in ${profileDir.absolutePath}" }

        val parsed = applyFpsCapMode(parseGameTsv(gameTsvFile.readBytes()), options.fpsCapMode)
        val tid = parsed.titleId
        val warnings = mutableListOf<String>()

        val files = TreeMap<String, ByteArray>()
        var totalUnpacked = 0L

        profileDir.walkTopDown().forEach { f ->
            if (!f.isFile) return@forEach
            val rel = f.relativeTo(profileDir).path.replace('\\', '/')
            if (rel.startsWith("mod_ports/") || rel.contains("__pycache__")) return@forEach
            val baseName = f.name
            if (baseName.endsWith(".py", ignoreCase = true) || baseName.endsWith(".pyc", ignoreCase = true)) {
                warnings += "Skipped code file $rel (unsigned build kits are data-only)"
                return@forEach
            }
            if (baseName in BUILD_KIT_SKIP_NAMES ||
                baseName.endsWith(".log", ignoreCase = true) ||
                baseName.endsWith(".zip", ignoreCase = true) ||
                baseName.endsWith(".pnk", ignoreCase = true) ||
                baseName.equals("profile.bin", ignoreCase = true) ||
                baseName.endsWith(".profile.bin", ignoreCase = true)
            ) {
                return@forEach
            }
            if (rel.contains("..") || rel.startsWith("/")) return@forEach

            val rawBytes = if (rel == "game.tsv") {
                parsed.cleanText.toByteArray(Charsets.UTF_8)
            } else {
                normalizeLfIfText(baseName, f.readBytes())
            }

            if (rawBytes.size.toLong() > MAX_HELD_BYTES) {
                throw IllegalArgumentException(
                    "$rel is ${rawBytes.size / (1024 * 1024)} MB, exceeding Peanuts Native's 16 MB per-file unsigned kit limit."
                )
            }
            totalUnpacked += rawBytes.size.toLong()
            if (totalUnpacked > MAX_UNPACKED_BYTES) {
                throw IllegalArgumentException("Unpacked kit exceeds Peanuts Native's 256 MB limit.")
            }
            files["$KIT_GAMES_PREFIX$tid/$rel"] = rawBytes
        }

        // Play file: use existing profile.bin if provided, otherwise synthesize matching dm_game_profile_t
        val profileBin = File(profileDir, "$tid.profile.bin").takeIf { it.isFile }
            ?: File(profileDir, "profile.bin").takeIf { it.isFile }
        if (profileBin != null) {
            val pb = profileBin.readBytes()
            if (pb.size.toLong() <= MAX_HELD_BYTES) {
                files["profiles/$tid.profile.bin"] = pb
            }
        } else {
            val encoded = RuntimeProfileEncoder.encode(
                titleId = tid,
                programId = parsed.programId,
                name = parsed.name,
                romfsMarker = parsed.romfsMarker,
                builds = parsed.builds.map { it.mainId.lowercase(Locale.US) to it.displayVersion },
                rawMap = parsed.rawMap,
                target = options.profileBinTarget,
            )
            files["profiles/$tid.profile.bin"] = encoded
        }

        val buildDigest = computeBuildKitPartDigest(files, KIT_GAMES_PREFIX)
        val playDigest = computeBuildKitPartDigest(files, "profiles/")
        val shaderInputsDigest = computeShaderInputsDigest(files, tid)
        val profileSchemaHex = files["profiles/$tid.profile.bin"]
            ?.takeIf { it.size >= 8 }
            ?.copyOfRange(0, 8)
            ?.let { toHex(it) }
            ?: ""

        val shaderTotal = files["$KIT_GAMES_PREFIX$tid/shader_map.tsv"]?.let { countShaderRowsBytes(it) } ?: 0
        val colWidth = options.indexColumnCount.coerceIn(50, 80)
        val indexRow = buildUnsignedIndexRow(
            parsed = parsed,
            shaderTotal = shaderTotal,
            shaderInputsDigest = shaderInputsDigest,
            columnCount = colWidth,
        )

        val cleanVersion = sanitizeSingleLineField(options.kitVersion.ifBlank { "1.0.0" })
        val cleanSource = sanitizeSingleLineField(options.sourceLabel.ifBlank { "ShellKit local unsigned kit" })

        val kitTsv = buildString {
            append("format\t1\n")
            append("title_id\t").append(tid).append('\n')
            append("profile_schema\t").append(profileSchemaHex).append('\n')
            append("build\t").append(buildDigest).append('\n')
            append("play\t").append(playDigest).append('\n')
            append("shader_inputs\t").append(shaderInputsDigest).append('\n')
            append("version\t").append(cleanVersion).append('\n')
            append("source\t").append(cleanSource).append('\n')
            append("index\t").append(indexRow).append('\n')
            for ((path, bytes) in files) {
                append("file\t").append(path).append('\t').append(sha256Hex(bytes)).append('\n')
            }
        }

        val zipBytes = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                zos.setComment("ShellKit Unsigned Build Kit")
                writeDeflatedEntry(zos, "kit.tsv", kitTsv.toByteArray(Charsets.UTF_8))
                for ((path, bytes) in files) {
                    writeDeflatedEntry(zos, path, bytes)
                }
            }
            baos.toByteArray()
        }

        if (zipBytes.size.toLong() > MAX_KIT_BYTES) {
            throw IllegalArgumentException("Build kit zip is ${zipBytes.size / (1024 * 1024)} MB, exceeding the 64 MB limit.")
        }

        outputDir.mkdirs()
        val outFile = File(outputDir, "kit-$tid-unsigned.zip")
        outFile.writeBytes(zipBytes)

        val publicPath = copyToPublicDir(outFile, publicCopyDir)
        val verify = verifyUnsignedBuildKit(outFile, expectedIndexColumns = colWidth)
        if (!verify.ok) {
            throw IllegalStateException("Self-verification failed: ${verify.errors.joinToString("; ")}")
        }

        val zipSha = sha256Hex(zipBytes)
        return KitExportResult(
            format = KitFormat.BUILD_KIT,
            outputFile = outFile,
            publicCopyPath = publicPath,
            sha256 = zipSha,
            sizeBytes = zipBytes.size.toLong(),
            fileCount = files.size + 1,
            verified = true,
            warnings = warnings + verify.warnings,
            summary = "Unsigned Build Kit ready for ${parsed.name} ($tid) — $shaderTotal shaders, ${files.size + 1} entries, verified against Peanuts Native rules.",
        )
    }

    /**
     * Verifies an Unsigned Build Kit `.zip` using the exact rules of `dev.peanuts.build.Kits.unsignedInfo`.
     */
    fun verifyUnsignedBuildKit(zipFile: File, expectedIndexColumns: Int? = null): KitVerifyReport {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        if (!zipFile.isFile) {
            return KitVerifyReport(false, KitFormat.BUILD_KIT, "UNKNOWN", "File not found", listOf("File does not exist"), emptyList())
        }
        if (zipFile.length() > MAX_KIT_BYTES) {
            errors += "Zip exceeds 64 MB limit"
        }

        val entries = LinkedHashMap<String, ByteArray>()
        var totalUnpacked = 0L
        var entryCount = 0
        runCatching {
            ZipInputStream(FileInputStream(zipFile)).use { zis ->
                while (true) {
                    val e = zis.nextEntry ?: break
                    if (e.isDirectory) continue
                    entryCount += 1
                    if (entryCount > 4096) {
                        errors += "Archive exceeds 4096-entry limit"
                        break
                    }
                    val n = e.name
                    if (n.endsWith(".py") || n.endsWith(".pyc")) {
                        errors += "Contains code ($n): unsigned build kits are data-only"
                    }
                    if (entries.containsKey(n)) {
                        errors += "Duplicate entry: $n"
                    }
                    val remaining = (MAX_UNPACKED_BYTES - totalUnpacked).coerceAtMost(MAX_HELD_BYTES)
                    val data = readBoundedBytes(zis, remaining)
                    if (data == null) {
                        errors += "$n exceeds per-file (16 MB) or total unpacked (256 MB) limit"
                        break
                    }
                    totalUnpacked += data.size.toLong()
                    entries[n] = data
                }
            }
        }.onFailure {
            errors += "Invalid zip archive: ${it.message}"
        }

        val kitTsvBytes = entries["kit.tsv"]
        if (kitTsvBytes == null) {
            errors += "Missing kit.tsv"
            return KitVerifyReport(false, KitFormat.BUILD_KIT, "UNKNOWN", "Not a build kit", errors, warnings)
        }

        val head = LinkedHashMap<String, String>()
        val fileHashes = LinkedHashMap<String, String>()
        val kitTsvText = decodeStrictUtf8(kitTsvBytes, "kit.tsv", errors)
        for (line in kitTsvText.split('\n')) {
            if (line.isEmpty()) continue
            val tab = line.indexOf('\t')
            if (tab <= 0) continue
            val key = line.substring(0, tab)
            val rest = line.substring(tab + 1)
            if (key == "file") {
                val tab2 = rest.indexOf('\t')
                if (tab2 > 0) fileHashes[rest.substring(0, tab2)] = rest.substring(tab2 + 1)
            } else if (!head.containsKey(key)) {
                head[key] = rest
            }
        }

        val format = head["format"] ?: ""
        val tid = head["title_id"] ?: ""
        if (format != "1") errors += "kit.tsv format must be 1 (found '$format')"
        if (!TID_REGEX.matches(tid)) errors += "kit.tsv title_id is invalid ('$tid')"

        val dirPrefix = "$KIT_GAMES_PREFIX$tid/"
        val allowedPlay = setOf("profiles/$tid.profile.bin", "profiles/$tid.seed", "profiles/$tid.programs")
        for (n in entries.keys) {
            if (n.contains("..") || n.startsWith("/") || n.contains("\\")) {
                errors += "Entry outside folder: $n"
            } else if (n != "kit.tsv" && !n.startsWith(dirPrefix) && n !in allowedPlay) {
                errors += "Entry belongs to another game or invalid path: $n"
            }
        }

        val gameBytes = entries["${dirPrefix}game.tsv"]
        if (gameBytes == null) {
            errors += "Missing ${dirPrefix}game.tsv"
        } else {
            val gameText = decodeStrictUtf8(gameBytes, "game.tsv", errors)
            gameText.split('\n').forEachIndexed { idx, raw ->
                val line = raw.trimEnd('\r')
                if (line.isBlank() || line.trimStart().startsWith("#")) return@forEachIndexed
                val cols = line.split('\t')
                val k = cols[0].trim()
                if (!KEY_REGEX.matches(k)) {
                    errors += "game.tsv line ${idx + 1}: invalid key '$k'"
                }
                val v = if (cols.size > 1) line.substringAfter('\t').trim() else ""
                if ((k == "title_id" || k == "program_id") && v != tid) {
                    errors += "game.tsv $k ($v) does not match kit title_id ($tid)"
                }
            }
        }

        if (entries.containsKey("${dirPrefix}patches.tsv")) {
            warnings += "Contains patches.tsv — Peanuts Native requires patches.tsv to match the APK byte-for-byte."
        }

        val indexRow = head["index"]
        if (indexRow != null) {
            val cols = indexRow.split('\t')
            if (cols.firstOrNull() != tid) {
                errors += "index row title_id (${cols.firstOrNull()}) != $tid"
            }
            if (expectedIndexColumns != null && cols.size != expectedIndexColumns) {
                errors += "index row has ${cols.size} columns, expected $expectedIndexColumns"
            }
            if (cols.size > INDEX_CODE_COL && cols[INDEX_CODE_COL].isNotEmpty()) {
                errors += "index row code column ($INDEX_CODE_COL) must be empty for unsigned kits"
            }
            for (wc in INDEX_WRITES_COLS) {
                if (cols.size > wc && cols[wc].isNotEmpty()) {
                    errors += "index row write column ($wc) must be empty for unsigned kits"
                }
            }
            if (cols.size > INDEX_OPTIONS_COL && cols[INDEX_OPTIONS_COL].isNotEmpty()) {
                for (opt in cols[INDEX_OPTIONS_COL].split(';')) {
                    val f = opt.split('|')
                    if (f.size > 6 && f[6].trim().isNotEmpty()) {
                        errors += "index row option contains code words (option_patch)"
                    }
                }
            }
        } else {
            warnings += "No index row in kit.tsv (can update existing games, cannot add new games)."
        }

        for ((path, wantHash) in fileHashes) {
            val actual = entries[path]
            if (actual == null) {
                errors += "kit.tsv lists missing file: $path"
            } else if (sha256Hex(actual) != wantHash) {
                errors += "SHA-256 mismatch for $path"
            }
        }

        val ok = errors.isEmpty()
        val summary = if (ok) {
            "PASS — Valid Peanuts Native Unsigned Build Kit ($tid, ${entries.size} files)"
        } else {
            "FAIL — ${errors.size} issue(s) found"
        }
        return KitVerifyReport(ok, KitFormat.BUILD_KIT, tid.ifEmpty { "UNKNOWN" }, summary, errors, warnings)
    }

    /**
     * Exports a `.pnk` v1 Kit archive (`<TID>-<version>.pnk`) compatible with
     * `davdxpx/pnk-crates`, `Mistel`, and `core-v2`:
     * - `kit.toml` MUST be the very first ZIP entry at byte offset 0, stored UNCOMPRESSED (method 0).
     * - `format = "pnk/1"` MUST be the first key in LF-only UTF-8 TOML 1.0.
     * - `[modules.profile]` and `[modules.shaders]` carry canonical SHA-256 module digests.
     */
    fun exportPnkV1Kit(
        profileDir: File,
        outputDir: File,
        publicCopyDir: File? = null,
        options: KitExportOptions = KitExportOptions(),
    ): KitExportResult {
        val gameTsvFile = File(profileDir, "game.tsv")
        require(gameTsvFile.isFile) { "Missing game.tsv in ${profileDir.absolutePath}" }

        val parsed = applyFpsCapMode(parseGameTsv(gameTsvFile.readBytes()), options.fpsCapMode)
        val tid = parsed.titleId
        val warnings = mutableListOf<String>()

        val engine = resolvePnkEngine(options.engineOverride, detectEngine(parsed, profileDir))
        val payloadEntries = TreeMap<String, ByteArray>()
        val cleanGameTsv = parsed.cleanText
            .lineSequence()
            .filterNot { it.trimStart().startsWith("# Generated by ShellKit", ignoreCase = true) }
            .joinToString("\n")
            .let { if (it.endsWith("\n")) it else "$it\n" }
        payloadEntries["profile/game.tsv"] = cleanGameTsv.toByteArray(Charsets.UTF_8)
        payloadEntries["profile/runtime.toml"] = buildPnkRuntimeToml(parsed, engine).toByteArray(Charsets.UTF_8)

        val smokeFile = File(profileDir, "smoke.tsv")
        if (smokeFile.isFile) {
            payloadEntries["profile/smoke.tsv"] = normalizeLf(smokeFile.readBytes())
        }
        val tuneFile = File(profileDir, "tune.tsv").takeIf { it.isFile }
            ?: File(profileDir, "pnk_tune.tsv").takeIf { it.isFile }
        if (tuneFile != null && tuneFile.length() > 0L) {
            payloadEntries["profile/tune.tsv"] = normalizeLf(tuneFile.readBytes())
        }

        var shaderCount = 0
        profileDir.listFiles()?.sortedBy { it.name }?.forEach { f ->
            if (!f.isFile) return@forEach
            if (f.name in PNK_SHADER_FILES) {
                val bytes = normalizeLf(f.readBytes())
                payloadEntries["shaders/base/${f.name}"] = bytes
                if (f.name == "shader_map.tsv") {
                    shaderCount = countShaderRowsBytes(bytes)
                }
            }
        }

        if (payloadEntries.keys.none { it.startsWith("shaders/") }) {
            warnings += "No shader TSV tables found in profile directory; exported profile module only."
        }

        val moduleDigests = computePnkModuleDigests(payloadEntries)
        val kitVersion = sanitizeTomlString(options.kitVersion.ifBlank { "1.0.0" })
        val defaultPnkSource = "https://github.com/davdxpx/peanuts-kits/tree/main/kits/$tid"
        val rawSource = options.sourceLabel.trim()
        val sourceLabel = sanitizeTomlString(
            if (rawSource.isEmpty() || rawSource.equals("ShellKit local unsigned kit", ignoreCase = true)) {
                defaultPnkSource
            } else {
                rawSource
            }
        )
        val cleanAuthors = options.authorName
            .split(',')
            .map { sanitizeTomlString(it.trim()) }
            .filter { it.isNotEmpty() }
        val releasedDate = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date())

        val kitToml = buildString {
            append("format = \"pnk/1\"\n")
            append("id = \"peanuts/${tid.lowercase(Locale.US)}\"\n")
            append("title_id = \"$tid\"\n")
            append("name = \"${sanitizeTomlString(parsed.name.ifBlank { tid })}\"\n")
            append("version = \"$kitVersion\"\n")
            append("released = \"$releasedDate\"\n")
            if (cleanAuthors.isNotEmpty()) {
                append("authors = [${cleanAuthors.joinToString(", ") { "\"$it\"" }}]\n")
            }
            append("license = \"GPL-3.0-only\"\n")
            append("source = \"$sourceLabel\"\n")
            append("\n[abi]\n")
            append("core_api = 2\n")
            append("min_app = \"0.2.3\"\n")
            append("profile_schema = 8\n")
            append("shader_chain = 2\n")
            append("\n[game]\n")
            append("program_id = \"$tid\"\n")
            append("engine = \"$engine\"\n")
            if (parsed.romfsMarker.isNotBlank()) {
                append("romfs_marker = \"${sanitizeTomlString(parsed.romfsMarker)}\"\n")
            }
            val usedBuildKeys = HashSet<String>()
            for (b in parsed.builds) {
                val baseKey = sanitizeTomlString(b.displayVersion.ifBlank { b.versionTag })
                val verKey = if (usedBuildKeys.add(baseKey)) {
                    baseKey
                } else {
                    val alt = sanitizeTomlString("${baseKey}-${b.versionTag}")
                    usedBuildKeys.add(alt)
                    alt
                }
                if (HEX_BUILD_REGEX.matches(b.mainId)) {
                    append("\n[builds.\"$verKey\"]\n")
                    append("main = \"${b.mainId.lowercase(Locale.US)}\"\n")
                    if (!b.sdkId.isNullOrBlank() && HEX_BUILD_REGEX.matches(b.sdkId)) {
                        append("sdk = \"${b.sdkId.lowercase(Locale.US)}\"\n")
                    }
                    append("status = \"experimental\"\n")
                    if (moduleDigests.containsKey("shaders")) {
                        append("shaders = \"base\"\n")
                    }
                }
            }
            append("\n[capabilities]\n")
            append("runtime_tuning = true\n")
            append("typed_patches = false\n")
            append("raw_code_cuts = false\n")
            append("content_recipes = false\n")
            append("native_screen_fill = false\n")
            append("custom_readers = false\n")
            append("anchors = false\n")
            append("\n[modules]\n")
            for ((modName, digest) in moduleDigests) {
                val impact = pnkModuleImpact(modName)
                append("$modName = { sha256 = \"$digest\", impact = \"$impact\" }\n")
            }
        }

        val kitTomlBytes = kitToml.toByteArray(Charsets.UTF_8)

        val pnkBytes = writeCanonicalPnkZip(kitTomlBytes, payloadEntries)

        val safeVer = kitVersion.replace(Regex("[^A-Za-z0-9._-]"), "_")
        outputDir.mkdirs()
        val outFile = File(outputDir, "$tid-$safeVer.pnk")
        outFile.writeBytes(pnkBytes)

        val publicPath = copyToPublicDir(outFile, publicCopyDir)
        val verify = verifyPnkV1Kit(outFile)
        if (!verify.ok) {
            throw IllegalStateException("Self-verification failed: ${verify.errors.joinToString("; ")}")
        }

        return KitExportResult(
            format = KitFormat.PNK_V1,
            outputFile = outFile,
            publicCopyPath = publicPath,
            sha256 = sha256Hex(pnkBytes),
            sizeBytes = pnkBytes.size.toLong(),
            fileCount = payloadEntries.size + 1,
            verified = true,
            warnings = warnings + verify.warnings,
            summary = ".pnk v1 Kit ready for ${parsed.name} ($tid) — $shaderCount shaders, ${moduleDigests.size} module(s) verified (offset-0 kit.toml + SHA-256 digests).",
        )
    }

    /**
     * Verifies a `.pnk` v1 archive against `davdxpx/pnk-crates` container and manifest rules.
     */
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

    fun verifyPnkV1Kit(pnkFile: File): KitVerifyReport {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        if (!pnkFile.isFile) {
            return KitVerifyReport(false, KitFormat.PNK_V1, "UNKNOWN", "File not found", listOf("File does not exist"), emptyList())
        }

        val maxPnkBytes = 64L * 1024L * 1024L
        if (pnkFile.length() > maxPnkBytes) {
            return KitVerifyReport(false, KitFormat.PNK_V1, "UNKNOWN", "Archive exceeds 64 MiB limit", listOf("Archive exceeds 64 MiB safety limit"), emptyList())
        }
        val headerBuf = ByteArray(64)
        val headerRead = runCatching {
            FileInputStream(pnkFile).use { it.read(headerBuf) }
        }.getOrDefault(-1)
        if (headerRead < 38) {
            return KitVerifyReport(false, KitFormat.PNK_V1, "UNKNOWN", "Archive too small", listOf("Not a valid ZIP archive"), emptyList())
        }

        // Check ZIP Local File Header at offset 0: PK\x03\x04, method == 0 (STORED), filename == "kit.toml"
        val sig = ByteBuffer.wrap(headerBuf, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
        if (sig != 0x04034B50) {
            errors += "Archive does not start with ZIP local file header at offset 0"
        } else {
            val method = ByteBuffer.wrap(headerBuf, 8, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
            val nameLen = ByteBuffer.wrap(headerBuf, 26, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
            val firstName = if (30 + nameLen <= headerRead) String(headerBuf, 30, nameLen, Charsets.UTF_8) else ""
            if (firstName != "kit.toml") {
                errors += "First ZIP entry at offset 0 must be kit.toml (found '$firstName')"
            }
            if (method != 0) {
                errors += "kit.toml must be stored uncompressed (method 0, found $method)"
            }
        }

        val entries = TreeMap<String, ByteArray>()
        val seenNames = hashSetOf<String>()
        var kitTomlBytes: ByteArray? = null
        var totalUncompressed = 0L
        var entryCount = 0
        runCatching {
            ZipFile(pnkFile).use { zf ->
                val en = zf.entries()
                while (en.hasMoreElements()) {
                    val e = en.nextElement()
                    if (e.isDirectory) continue
                    entryCount += 1
                    if (entryCount > 4096) {
                        errors += "Archive exceeds 4096-entry safety limit"
                        break
                    }
                    val name = e.name
                    if (!seenNames.add(name)) {
                        errors += "Duplicate entry: $name"
                        continue
                    }
                    if (name.contains("..") || name.startsWith("/") || name.contains("\\")) {
                        errors += "Invalid entry path: $name"
                        continue
                    }
                    val remaining = maxPnkBytes - totalUncompressed
                    val data = zf.getInputStream(e).use { readBoundedBytes(it, remaining) }
                    if (data == null) {
                        errors += "Uncompressed payload exceeds 64 MiB safety limit"
                        break
                    }
                    totalUncompressed += data.size.toLong()
                    if (name == "kit.toml") {
                        kitTomlBytes = data
                    } else if (name != "kit.sig" && name != "kit.cert") {
                        val mod = moduleForPnkPath(name)
                        if (mod == null) {
                            errors += "Entry '$name' does not belong to a recognized .pnk module"
                        }
                        entries[name] = data
                    }
                }
            }
        }.onFailure {
            errors += "Could not read .pnk zip: ${it.message}"
        }

        val tomlBytes = kitTomlBytes
        if (tomlBytes == null) {
            errors += "Missing kit.toml"
            return KitVerifyReport(false, KitFormat.PNK_V1, "UNKNOWN", "Not a .pnk archive", errors, warnings)
        }

        val tomlText = decodeStrictUtf8(tomlBytes, "kit.toml", errors)
        if (tomlText.contains('\r')) {
            errors += "kit.toml must use LF-only line endings"
        }
        val firstNonBlank = tomlText.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: ""
        if (firstNonBlank != "format = \"pnk/1\"") {
            errors += "First key in kit.toml must be format = \"pnk/1\" (found '$firstNonBlank')"
        }

        val tid = Regex("(?m)^title_id\\s*=\\s*\"([0-9A-Fa-f]{16})\"").find(tomlText)?.groupValues?.get(1)?.uppercase(Locale.US) ?: ""
        if (!TID_REGEX.matches(tid)) {
            errors += "Missing or invalid title_id in kit.toml"
        }
        for (reqSection in listOf("[abi]", "[game]", "[capabilities]", "[modules]")) {
            if (!tomlText.contains(reqSection)) {
                errors += "Missing required section $reqSection in kit.toml"
            }
        }

        // Verify canonical module SHA-256 digests and required impact fields
        val actualDigests = computePnkModuleDigests(entries)
        val declaredModules = parseDeclaredModuleDigests(tomlText)
        for ((mod, actualSha) in actualDigests) {
            val declared = declaredModules[mod]
            if (declared == null) {
                errors += "Missing [modules] entry for '$mod' in kit.toml"
            } else {
                val (declaredSha, declaredImpact) = declared
                if (declaredSha != actualSha) {
                    errors += "Module '$mod' SHA-256 mismatch (declared ${declaredSha.take(12)} vs actual ${actualSha.take(12)})"
                }
                if (declaredImpact !in setOf("meta", "play", "content", "shaders", "code")) {
                    errors += "Module '$mod' missing or invalid impact ('$declaredImpact') in kit.toml"
                }
            }
        }
        for (mod in declaredModules.keys) {
            if (!actualDigests.containsKey(mod)) {
                errors += "kit.toml declares [modules.$mod] but archive has no files in that module"
            }
        }
        val runtimeBytes = entries["profile/runtime.toml"]
        if (runtimeBytes != null) {
            val runtimeText = decodeStrictUtf8(runtimeBytes, "profile/runtime.toml", errors)
            val rtFirst = runtimeText.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") } ?: ""
            if (rtFirst != "format = \"pnk-runtime/1\"") {
                errors += "profile/runtime.toml must start with format = \"pnk-runtime/1\""
            }
            if (!runtimeText.contains("[engine]") || !Regex("(?m)^family\\s*=\\s*\"[a-z0-9_]+\"").containsMatchIn(runtimeText)) {
                errors += "profile/runtime.toml missing required [engine] family"
            }
        }

        val ok = errors.isEmpty()
        val summary = if (ok) {
            "PASS — Valid .pnk/1 Kit ($tid, ${actualDigests.size} module(s), offset-0 kit.toml)"
        } else {
            "FAIL — ${errors.size} issue(s) found"
        }
        return KitVerifyReport(ok, KitFormat.PNK_V1, tid.ifEmpty { "UNKNOWN" }, summary, errors, warnings)
    }

    // ---- Internal helpers ----


    /**
     * Converts a `.pnk` v1 kit into an official Peanuts Native Unsigned Build Kit (`kit-<TID>-unsigned.zip`)
     * without modifying the original `.pnk` file. Useful for Peanuts Native 0.2.2 builds that only accept
     * unsigned Build Kits.
     */
    fun convertPnkToUnsignedBuildKit(
        pnkFile: File,
        outputDir: File,
        publicCopyDir: File? = null,
        options: KitExportOptions = KitExportOptions(),
    ): KitExportResult {
        require(pnkFile.isFile) { "Missing .pnk file: ${pnkFile.absolutePath}" }
        require(pnkFile.length() in 1L..MAX_KIT_BYTES) {
            "Invalid .pnk file size (${pnkFile.length()} bytes)."
        }

        val stageDir = File(outputDir, ".pnk_convert_${System.currentTimeMillis()}_${pnkFile.name.hashCode().and(0xFFFF)}")
        stageDir.mkdirs()
        val extraWarnings = mutableListOf<String>()
        var hasGameTsv = false
        var totalUnpacked = 0L
        val skippedV2Modules = linkedSetOf<String>()
        var kitTomlText: String? = null
        var runtimeTomlText: String? = null

        try {
            ZipFile(pnkFile).use { zf ->
                val entries = zf.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory) continue
                    val name = entry.name.replace('\\', '/').trimStart('/')
                    if (name.contains("..")) continue
                    val lower = name.lowercase(Locale.US)
                    if (name == "kit.toml") {
                        val tb = zf.getInputStream(entry).use { it.readBytes() }
                        if (tb.size <= 1024 * 1024) {
                            kitTomlText = tb.toString(Charsets.UTF_8)
                        }
                        continue
                    }
                    if (name == "profile/runtime.toml" || name == "runtime.toml") {
                        val rb = zf.getInputStream(entry).use { it.readBytes() }
                        if (rb.size <= 1024 * 1024) {
                            runtimeTomlText = rb.toString(Charsets.UTF_8)
                        }
                        continue
                    }
                    val topMod = name.substringBefore('/', "")
                    if (topMod in setOf("patches", "readers", "content", "mods", "anchors", "display", "presets")) {
                        skippedV2Modules += topMod
                        continue
                    }

                    val targetName: String? = when {
                        name == "profile/game.tsv" || name == "ondevice/profile/game.tsv" || name == "game.tsv" -> "game.tsv"
                        name == "profile/smoke.tsv" || name == "smoke.tsv" -> "smoke.tsv"
                        name == "seeds/vk_pipelines.keys" || name == "vk_pipelines.keys" -> "vk_pipelines.keys"
                        name.startsWith("shaders/") && lower.endsWith(".tsv") -> {
                            val base = name.substringAfterLast('/')
                            if (base.isNotEmpty() && !base.contains("..")) base else null
                        }
                        else -> null
                    }
                    if (targetName == null) continue

                    val bytes = zf.getInputStream(entry).use { it.readBytes() }
                    totalUnpacked += bytes.size.toLong()
                    require(totalUnpacked <= MAX_UNPACKED_BYTES) {
                        ".pnk archive exceeds safe unpack limit."
                    }
                    val dest = File(stageDir, targetName)
                    val preferNew = !dest.exists() ||
                        name == "profile/game.tsv" ||
                        (name.startsWith("shaders/") && bytes.size > dest.length())
                    if (preferNew) {
                        dest.writeBytes(bytes)
                    }
                    if (targetName == "game.tsv") hasGameTsv = true
                }
            }

            if (!hasGameTsv && (kitTomlText != null || runtimeTomlText != null)) {
                val synthesized = synthesizeGameTsvFromToml(kitTomlText, runtimeTomlText)
                if (synthesized != null) {
                    File(stageDir, "game.tsv").writeText(synthesized, Charsets.UTF_8)
                    hasGameTsv = true
                    extraWarnings += "Synthesized game.tsv from kit.toml / runtime.toml (no profile/game.tsv was bundled in ${pnkFile.name})."
                }
            }

            require(hasGameTsv) {
                "No profile/game.tsv (or kit.toml + runtime.toml) found inside ${pnkFile.name}."
            }

            if (kitTomlText != null) {
                val fmt = Regex("""(?m)^\s*format\s*=\s*"([^"]+)"""").find(kitTomlText!!)?.groupValues?.get(1)?.trim()
                if (!fmt.isNullOrEmpty() && !fmt.equals("pnk/1", ignoreCase = true)) {
                    extraWarnings += "Heads-up: .pnk uses format \"$fmt\" (newer than pnk/1); newer features may not transfer to a 0.2.2 Build Kit."
                }
                val minApp = Regex("""(?m)^\s*min_app\s*=\s*"([^"]+)"""").find(kitTomlText!!)?.groupValues?.get(1)?.trim()
                if (!minApp.isNullOrEmpty() && isSemverGreater(minApp, "0.2.3")) {
                    extraWarnings += "Heads-up: .pnk targets Peanuts Native $minApp (higher than 0.2.3); newer runtime/schema features won't carry into a 0.2.2 Build Kit."
                }
                val coreApi = Regex("""(?m)^\s*core_api\s*=\s*(\d+)""").find(kitTomlText!!)?.groupValues?.get(1)?.toIntOrNull()
                if (coreApi != null && coreApi > 2) {
                    extraWarnings += "Heads-up: .pnk declares core_api = $coreApi (higher than v2); verify in-game on 0.2.2."
                }
                val source = Regex("""(?m)^\s*source\s*=\s*"([^"]+)"""").find(kitTomlText!!)?.groupValues?.get(1)?.trim()
                val authors = Regex("""(?m)^\s*authors\s*=\s*\[(.*)\]""").find(kitTomlText!!)?.groupValues?.get(1)?.trim()
                val isKnownOrigin = (source?.contains("ShellKit", ignoreCase = true) == true) ||
                    (source?.contains("PNK Maker", ignoreCase = true) == true) ||
                    (source?.contains("Peanuts", ignoreCase = true) == true) ||
                    (authors?.contains("ShellKit", ignoreCase = true) == true)
                if (!isKnownOrigin) {
                    extraWarnings += "Heads-up: third-party .pnk kit detected — game.tsv, shader TSVs, pipeline keys, and synthesized profile.bin carry over (runtime.toml-only extras are skipped)."
                }
            }

            if (skippedV2Modules.isNotEmpty()) {
                extraWarnings += "Skipped 0.2.3-only .pnk module(s) not supported by 0.2.2 Build Kits: ${skippedV2Modules.joinToString(", ")}."
            }

            val res = exportUnsignedBuildKit(
                profileDir = stageDir,
                outputDir = outputDir,
                publicCopyDir = publicCopyDir,
                options = options,
            )
            return if (extraWarnings.isEmpty()) {
                res
            } else {
                res.copy(warnings = res.warnings + extraWarnings)
            }
        } finally {
            stageDir.deleteRecursively()
        }
    }

    private fun synthesizeGameTsvFromToml(kitToml: String?, runtimeToml: String?): String? {
        val combined = listOfNotNull(kitToml, runtimeToml).joinToString("\n")
        val titleId = Regex("""(?m)^\s*title_id\s*=\s*"([0-9a-fA-F]{16})"""")
            .find(combined)?.groupValues?.get(1)?.uppercase(Locale.US)
            ?: return null
        val programId = Regex("""(?m)^\s*program_id\s*=\s*"([0-9a-fA-F]{16})"""")
            .find(combined)?.groupValues?.get(1)?.uppercase(Locale.US)
            ?: titleId
        val name = Regex("""(?m)^\s*name\s*=\s*"([^"]+)"""")
            .find(combined)?.groupValues?.get(1)?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "Game $titleId"
        val modulesRaw = Regex("""(?m)^\s*modules\s*=\s*\[([^\]]*)\]""")
            .find(combined)?.groupValues?.get(1)
        val modules = if (modulesRaw != null) {
            Regex(""""([^"]+)"""").findAll(modulesRaw).map { it.groupValues[1].trim() }
                .filter { it.isNotEmpty() }.toList()
        } else {
            emptyList()
        }
        val romfsMarker = Regex("""(?m)^\s*romfs_marker\s*=\s*"([^"]+)"""")
            .find(combined)?.groupValues?.get(1)?.trim().orEmpty()
        val opMode = Regex("""(?m)^\s*op_mode\s*=\s*"?([01])"?""")
            .find(combined)?.groupValues?.get(1)?.trim() ?: "0"

        val sb = StringBuilder()
        sb.append("title_id\t").append(titleId).append('\n')
        if (programId != titleId) sb.append("program_id\t").append(programId).append('\n')
        sb.append("name\t").append(name).append('\n')
        sb.append("modules\t").append(if (modules.isNotEmpty()) modules.joinToString(" ") else "main sdk").append('\n')
        if (romfsMarker.isNotEmpty()) sb.append("romfs_marker\t").append(romfsMarker).append('\n')
        sb.append("op_mode\t").append(opMode).append('\n')
        return sb.toString()
    }

    private fun parseGameTsv(bytes: ByteArray): ParsedGameTsv {
        val text = String(bytes, Charsets.UTF_8).replace("\r\n", "\n").replace("\r", "\n")
        val rawMap = LinkedHashMap<String, MutableList<List<String>>>()
        val builds = mutableListOf<BuildRow>()
        var titleId = ""
        var programId = ""
        var name = ""
        var romfsMarker = ""
        var opMode = ""

        for (rawLine in text.split('\n')) {
            val line = rawLine.trimEnd()
            if (line.isBlank() || line.trimStart().startsWith("#")) continue
            val cols = line.split('\t')
            val key = cols[0].trim()
            if (!KEY_REGEX.matches(key)) continue
            val values = if (cols.size > 1) cols.drop(1).map { it.trim() } else emptyList()
            rawMap.getOrPut(key) { mutableListOf() }.add(values)

            when (key) {
                "title_id" -> if (titleId.isEmpty() && values.isNotEmpty()) titleId = values[0].uppercase(Locale.US)
                "program_id" -> if (programId.isEmpty() && values.isNotEmpty()) programId = values[0].uppercase(Locale.US)
                "name" -> if (name.isEmpty() && values.isNotEmpty()) name = values.joinToString(" ")
                "romfs_marker" -> if (romfsMarker.isEmpty() && values.isNotEmpty()) romfsMarker = values[0]
                "op_mode" -> if (opMode.isEmpty() && values.isNotEmpty()) opMode = values[0].lowercase(Locale.US)
                "build" -> {
                    if (values.size >= 2) {
                        val vTag = values[0]
                        val hasDisp = values.size >= 3 && !values[1].contains('=')
                        val disp = if (hasDisp) values[1] else ""
                        val modSlice = if (hasDisp) values.drop(2) else values.drop(1)
                        var mainId = ""
                        var sdkId: String? = null
                        val modTokens = mutableListOf<String>()
                        for (rawTok in modSlice) {
                            val tok = rawTok.trim()
                            if (tok.isEmpty() || !tok.contains('=')) continue
                            val eq = tok.indexOf('=')
                            val modName = tok.substring(0, eq).trim()
                            val modHex = tok.substring(eq + 1).trim().lowercase(Locale.US)
                            if (modName.isEmpty() || modHex.isEmpty()) continue
                            modTokens += "$modName=$modHex"
                            if (modName == "main") mainId = modHex
                            else if (modName == "sdk") sdkId = modHex
                        }
                        if (mainId.isNotEmpty()) {
                            builds += BuildRow(vTag, disp, mainId, sdkId, modTokens)
                        }
                    }
                }
            }
        }

        val resolvedTid = titleId.ifEmpty { programId }
        require(TID_REGEX.matches(resolvedTid)) { "game.tsv has missing or invalid title_id ('$resolvedTid')" }
        val cleanText = if (text.endsWith("\n")) text else "$text\n"
        return ParsedGameTsv(
            titleId = resolvedTid,
            programId = programId.ifEmpty { resolvedTid },
            name = name.ifBlank { resolvedTid },
            romfsMarker = romfsMarker,
            opMode = opMode,
            builds = builds,
            rawMap = rawMap,
            cleanText = cleanText,
        )
    }

    private fun applyFpsCapMode(parsed: ParsedGameTsv, mode: KitFpsCapMode): ParsedGameTsv {
        if (mode == KitFpsCapMode.GAME_OWNED) return parsed
        val stripKeys = setOf("fps_limit", "fps_limit_present", "fps_limit_max", "fps_owned_default", "fps_target")
        val keptLines = parsed.cleanText
            .split('\n')
            .filter { raw ->
                val trimmed = raw.trim()
                if (trimmed.isEmpty() || trimmed.startsWith("#")) return@filter true
                val key = raw.substringBefore('\t').trim()
                key !in stripKeys
            }
            .dropLastWhile { it.isEmpty() }
            .toMutableList()
        // Opt-in present-paced caps: works on both Main Peanuts Native and Peanuts Native Stray.
        // Intentionally omits present_interval=display so "Game owned" keeps native console pacing.
        keptLines += "fps_limit_present\t1"
        keptLines += "fps_limit_max\t${mode.maxFps}"
        keptLines += "fps_owned_default\t1"
        val updatedText = keptLines.joinToString("\n") + "\n"
        return parseGameTsv(updatedText.toByteArray(Charsets.UTF_8))
    }

    private fun buildUnsignedIndexRow(
        parsed: ParsedGameTsv,
        shaderTotal: Int,
        shaderInputsDigest: String,
        columnCount: Int,
    ): String {
        val cols = Array(columnCount) { "" }
        cols[0] = parsed.titleId
        cols[1] = sanitizeTabFree(parsed.name)
        cols[2] = shaderTotal.toString()
        cols[3] = shaderInputsDigest
        val digitsRe = Regex("\\d+")
        cols[4] = parsed.builds.mapNotNull { b ->
            val verDigits = digitsRe.find(b.versionTag)?.value ?: sanitizeTabFree(b.versionTag)
            if (verDigits.isEmpty() || b.moduleTokens.isEmpty()) return@mapNotNull null
            val sb = StringBuilder(verDigits)
            val disp = sanitizeTabFree(b.displayVersion).replace(";", "").replace(" ", "")
            if (disp.matches(Regex("\\d+(\\.\\d+)+"))) {
                sb.append(" @").append(disp)
            }
            for (tok in b.moduleTokens) {
                sb.append(' ').append(sanitizeTabFree(tok).replace(";", ""))
            }
            sb.toString()
        }.joinToString(";")

        fun rawVal(key: String): String =
            parsed.rawMap[key]?.firstOrNull()?.firstOrNull()?.trim().orEmpty()
        fun rawBool(key: String): Boolean {
            val v = rawVal(key).lowercase(Locale.US)
            return v == "1" || v == "true" || v == "yes" || v == "on"
        }

        val fpsLimit = rawVal("fps_limit")
        if (fpsLimit.isNotEmpty() && fpsLimit != "0" && columnCount > 15) {
            cols[15] = sanitizeTabFree(fpsLimit)
        }
        if (rawBool("fps_limit_present") && columnCount > 17) {
            cols[17] = "1"
        }
        val fpsLimitMax = rawVal("fps_limit_max")
        if (fpsLimitMax in setOf("60", "90", "120") && columnCount > 31) {
            cols[31] = fpsLimitMax
        }
        val fpsLimitMin = rawVal("fps_limit_min")
        if (fpsLimitMin in setOf("20", "30") && columnCount > 34) {
            cols[34] = fpsLimitMin
        }
        val fpsModes = parsed.rawMap["fps_modes"]?.firstOrNull()?.joinToString(" ")?.trim().orEmpty()
        if (fpsModes.isNotEmpty() && columnCount > 35) {
            cols[35] = sanitizeTabFree(fpsModes)
        }
        if (rawBool("fps_owned_default") && columnCount > 38) {
            cols[38] = "1"
        }
        val fpsTarget = rawVal("fps_target")
        if (fpsTarget.isNotEmpty() && fpsTarget != "0" && columnCount > 41) {
            cols[41] = sanitizeTabFree(fpsTarget)
        }

        if (parsed.opMode == "handheld" && columnCount > 47) {
            cols[47] = "handheld"
        }
        // cols[48] (code / patches.py) and all write columns stay strictly empty for unsigned kits
        return cols.joinToString("\t")
    }

    private fun pnkModuleImpact(module: String): String = when (module) {
        "profile", "readers" -> "code"
        "shaders" -> "shaders"
        "display", "content", "mods" -> "content"
        "compat" -> "meta"
        else -> "play"
    }

    private fun buildPnkRuntimeToml(parsed: ParsedGameTsv, kitEngine: String): String {
        fun firstLong(key: String, default: Long): Long {
            val raw = parsed.rawMap[key]?.firstOrNull()?.firstOrNull() ?: return default
            return parseHexOrDec(raw) ?: default
        }
        fun firstBool(key: String, default: Boolean): Boolean {
            val raw = parsed.rawMap[key]?.firstOrNull()?.firstOrNull()?.lowercase(Locale.US) ?: return default
            return raw == "1" || raw == "true" || raw == "yes" || raw == "on"
        }

        val engineFamily = when (kitEngine) {
            "ue3" -> "ue3"
            "ue4" -> "ue4"
            "ue5" -> "ue5"
            "unity" -> "unity_modern"
            "nintendo" -> "nintendo_sead"
            else -> "custom"
        }
        val enginePreset = when (kitEngine) {
            "ue3" -> "ue3_v1"
            "ue4" -> "ue4_v1"
            "ue5" -> "ue5_v1"
            "unity" -> "unity_modern_v1"
            "nintendo" -> "nintendo_sead_v1"
            else -> "custom_v1"
        }

        val isUe = engineFamily == "ue4" || engineFamily == "ue5"
        val isUnity = engineFamily.startsWith("unity")
        var memReserve = firstLong("mem_reserve", if (isUe) 0x1028000000L else if (isUnity) 0x140000000L else 0x100000000L)
        var memAlias = firstLong("mem_alias", if (isUe) 0x1000000000L else if (isUnity) 0x118000000L else 0x10000000L)
        var sysResource = firstLong("sys_resource", if (isUe) 0x5000000L else if (isUnity) 0x1000000L else 0x2000000L)
        var addressSpaceBits = firstLong("address_space", if (isUe) 39L else 36L)
        // Auto-upgrade legacy tiny 256 MB alias profiles for Unreal/Unity so existing extracted profiles boot cleanly
        if (isUe && memAlias <= 0x10000000L) {
            memReserve = 0x1028000000L
            memAlias = 0x1000000000L
            if (sysResource == 0L || sysResource == 0x10000000L) sysResource = 0x5000000L
            addressSpaceBits = 39L
        } else if (isUnity && memAlias <= 0x10000000L) {
            memReserve = 0x140000000L
            memAlias = 0x118000000L
            if (sysResource == 0x10000000L) sysResource = 0x1000000L
        }
        val appPool = firstLong("app_pool", 3444572160L)
        val memStack = firstLong("mem_stack", 268435456L)
        val memUsed = firstLong("mem_used", 67108864L)
        val stdallocCap = firstLong("stdalloc_cap", 0L)
        val memMapLimit = firstBool("mem_map_limit", true)
        val fpsLimit = firstLong("fps_limit", 0L)
        val fpsLimitMax = firstLong("fps_limit_max", 0L)
        val fpsLimitMin = firstLong("fps_limit_min", 0L)
        val fpsTarget = firstLong("fps_target", 0L)
        val fpsModes = parsed.rawMap["fps_modes"]?.firstOrNull()
            ?.flatMap { it.split(',', ' ') }
            ?.mapNotNull { it.trim().toLongOrNull() }
            ?: emptyList()
        val presentInterval = when (parsed.rawMap["present_interval"]?.firstOrNull()?.firstOrNull()?.lowercase(Locale.US)) {
            "display" -> "display"
            else -> "game"
        }
        val fpsLimitPresent = firstBool("fps_limit_present", false)
        val fpsHold = firstBool("fps_hold", true)
        val fpsOwnedDefault = firstBool("fps_owned_default", false)
        val fpsStepElapsed = firstBool("fps_step_elapsed", false)
        val opMode = when (parsed.opMode) {
            "handheld", "docked", "auto" -> parsed.opMode
            else -> "auto"
        }
        val pkgTag = parsed.rawMap["package"]?.firstOrNull()?.firstOrNull()?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: parsed.builds.lastOrNull()?.versionTag
            ?: "v0"

        return buildString {
            append("format = \"pnk-runtime/1\"\n")
            append("driver_rules = []\n")
            append("options = []\n")
            append("\n[engine]\n")
            append("family = \"$engineFamily\"\n")
            append("preset = \"$enginePreset\"\n")
            append("\n[memory]\n")
            append("mem_reserve = $memReserve\n")
            append("mem_alias = $memAlias\n")
            append("sys_resource = $sysResource\n")
            append("app_pool = $appPool\n")
            append("mem_stack = $memStack\n")
            append("mem_used = $memUsed\n")
            append("address_space_bits = $addressSpaceBits\n")
            append("stdalloc_cap = $stdallocCap\n")
            append("mem_map_limit = $memMapLimit\n")
            append("\n[pacing]\n")
            append("fps_limit = $fpsLimit\n")
            append("fps_limit_max = $fpsLimitMax\n")
            append("fps_limit_min = $fpsLimitMin\n")
            append("fps_target = $fpsTarget\n")
            append("fps_modes = [${fpsModes.joinToString(", ")}]\n")
            append("present_interval = \"$presentInterval\"\n")
            append("fps_limit_present = $fpsLimitPresent\n")
            append("fps_hold = $fpsHold\n")
            append("fps_owned_default = $fpsOwnedDefault\n")
            append("fps_step_elapsed = $fpsStepElapsed\n")
            append("\n[display_defaults]\n")
            append("op_mode = \"$opMode\"\n")
            append("perf_mode = \"follow\"\n")
            append("screen_mode = \"default\"\n")
            append("screen_mode_free = false\n")
            append("needs_firmware_fonts = false\n")
            append("movie_nv12_colorspace = 0\n")
            append("avc_low_latency = true\n")
            append("\n[policies.gpu]\n")
            append("tex_residency = \"standard\"\n")
            append("tex_upload_track = \"follow\"\n")
            append("tex_linger = \"off\"\n")
            append("tex_soft_mips = 0\n")
            append("render_pass = \"dynamic\"\n")
            append("barrier_mode = \"coalesced\"\n")
            append("pso_prep = \"seeded_and_learned\"\n")
            append("pso_async = \"async_skip_warm\"\n")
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
            append("fg_compositor_rotate = false\n")
            append("\n[policies.nvn]\n")
            append("replay_threading = \"worker\"\n")
            append("dirty_block_kb = 64\n")
            append("vconv_range = true\n")
            append("\n[policies.host]\n")
            append("thread_pacing = \"power_save\"\n")
            append("spin_budget_us = 25\n")
            append("core_preempt = \"off\"\n")
            append("alloc_big_align = true\n")
            append("audio_clock = \"frames\"\n")
            append("audio_feeder_ring = true\n")
            append("ikb_appear_delay = 0\n")
            append("ikb_word_guard = false\n")
            append("\n[policies.power]\n")
            append("gpu_floor = \"off\"\n")
            append("adpf = \"hint_only\"\n")
            append("thermal_cap_30fps = false\n")
            append("\n[metadata]\n")
            append("title_id = \"${parsed.titleId}\"\n")
            append("program_id = \"${parsed.titleId}\"\n")
            append("name = \"${sanitizeTomlString(parsed.name.ifBlank { parsed.titleId })}\"\n")
            append("package = \"${sanitizeTomlString(pkgTag)}\"\n")
            if (parsed.romfsMarker.isNotBlank()) {
                append("romfs_marker = \"${sanitizeTomlString(parsed.romfsMarker)}\"\n")
            }
            val shaderNote = parsed.rawMap["shader_note"]?.firstOrNull()?.joinToString(" ")?.trim().orEmpty()
            if (shaderNote.isNotEmpty()) {
                append("shader_note = \"${sanitizeTomlString(shaderNote)}\"\n")
            }
            val baseline = firstLong("baseline", 0L)
            append("baseline = $baseline\n")
            if (parsed.builds.isEmpty()) {
                append("builds = []\n")
            } else {
                append("builds = [\n")
                for (b in parsed.builds) {
                    val disp = b.displayVersion.ifBlank { b.versionTag }
                    val parts = listOf(b.versionTag, disp) + b.moduleTokens
                    val joined = parts.joinToString("\\t") { sanitizeTomlString(it) }
                    append("    \"$joined\",\n")
                }
                append("]\n")
            }
            append("android_builds = []\n")
            append("cheats = []\n")
            append("devtools = []\n")
            append("graphics_scale = []\n")
            append("scene_arg = []\n")
            append("\n[legacy_env]\n")
        }
    }

    private fun computeBuildKitPartDigest(files: Map<String, ByteArray>, prefix: String): String {
        val sb = StringBuilder()
        for ((k, v) in files) {
            if (k.startsWith(prefix) && !k.endsWith("/vk_delta.tsv")) {
                sb.append(k).append('\t').append(sha256Hex(v)).append('\n')
            }
        }
        return sha256Hex(sb.toString().toByteArray(Charsets.UTF_8))
    }

    private fun computeShaderInputsDigest(files: Map<String, ByteArray>, tid: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val inputTables = listOf(
            "shader_facts.tsv",
            "shader_map.tsv",
            "shader_map.tsv.conflicts.tsv",
            "shader_pairs.tsv",
            "pso_pairs.tsv",
            "bf_want.tsv",
            "geo_mesh.tsv",
            "dual_want.tsv",
        )
        val missing = "missing".toByteArray(Charsets.UTF_8)
        for (name in inputTables) {
            md.update("game/$name".toByteArray(Charsets.UTF_8))
            md.update(0)
            md.update(files["$KIT_GAMES_PREFIX$tid/$name"] ?: missing)
            md.update(0)
        }
        val gameTsv = files["$KIT_GAMES_PREFIX$tid/game.tsv"]?.toString(Charsets.UTF_8).orEmpty()
        for (rawLine in gameTsv.split('\n')) {
            val line = rawLine.trimEnd('\r')
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val key = line.substringBefore('\t')
            if (key.startsWith("nvn_") || key.startsWith("shader_")) {
                md.update((line + "\n").toByteArray(Charsets.UTF_8))
            }
        }
        return toHex(md.digest()).take(12)
    }

    private fun computePnkModuleDigests(entries: Map<String, ByteArray>): Map<String, String> {
        val grouped = TreeMap<String, MutableList<Pair<String, ByteArray>>>()
        for ((path, bytes) in entries) {
            val mod = moduleForPnkPath(path) ?: continue
            grouped.getOrPut(mod) { mutableListOf() }.add(path to bytes)
        }
        val out = TreeMap<String, String>()
        for ((mod, list) in grouped) {
            list.sortWith { a, b -> compareUnsignedUtf8(a.first, b.first) }
            val buf = ByteArrayOutputStream()
            for ((path, bytes) in list) {
                buf.write(sha256Hex(bytes).toByteArray(Charsets.UTF_8))
                buf.write("  ".toByteArray(Charsets.UTF_8))
                buf.write(path.toByteArray(Charsets.UTF_8))
                buf.write('\n'.code)
            }
            out[mod] = sha256Hex(buf.toByteArray())
        }
        return out
    }

    private fun parseDeclaredModuleDigests(tomlText: String): Map<String, Pair<String, String>> {
        val shas = LinkedHashMap<String, String>()
        val impacts = LinkedHashMap<String, String>()
        var inModulesTable = false
        var currentMod: String? = null
        val inlineRe = Regex("^([a-z_]+)\\s*=\\s*\\{(.+)\\}$")
        val shaRe = Regex("sha256\\s*=\\s*\"([0-9a-f]{64})\"")
        val impactRe = Regex("impact\\s*=\\s*\"([a-z]+)\"")
        for (raw in tomlText.split('\n')) {
            val line = raw.trim()
            if (line == "[modules]") {
                inModulesTable = true
                currentMod = null
            } else if (line.startsWith("[modules.") && line.endsWith("]")) {
                inModulesTable = false
                currentMod = line.removePrefix("[modules.").removeSuffix("]").trim()
            } else if (line.startsWith("[")) {
                inModulesTable = false
                currentMod = null
            } else if (inModulesTable) {
                val im = inlineRe.find(line)
                if (im != null) {
                    val mod = im.groupValues[1]
                    val body = im.groupValues[2]
                    shaRe.find(body)?.let { shas[mod] = it.groupValues[1] }
                    impactRe.find(body)?.let { impacts[mod] = it.groupValues[1] }
                }
            } else if (currentMod != null) {
                shaRe.find(line)?.let { shas[currentMod] = it.groupValues[1] }
                impactRe.find(line)?.let { impacts[currentMod] = it.groupValues[1] }
            }
        }
        val out = LinkedHashMap<String, Pair<String, String>>()
        for ((mod, sha) in shas) {
            out[mod] = sha to (impacts[mod] ?: "")
        }
        return out
    }

    private fun moduleForPnkPath(path: String): String? {
        if (path == "compat.toml") return "compat"
        val slash = path.indexOf('/')
        if (slash <= 0 || slash == path.length - 1) return null
        val head = path.substring(0, slash)
        return if (head != "compat" && head in PNK_KNOWN_MODULES) head else null
    }

    private fun detectEngine(parsed: ParsedGameTsv, dir: File): String {
        val marker = parsed.romfsMarker.lowercase(Locale.US)
        val raw = parsed.cleanText.lowercase(Locale.US)
        return when {
            raw.contains("ue5") || marker.contains(".utoc") || marker.contains(".ucas") -> "ue5"
            raw.contains("ue_texture_pool") || raw.contains("ue_fps_cvar") || marker.contains(".pak") -> "ue4"
            marker.contains("globalgamemanagers") || marker.contains("unity") || marker.contains("runtimeinitializeonloads") || marker.endsWith("boot.config") || raw.contains("unity") -> "unity"
            marker.contains(".szs") || marker.contains(".sarc") || marker.contains(".bfres") -> "nintendo"
            File(dir, "shader_map.tsv").let { it.isFile && it.length() > 0L } -> "custom"
            else -> "unknown"
        }
    }

    private fun resolvePnkEngine(override: String, detected: String): String {
        val valid = setOf("nintendo", "ue4", "ue5", "unity", "custom", "unknown")
        val cand = override.trim().lowercase(Locale.US)
        return if (cand in valid) cand else if (detected in valid) detected else "unknown"
    }

    /**
     * Writes a strict canonical ZIP container matching `pnk-format-1.0.0/src/container.rs`:
     * - `kit.toml` is entry #0 at byte offset 0, STORED (method 0)
     * - payload entries are DEFLATED (method 8) with precomputed CRC32 + sizes in the local header
     * - flags = 0x0800 (UTF-8 only; bit 3 data-descriptor 0x0008 is NEVER set)
     * - zero extra fields, zero entry comments, zero archive comment, contiguous offsets
     */
    private fun writeCanonicalPnkZip(
        kitTomlBytes: ByteArray,
        payloadEntries: Map<String, ByteArray>,
    ): ByteArray {
        data class CdRecord(
            val nameBytes: ByteArray,
            val method: Int,
            val crc32: Int,
            val compSize: Int,
            val uncompSize: Int,
            val localOffset: Int,
        )

        val dosTime = 0x0000
        val dosDate = 0x5821 // 2024-01-01 00:00:00
        val flags = 0x0800   // UTF-8 filename only (pnk-format forbids bit 3 / 0x0008)
        val verNeeded = 20
        val verMadeBy = 20

        val out = ByteArrayOutputStream()
        val cdRecords = ArrayList<CdRecord>(payloadEntries.size + 1)

        fun writeLe16(buf: ByteArrayOutputStream, v: Int) {
            buf.write(v and 0xFF)
            buf.write((v ushr 8) and 0xFF)
        }

        fun writeLe32(buf: ByteArrayOutputStream, v: Int) {
            buf.write(v and 0xFF)
            buf.write((v ushr 8) and 0xFF)
            buf.write((v ushr 16) and 0xFF)
            buf.write((v ushr 24) and 0xFF)
        }

        fun deflateRaw(raw: ByteArray): ByteArray {
            val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
            try {
                deflater.setInput(raw)
                deflater.finish()
                val compressed = ByteArrayOutputStream(raw.size)
                val tmp = ByteArray(8192)
                while (!deflater.finished()) {
                    val n = deflater.deflate(tmp)
                    if (n > 0) compressed.write(tmp, 0, n)
                    else if (deflater.needsInput()) break
                }
                return compressed.toByteArray()
            } finally {
                deflater.end()
            }
        }

        fun writeEntry(name: String, raw: ByteArray, deflate: Boolean) {
            val nameBytes = name.toByteArray(Charsets.UTF_8)
            val crc = CRC32().apply { update(raw) }.value.toInt()
            val body = if (deflate) deflateRaw(raw) else raw
            val method = if (deflate) 8 else 0
            val localOffset = out.size()

            // Local file header (30 bytes + name)
            writeLe32(out, 0x04034B50)
            writeLe16(out, verNeeded)
            writeLe16(out, flags)
            writeLe16(out, method)
            writeLe16(out, dosTime)
            writeLe16(out, dosDate)
            writeLe32(out, crc)
            writeLe32(out, body.size)
            writeLe32(out, raw.size)
            writeLe16(out, nameBytes.size)
            writeLe16(out, 0) // extra length = 0
            out.write(nameBytes)
            out.write(body)

            cdRecords.add(CdRecord(nameBytes, method, crc, body.size, raw.size, localOffset))
        }

        writeEntry("kit.toml", kitTomlBytes, deflate = false)
        for ((path, bytes) in payloadEntries) {
            writeEntry(path, bytes, deflate = true)
        }

        val cdOffset = out.size()
        for (rec in cdRecords) {
            // Central directory file header (46 bytes + name)
            writeLe32(out, 0x02014B50)
            writeLe16(out, verMadeBy)
            writeLe16(out, verNeeded)
            writeLe16(out, flags)
            writeLe16(out, rec.method)
            writeLe16(out, dosTime)
            writeLe16(out, dosDate)
            writeLe32(out, rec.crc32)
            writeLe32(out, rec.compSize)
            writeLe32(out, rec.uncompSize)
            writeLe16(out, rec.nameBytes.size)
            writeLe16(out, 0) // extra length = 0
            writeLe16(out, 0) // comment length = 0
            writeLe16(out, 0) // disk number start = 0
            writeLe16(out, 0) // internal attrs = 0
            writeLe32(out, 0) // external attrs = 0
            writeLe32(out, rec.localOffset)
            out.write(rec.nameBytes)
        }
        val cdSize = out.size() - cdOffset

        // End of central directory record (22 bytes, comment length = 0)
        writeLe32(out, 0x06054B50)
        writeLe16(out, 0) // disk number
        writeLe16(out, 0) // start disk
        writeLe16(out, cdRecords.size)
        writeLe16(out, cdRecords.size)
        writeLe32(out, cdSize)
        writeLe32(out, cdOffset)
        writeLe16(out, 0) // comment length = 0

        return out.toByteArray()
    }

    private fun writeStoredEntry(zos: ZipOutputStream, name: String, data: ByteArray) {
        val crc = CRC32().apply { update(data) }.value
        val entry = ZipEntry(name).apply {
            method = ZipEntry.STORED
            size = data.size.toLong()
            compressedSize = data.size.toLong()
            this.crc = crc
            time = FIXED_KIT_TIME_MS
        }
        zos.putNextEntry(entry)
        zos.write(data)
        zos.closeEntry()
    }

    private fun writeDeflatedEntry(zos: ZipOutputStream, name: String, data: ByteArray) {
        val entry = ZipEntry(name).apply {
            method = ZipEntry.DEFLATED
            time = FIXED_KIT_TIME_MS
        }
        zos.putNextEntry(entry)
        zos.write(data)
        zos.closeEntry()
    }

    private fun copyToPublicDir(src: File, publicDir: File?): String? {
        if (publicDir == null) return null
        return runCatching {
            publicDir.mkdirs()
            val dst = File(publicDir, src.name)
            FileOutputStream(dst).use { out ->
                FileInputStream(src).use { inp -> inp.copyTo(out) }
            }
            dst.absolutePath
        }.getOrNull()
    }

    private fun countShaderRows(file: File): Int =
        runCatching {
            file.useLines(Charsets.UTF_8) { seq ->
                seq.count { it.isNotBlank() && !it.startsWith("#") }
            }
        }.getOrDefault(0)

    private fun countShaderRowsBytes(bytes: ByteArray): Int =
        String(bytes, Charsets.UTF_8).lineSequence().count { it.isNotBlank() && !it.startsWith("#") }

    private fun normalizeLfIfText(name: String, bytes: ByteArray): ByteArray {
        val lower = name.lowercase(Locale.US)
        return if (lower.endsWith(".tsv") || lower.endsWith(".toml") || lower.endsWith(".txt") || lower.endsWith(".json")) {
            normalizeLf(bytes)
        } else {
            bytes
        }
    }

    private fun normalizeLf(bytes: ByteArray): ByteArray {
        val s = String(bytes, Charsets.UTF_8).replace("\r\n", "\n").replace("\r", "\n")
        return s.toByteArray(Charsets.UTF_8)
    }

    private fun decodeStrictUtf8(bytes: ByteArray, what: String, errors: MutableList<String>): String {
        if (bytes.any { it == 0.toByte() }) {
            errors += "$what contains NUL bytes"
        }
        return runCatching {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        }.getOrElse {
            errors += "$what is not valid UTF-8"
            ""
        }
    }

    private fun isSemverGreater(candidate: String, baseline: String): Boolean {
        fun nums(v: String): List<Int> =
            v.trim().removePrefix("v").removePrefix("V").substringBefore('-')
                .split('.').map { it.toIntOrNull() ?: 0 }
        val a = nums(candidate)
        val b = nums(baseline)
        val n = maxOf(a.size, b.size)
        for (i in 0 until n) {
            val av = a.getOrElse(i) { 0 }
            val bv = b.getOrElse(i) { 0 }
            if (av != bv) return av > bv
        }
        return false
    }

    private fun parseHexOrDec(raw: String): Long? {
        val t = raw.trim()
        return if (t.startsWith("0x", ignoreCase = true)) {
            t.substring(2).toLongOrNull(16)
        } else {
            t.toLongOrNull(10)
        }
    }

    private fun sanitizeSingleLineField(s: String): String =
        s.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').trim().take(MAX_FIELD_LEN)

    private fun sanitizeTabFree(s: String): String =
        s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()

    private fun sanitizeTomlString(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"").replace('\n', ' ').replace('\r', ' ').trim()

    private fun compareUnsignedUtf8(a: String, b: String): Int {
        val ba = a.toByteArray(Charsets.UTF_8)
        val bb = b.toByteArray(Charsets.UTF_8)
        val minLen = minOf(ba.size, bb.size)
        for (i in 0 until minLen) {
            val d = (ba[i].toInt() and 0xFF) - (bb[i].toInt() and 0xFF)
            if (d != 0) return d
        }
        return ba.size - bb.size
    }

    private fun sha256Hex(bytes: ByteArray): String =
        toHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun toHex(bytes: ByteArray): String {
        val hex = CharArray(bytes.size * 2)
        val digits = "0123456789abcdef"
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            hex[i * 2] = digits[v ushr 4]
            hex[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(hex)
    }
}
