package dev.shellkit.app.engine

import java.io.BufferedInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream

object DumpInspector {
    private val NCA_HASH_NAME = Regex("^([0-9a-fA-F]{32})(?:\\.cnmt)?\\.nca$")
    private val TITLE_ID_REGEX = Regex("(?<![0-9a-fA-F])(0100[0-9a-fA-F]{12})(?![0-9a-fA-F])")

    private data class Pfs0Entry(
        val offset: Long,
        val size: Long,
        val name: String,
    )

    fun verifyIntegrity(
        fileName: String,
        fileSizeBytes: Long,
        inputStream: InputStream,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): IntegrityReport {
        val lower = fileName.lowercase(Locale.US)
        if (lower.endsWith(".nsz")) {
            return IntegrityReport(
                format = DumpFormat.NSZ_COMPRESSED,
                fileName = fileName,
                fileSizeBytes = fileSizeBytes,
                passed = false,
                summary = "Compressed .nsz detected. Decompress to .nsp before extracting a game profile.",
                detectedTitleId = extractTitleIdFromText(fileName),
            )
        }
        if (lower.endsWith(".xcz")) {
            return IntegrityReport(
                format = DumpFormat.XCZ_COMPRESSED,
                fileName = fileName,
                fileSizeBytes = fileSizeBytes,
                passed = false,
                summary = "Compressed .xcz detected. Decompress to .xci before extracting a game profile.",
                detectedTitleId = extractTitleIdFromText(fileName),
            )
        }

        val buffered = BufferedInputStream(inputStream, 64 * 1024)
        buffered.mark(512)
        val probe = ByteArray(512)
        val read = readUpTo(buffered, probe)
        buffered.reset()

        if (read < 4) {
            return IntegrityReport(
                format = DumpFormat.UNKNOWN,
                fileName = fileName,
                fileSizeBytes = fileSizeBytes,
                passed = false,
                summary = "File is empty or truncated (fewer than 4 bytes).",
            )
        }

        val magic4 = String(probe, 0, 4, Charsets.US_ASCII)
        return when {
            magic4 == "PFS0" -> verifyPfs0(fileName, fileSizeBytes, buffered, onProgress)
            magic4.startsWith("PK") -> verifyNupZip(fileName, fileSizeBytes, buffered, onProgress)
            read >= 0x104 && String(probe, 0x100, 4, Charsets.US_ASCII) == "HEAD" -> {
                verifyXciHeader(fileName, fileSizeBytes, probe, onProgress)
            }
            else -> IntegrityReport(
                format = DumpFormat.UNKNOWN,
                fileName = fileName,
                fileSizeBytes = fileSizeBytes,
                passed = false,
                summary = "Unrecognized dump header. Expected .nsp (PFS0), .xci (HEAD), or .nup archive.",
                detectedTitleId = extractTitleIdFromText(fileName),
            )
        }
    }

    private fun verifyPfs0(
        fileName: String,
        fileSizeBytes: Long,
        stream: InputStream,
        onProgress: (Float, String) -> Unit,
    ): IntegrityReport {
        val header = readExactOrNull(stream, 16)
            ?: return failPfs0(fileName, fileSizeBytes, "Truncated PFS0 header.")
        val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        bb.int // magic PFS0
        val fileCount = bb.int
        val stringTableSize = bb.int
        bb.int // reserved

        if (fileCount <= 0 || fileCount > 4096 || stringTableSize <= 0 || stringTableSize > 4 * 1024 * 1024) {
            return failPfs0(fileName, fileSizeBytes, "Invalid PFS0 entry table (entries=$fileCount).")
        }

        val tableBytes = readExactOrNull(stream, fileCount * 24)
            ?: return failPfs0(fileName, fileSizeBytes, "Truncated PFS0 file table.")
        val stringBytes = readExactOrNull(stream, stringTableSize)
            ?: return failPfs0(fileName, fileSizeBytes, "Truncated PFS0 string table.")

        val tableBuf = ByteBuffer.wrap(tableBytes).order(ByteOrder.LITTLE_ENDIAN)
        val entries = mutableListOf<Pfs0Entry>()
        for (i in 0 until fileCount) {
            val offset = tableBuf.long
            val size = tableBuf.long
            val nameOff = tableBuf.int
            tableBuf.int // pad
            if (offset < 0L || size < 0L || nameOff < 0 || nameOff >= stringBytes.size) {
                return failPfs0(fileName, fileSizeBytes, "Corrupt PFS0 entry #$i metadata.")
            }
            val name = readNullTerminated(stringBytes, nameOff)
            entries.add(Pfs0Entry(offset, size, name))
        }

        if (entries.any { it.name.lowercase(Locale.US).endsWith(".ncz") }) {
            return IntegrityReport(
                format = DumpFormat.NSZ_COMPRESSED,
                fileName = fileName,
                fileSizeBytes = fileSizeBytes,
                passed = false,
                summary = "Archive contains compressed .ncz payloads. Decompress to standard .nsp first.",
                detectedTitleId = extractTitleIdFromEntries(entries, fileName),
            )
        }

        val dataStart = 16L + (fileCount * 24L) + stringTableSize.toLong()
        if (fileSizeBytes > 0L) {
            val maxEnd = entries.maxOfOrNull { dataStart + it.offset + it.size } ?: dataStart
            if (maxEnd > fileSizeBytes) {
                return failPfs0(
                    fileName,
                    fileSizeBytes,
                    "Dump is truncated (expected at least $maxEnd bytes, got $fileSizeBytes).",
                )
            }
        }

        val sorted = entries.sortedBy { it.offset }
        val totalNcaBytes = sorted
            .filter { it.name.lowercase(Locale.US).endsWith(".nca") }
            .sumOf { it.size }
            .coerceAtLeast(1L)

        var cursor = 0L
        var hashedBytes = 0L
        val results = mutableListOf<NcaCheckResult>()
        val hasTicket = sorted.any { it.name.lowercase(Locale.US).endsWith(".tik") }
        val hasCnmt = sorted.any { it.name.lowercase(Locale.US).contains(".cnmt") }
        val buf = ByteArray(64 * 1024)

        for (entry in sorted) {
            if (entry.offset < cursor) {
                return failPfs0(fileName, fileSizeBytes, "Overlapping PFS0 entry offsets near ${entry.name}.")
            }
            val gap = entry.offset - cursor
            if (gap > 0L) {
                if (!skipExact(stream, gap)) {
                    return failPfs0(fileName, fileSizeBytes, "Unexpected EOF before ${entry.name}.")
                }
                cursor += gap
            }

            val lowerName = entry.name.lowercase(Locale.US)
            if (lowerName.endsWith(".nca")) {
                val md = MessageDigest.getInstance("SHA-256")
                var remaining = entry.size
                while (remaining > 0L) {
                    val toRead = minOf(buf.size.toLong(), remaining).toInt()
                    val n = stream.read(buf, 0, toRead)
                    if (n <= 0) {
                        return failPfs0(fileName, fileSizeBytes, "Truncated NCA stream inside ${entry.name}.")
                    }
                    md.update(buf, 0, n)
                    remaining -= n.toLong()
                    cursor += n.toLong()
                    hashedBytes += n.toLong()
                    onProgress((hashedBytes.toFloat() / totalNcaBytes.toFloat()).coerceIn(0f, 1f), "Hashing ${entry.name}")
                }
                val digestHex = md.digest().joinToString("") { "%02x".format(it) }
                val match = NCA_HASH_NAME.matchEntire(entry.name)
                if (match != null) {
                    val expected = match.groupValues[1].lowercase(Locale.US)
                    val ok = digestHex.startsWith(expected)
                    results.add(
                        NcaCheckResult(
                            name = entry.name,
                            sizeBytes = entry.size,
                            expectedPrefix = expected,
                            actualSha256 = digestHex,
                            passed = ok,
                            note = if (ok) "SHA-256 matches NCA ID" else "SHA-256 mismatch (corrupt NCA)",
                        )
                    )
                } else {
                    results.add(
                        NcaCheckResult(
                            name = entry.name,
                            sizeBytes = entry.size,
                            expectedPrefix = null,
                            actualSha256 = digestHex,
                            passed = true,
                            note = "Hashed (non-standard NCA filename)",
                        )
                    )
                }
            } else {
                if (!skipExact(stream, entry.size)) {
                    return failPfs0(fileName, fileSizeBytes, "Unexpected EOF while reading ${entry.name}.")
                }
                cursor += entry.size
            }
        }

        val failedCount = results.count { !it.passed }
        val passed = results.isNotEmpty() && failedCount == 0
        val summary = when {
            results.isEmpty() -> "PFS0 archive contained no .nca files."
            failedCount > 0 -> "$failedCount of ${results.size} NCA file(s) failed SHA-256 integrity verification."
            else -> "Verified ${results.size} NCA file(s): all SHA-256 hashes match."
        }
        return IntegrityReport(
            format = DumpFormat.NSP_PFS0,
            fileName = fileName,
            fileSizeBytes = fileSizeBytes,
            passed = passed,
            summary = summary,
            ncaResults = results,
            hasTicket = hasTicket,
            hasCnmt = hasCnmt,
            detectedTitleId = extractTitleIdFromEntries(entries, fileName),
        )
    }

    private fun verifyXciHeader(
        fileName: String,
        fileSizeBytes: Long,
        probe: ByteArray,
        onProgress: (Float, String) -> Unit,
    ): IntegrityReport {
        onProgress(0.5f, "Validating XCI card header")
        val bb = ByteBuffer.wrap(probe).order(ByteOrder.LITTLE_ENDIAN)
        val hfs0Offset = bb.getLong(0x130)
        val hfs0Size = bb.getLong(0x138)
        val headerValid = hfs0Offset > 0L && hfs0Size > 0L && (fileSizeBytes <= 0L || hfs0Offset + hfs0Size <= fileSizeBytes)
        onProgress(1f, "XCI header check complete")
        return IntegrityReport(
            format = DumpFormat.XCI_HEAD,
            fileName = fileName,
            fileSizeBytes = fileSizeBytes,
            passed = headerValid,
            summary = if (headerValid) {
                "Valid XCI card header (HFS0 partition table at 0x${hfs0Offset.toString(16)})."
            } else {
                "Invalid or truncated XCI HFS0 partition table."
            },
            detectedTitleId = extractTitleIdFromText(fileName),
        )
    }

    private fun verifyNupZip(
        fileName: String,
        fileSizeBytes: Long,
        stream: InputStream,
        onProgress: (Float, String) -> Unit,
    ): IntegrityReport {
        var entryCount = 0
        var hasMain = false
        var hasRomfs = false
        ZipInputStream(stream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entryCount += 1
                val name = entry.name.lowercase(Locale.US)
                if (name.endsWith("/exefs/main") || name == "exefs/main") hasMain = true
                if (name.contains("/romfs/") || name.startsWith("romfs/")) hasRomfs = true
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        onProgress(1f, "Checked $entryCount .nup entries")
        val ok = entryCount > 0 && (hasMain || hasRomfs)
        return IntegrityReport(
            format = DumpFormat.NUP_ARCHIVE,
            fileName = fileName,
            fileSizeBytes = fileSizeBytes,
            passed = ok,
            summary = if (ok) {
                "Valid .nup archive ($entryCount entries; ExeFS main=${if (hasMain) "yes" else "no"})."
            } else {
                "Archive is missing expected .nup ExeFS/RomFS layout."
            },
            detectedTitleId = extractTitleIdFromText(fileName),
        )
    }

    fun surveyNupArchive(
        fileName: String,
        inputStream: InputStream,
        activeToolPacks: List<String>,
    ): SurveyResult {
        val names = mutableListOf<String>()
        var is64Bit: Boolean? = null
        ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    names.add(entry.name)
                    val low = entry.name.lowercase(Locale.US)
                    if (is64Bit == null && (low == "exefs/main.npdm" || low.endsWith("/exefs/main.npdm"))) {
                        val hdr = ByteArray(0x10)
                        var got = 0
                        while (got < hdr.size) {
                            val n = zis.read(hdr, got, hdr.size - got)
                            if (n <= 0) break
                            got += n
                        }
                        if (got >= 0x10 && String(hdr, 0, 4, Charsets.US_ASCII) == "META") {
                            is64Bit = (hdr[0x0C].toInt() and 0x01) != 0
                        }
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        val base = classifyEntries(fileName, names, activeToolPacks)
        return if (is64Bit == false) {
            base.copy(
                is64Bit = false,
                supported = false,
                unsupportedReason = "32-bit (ARM32) Nintendo Switch game detected. 32-bit games are not supported by Peanuts Native.",
            )
        } else {
            base
        }
    }

    fun classifyEntries(
        fileName: String,
        entryNames: List<String>,
        activeToolPacks: List<String>,
    ): SurveyResult {
        val titleId = extractTitleIdFromText(fileName) ?: "0100000000000000"
        val gameName = fileName
            .substringBeforeLast('.')
            .replace(Regex("\\[.*?\\]"), "")
            .replace(Regex("_*0100[0-9a-fA-F]{12}_*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("_*v\\d+_*", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+"), " ")
            .trim(' ', '_', '-')
            .ifBlank { "Unknown Title" }
        val activeLower = activeToolPacks.map { it.lowercase(Locale.US) }

        val markerTiger = entryNames.firstOrNull { it.lowercase(Locale.US).endsWith(".tiger") }
        val markerUtoc = entryNames.firstOrNull { it.lowercase(Locale.US).endsWith(".utoc") }
        val markerPak = entryNames.firstOrNull { it.lowercase(Locale.US).endsWith(".pak") }
        val markerTtarch = entryNames.firstOrNull { it.lowercase(Locale.US).endsWith(".ttarch2") }
        val markerUnity = entryNames.firstOrNull {
            val l = it.lowercase(Locale.US)
            l.contains("globalgamemanagers") ||
                l.endsWith(".assets") ||
                l.endsWith("data.unity3d") ||
                l.endsWith("runtimeinitializeonloads.json") ||
                l.endsWith("unity default resources") ||
                l.endsWith("data/boot.config")
        }
        val markerGameMaker = entryNames.firstOrNull {
            val base = it.replace('\\', '/').substringAfterLast('/').lowercase(Locale.US)
            base == "game.win" || base == "data.win" || base == "game.unx"
        }
        val markerNintendo = entryNames.firstOrNull {
            val l = it.lowercase(Locale.US)
            l.endsWith(".spv") || l.endsWith(".shbin") || l.endsWith(".bnsh") ||
                l.endsWith(".bfsha") || l.endsWith(".sarc") || l.endsWith(".szs") ||
                l.endsWith(".bfres") || l.endsWith(".zs") || l.endsWith(".fxbnvn") ||
                l.endsWith(".nvn") || l.endsWith(".glsl") || l.endsWith(".shb") ||
                l.endsWith(".cpk") || l.endsWith(".arc") || l.endsWith(".pck") ||
                l.endsWith(".xnb") || l.endsWith(".yc") || l.endsWith(".nushdb")
        }

        val engine: String
        val marker: String?
        var supported = true
        var reason: String? = null

        when {
            markerTiger != null -> {
                engine = "tiger"
                marker = normalizeRomfsMarker(markerTiger)
            }
            markerUtoc != null -> {
                engine = "ue5"
                marker = normalizeRomfsMarker(markerUtoc)
            }
            markerPak != null -> {
                engine = "ue4"
                marker = normalizeRomfsMarker(markerPak)
            }
            markerTtarch != null -> {
                engine = "telltale"
                marker = normalizeRomfsMarker(markerTtarch)
            }
            markerUnity != null -> {
                engine = "unity"
                marker = normalizeRomfsMarker(markerUnity)
            }
            markerGameMaker != null -> {
                engine = "gamemaker"
                marker = normalizeRomfsMarker(markerGameMaker)
            }
            markerNintendo != null -> {
                engine = "nintendo"
                marker = normalizeRomfsMarker(markerNintendo)
            }
            else -> {
                engine = "custom"
                marker = entryNames.firstOrNull { it.contains("romfs", ignoreCase = true) }
                    ?.let(::normalizeRomfsMarker)
                    ?: entryNames.firstOrNull { it.isNotBlank() && !it.endsWith(".nca", ignoreCase = true) }
                        ?.let(::normalizeRomfsMarker)
                if (activeLower.isEmpty()) {
                    supported = false
                    reason = "No built-in archive reader matched this game's RomFS layout (${marker ?: "custom archive"}). Import a custom Tool Pack reader or request support."
                }
            }
        }

        val versionMatch = Regex("update/v?(\\d+)/", RegexOption.IGNORE_CASE)
            .find(entryNames.joinToString("\n"))
            ?: Regex("[\\[_\\s]v(\\d+)[\\]_\\s.]", RegexOption.IGNORE_CASE).find(fileName)
        val gameVersion = versionMatch?.let { "v${it.groupValues[1]}" } ?: "v0"

        return SurveyResult(
            titleId = titleId,
            gameName = gameName,
            gameVersion = gameVersion,
            buildId = "survey-ready",
            engineFamily = engine,
            romfsMarker = marker,
            is64Bit = true,
            supported = supported,
            unsupportedReason = reason,
            activeToolPacks = activeToolPacks,
        )
    }

    private fun normalizeRomfsMarker(entry: String): String {
        val clean = entry.replace('\\', '/').trimStart('/')
        val idx = clean.lowercase(Locale.US).indexOf("romfs/")
        return if (idx >= 0) clean.substring(idx + "romfs/".length).trimStart('/') else clean
    }

    private fun failPfs0(fileName: String, size: Long, msg: String): IntegrityReport {
        return IntegrityReport(
            format = DumpFormat.NSP_PFS0,
            fileName = fileName,
            fileSizeBytes = size,
            passed = false,
            summary = msg,
            detectedTitleId = extractTitleIdFromText(fileName),
        )
    }

    private fun extractTitleIdFromEntries(entries: List<Pfs0Entry>, fallbackName: String): String? {
        for (e in entries) {
            val found = extractTitleIdFromText(e.name)
            if (found != null) return found
        }
        return extractTitleIdFromText(fallbackName)
    }

    fun extractTitleIdFromText(text: String): String? {
        return TITLE_ID_REGEX.find(text)?.groupValues?.get(1)?.uppercase(Locale.US)
    }

    private fun readNullTerminated(bytes: ByteArray, offset: Int): String {
        var end = offset
        while (end < bytes.size && bytes[end].toInt() != 0) end += 1
        return String(bytes, offset, end - offset, Charsets.UTF_8)
    }

    private fun readUpTo(stream: InputStream, dst: ByteArray): Int {
        var total = 0
        while (total < dst.size) {
            val n = stream.read(dst, total, dst.size - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun readExactOrNull(stream: InputStream, len: Int): ByteArray? {
        val out = ByteArray(len)
        var off = 0
        while (off < len) {
            val n = stream.read(out, off, len - off)
            if (n <= 0) return null
            off += n
        }
        return out
    }

    private fun skipExact(stream: InputStream, bytes: Long): Boolean {
        var rem = bytes
        val scratch = ByteArray(16 * 1024)
        while (rem > 0L) {
            val n = stream.read(scratch, 0, minOf(scratch.size.toLong(), rem).toInt())
            if (n <= 0) return false
            rem -= n.toLong()
        }
        return true
    }
}
