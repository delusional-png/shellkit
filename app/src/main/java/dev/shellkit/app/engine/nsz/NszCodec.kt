package dev.shellkit.app.engine.nsz

import com.github.luben.zstd.Zstd
import com.github.luben.zstd.ZstdInputStream
import com.github.luben.zstd.ZstdOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.spec.SecretKeySpec

/**
 * Isolated Nintendo Switch container compressor & decompressor:
 *  - NSP (PFS0) <-> NSZ (PFS0 with NCZ entries)
 *  - XCI (HFS0) <-> XCZ (HFS0 with NCZ entries inside the secure partition)
 *
 * Compatible with standard nicoboss/nsz v1 format (both Solid and NCZBLOCK v2).
 * Always writes to a `.tmp` sibling file and atomically renames on success; never modifies input.
 */
object NszCodec {

    private const val IO_BUFFER_SIZE = 1024 * 1024 // 1 MiB streaming chunks
    private const val NCZSECTN_MAGIC = "NCZSECTN"
    private const val NCZBLOCK_MAGIC = "NCZBLOCK"

    internal data class ContainerEntry(
        val name: String,
        val absoluteOffset: Long,
        val size: Long,
        val hashSize: Int = 0x200,
        val sha256: ByteArray = ByteArray(32),
    )

    internal data class Hfs0HeaderInfo(
        val headerSize: Int,
        val entries: List<ContainerEntry>,
    )

    fun detectFormat(channel: FileChannel, fileName: String = ""): NszContainerType {
        val head4 = NszCrypto.readBytesAt(channel, 0L, 4)
        if (head4 != null && String(head4, Charsets.US_ASCII) == "PFS0") {
            val entries = readPfs0Entries(channel, 0L)
            val hasNcz = entries.any { it.name.lowercase(Locale.US).endsWith(".ncz") }
            return if (hasNcz || fileName.lowercase(Locale.US).endsWith(".nsz")) {
                NszContainerType.NSZ
            } else {
                NszContainerType.NSP
            }
        }
        val xciHdr = NszCrypto.readBytesAt(channel, 0L, 0x200)
        if (xciHdr != null && String(xciHdr, 0x100, 4, Charsets.US_ASCII) == "HEAD") {
            val rootOff = ByteBuffer.wrap(xciHdr).order(ByteOrder.LITTLE_ENDIAN).getLong(0x130)
            val root = readHfs0(channel, rootOff)
            val secure = root?.entries?.firstOrNull { it.name.equals("secure", ignoreCase = true) }
            val secEntries = secure?.let { readHfs0(channel, it.absoluteOffset)?.entries }.orEmpty()
            val hasNcz = secEntries.any { it.name.lowercase(Locale.US).endsWith(".ncz") }
            return if (hasNcz || fileName.lowercase(Locale.US).endsWith(".xcz")) {
                NszContainerType.XCZ
            } else {
                NszContainerType.XCI
            }
        }
        return when (fileName.substringAfterLast('.', "").lowercase(Locale.US)) {
            "nsp" -> NszContainerType.NSP
            "nsz" -> NszContainerType.NSZ
            "xci" -> NszContainerType.XCI
            "xcz" -> NszContainerType.XCZ
            else -> NszContainerType.UNKNOWN
        }
    }

    fun suggestedOutputName(inputFileName: String, inputFormat: NszContainerType): String {
        val base = inputFileName.substringBeforeLast('.', inputFileName)
        val ext = inputFormat.targetFormat.extension.ifBlank { "out" }
        return "$base.$ext"
    }

    fun convertAuto(
        inputChannel: FileChannel,
        inputFileName: String,
        outputFile: File,
        keys: Map<String, ByteArray>,
        options: NszOptions = NszOptions(),
        cancelFlag: AtomicBoolean = AtomicBoolean(false),
        onProgress: (NszProgress) -> Unit = {},
        onLog: (String) -> Unit = {},
    ): NszResult {
        val format = detectFormat(inputChannel, inputFileName)
        onLog("NSZ/XCZ detect: file=$inputFileName format=${format.label} size=${inputChannel.size()} bytes")
        return when (format) {
            NszContainerType.NSP -> compressNspToNsz(inputChannel, outputFile, keys, options, cancelFlag, onProgress, onLog)
            NszContainerType.NSZ -> decompressNszToNsp(inputChannel, outputFile, options, cancelFlag, onProgress, onLog)
            NszContainerType.XCI -> compressXciToXcz(inputChannel, outputFile, keys, options, cancelFlag, onProgress, onLog)
            NszContainerType.XCZ -> decompressXczToXci(inputChannel, outputFile, options, cancelFlag, onProgress, onLog)
            NszContainerType.UNKNOWN -> {
                onLog("NSZ/XCZ error: unsupported container format for $inputFileName")
                NszResult(
                    success = false,
                    operation = NszOperation.COMPRESS,
                    inputFormat = NszContainerType.UNKNOWN,
                    outputFormat = NszContainerType.UNKNOWN,
                    error = "Unsupported file format. Pick a valid .nsp, .nsz, .xci, or .xcz Switch game file.",
                )
            }
        }
    }

    fun compressNspToNsz(
        inputChannel: FileChannel,
        outputFile: File,
        keys: Map<String, ByteArray>,
        options: NszOptions = NszOptions(),
        cancelFlag: AtomicBoolean = AtomicBoolean(false),
        onProgress: (NszProgress) -> Unit = {},
        onLog: (String) -> Unit = {},
    ): NszResult {
        val startMs = System.currentTimeMillis()
        val inputSize = inputChannel.size()
        onLog("START COMPRESS NSP->NSZ: inputBytes=$inputSize mode=${options.mode.name} zstdLevel=${options.clampedLevel} blockExp=${options.clampedBlockExponent} verify=${options.verifyOutput} out=${outputFile.name}")
        val headerKey = keys["header_key"]
            ?: return failResult(NszOperation.COMPRESS, NszContainerType.NSP, NszContainerType.NSZ, inputSize, "Missing header_key in prod.keys. Import prod.keys first to compress games.", onLog)

        val entries = readPfs0Entries(inputChannel, 0L)
        if (entries.isEmpty()) {
            return failResult(NszOperation.COMPRESS, NszContainerType.NSP, NszContainerType.NSZ, inputSize, "Could not parse PFS0 header in NSP.", onLog)
        }
        val tickets = parseTickets(inputChannel, entries)
        onLog("PFS0 parsed: entries=${entries.size} tickets=${tickets.size}")

        val plan = entries.map { entry ->
            planNcaCompression(inputChannel, entry, headerKey, tickets, keys)
        }
        val outNames = plan.map { it.outputName }
        val pfs0Layout = buildPfs0HeaderLayout(outNames)

        val tmpFile = prepareTempFile(outputFile)
        try {
            var compressedCount = 0
            var passthroughCount = 0
            var verifiedCount = 0
            val writtenRecords = mutableListOf<Triple<String, Long, Long>>()
            val totalBytes = entries.sumOf { it.size }.coerceAtLeast(1L)
            var processedBytes = 0L

            RandomAccessFile(tmpFile, "rw").use { outRaf ->
                outRaf.setLength(0L)
                // Reserve PFS0 header bytes
                outRaf.write(ByteArray(pfs0Layout.headerSize))
                val dataBase = pfs0Layout.headerSize.toLong()

                for ((idx, item) in plan.withIndex()) {
                    checkCancel(cancelFlag)
                    val entryStartRel = outRaf.filePointer - dataBase
                    val entryStartAbs = outRaf.filePointer
                    val entry = item.entry
                    val entryStartMs = System.currentTimeMillis()

                    if (item.sections != null) {
                        val ctrSecCount = item.sections.count { it.cryptoType == 3L }
                        val rawSecCount = item.sections.size - ctrSecCount
                        val origDigest = MessageDigest.getInstance("SHA-256")
                        compressNcaToNcz(
                            inChannel = inputChannel,
                            entry = entry,
                            sections = item.sections,
                            outRaf = outRaf,
                            options = options,
                            cancelFlag = cancelFlag,
                            origDigest = origDigest,
                            onChunk = { delta ->
                                processedBytes += delta
                                emitProgress(
                                    onProgress, "Compressing", entry.name, idx + 1, plan.size,
                                    processedBytes, totalBytes, outRaf.filePointer, startMs,
                                )
                            },
                        )
                        val writtenSize = outRaf.filePointer - entryStartAbs
                        val compMs = (System.currentTimeMillis() - entryStartMs).coerceAtLeast(1L)
                        var verifyMs = 0L
                        if (options.verifyOutput) {
                            emitProgress(
                                onProgress, "Verifying", item.outputName, idx + 1, plan.size,
                                processedBytes, totalBytes, outRaf.filePointer, startMs,
                            )
                            val vStart = System.currentTimeMillis()
                            val expectedSha = origDigest.digest()
                            val ok = verifyCompressedNczAgainstSha256(
                                outRaf.channel, entryStartAbs, writtenSize, expectedSha, cancelFlag,
                            )
                            verifyMs = (System.currentTimeMillis() - vStart).coerceAtLeast(1L)
                            if (!ok) {
                                throw IOException("Verification failed for ${entry.name}: decompressed stream did not match original NCA.")
                            }
                            verifiedCount++
                        }
                        val ratioPct = if (entry.size > 0L) (writtenSize.toDouble() / entry.size.toDouble() * 100.0) else 100.0
                        val mbps = (entry.size / (1024.0 * 1024.0)) / (compMs / 1000.0)
                        onLog(
                            String.format(
                                Locale.US,
                                "  [%d/%d] COMPRESSED %s -> %s | %d -> %d B (%.1f%%) | secs=%d(ctr=%d,raw=%d) | %.1f MB/s (%dms, verify=%dms)",
                                idx + 1, plan.size, entry.name, item.outputName, entry.size, writtenSize, ratioPct,
                                item.sections.size, ctrSecCount, rawSecCount, mbps, compMs, verifyMs,
                            )
                        )
                        writtenRecords.add(Triple(item.outputName, entryStartRel, writtenSize))
                        compressedCount++
                    } else {
                        copyChannelToRaf(
                            inChannel = inputChannel,
                            srcOffset = entry.absoluteOffset,
                            length = entry.size,
                            outRaf = outRaf,
                            cancelFlag = cancelFlag,
                            onChunk = { delta ->
                                processedBytes += delta
                                emitProgress(
                                    onProgress, "Copying", entry.name, idx + 1, plan.size,
                                    processedBytes, totalBytes, outRaf.filePointer, startMs,
                                )
                            },
                        )
                        val writtenSize = outRaf.filePointer - entryStartAbs
                        onLog("  [${idx + 1}/${plan.size}] PASSTHROUGH ${entry.name} (${entry.size} B, reason=${item.skipReason})")
                        writtenRecords.add(Triple(item.outputName, entryStartRel, writtenSize))
                        passthroughCount++
                    }
                }

                // Patch finalized PFS0 header at offset 0
                val headerBytes = buildPfs0HeaderBytes(pfs0Layout, writtenRecords)
                outRaf.seek(0L)
                outRaf.write(headerBytes)
                outRaf.fd.sync()
            }

            commitTempFile(tmpFile, outputFile)
            val outSize = outputFile.length()
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            val savedPct = if (inputSize > 0L) ((inputSize - outSize).toDouble() / inputSize.toDouble() * 100.0) else 0.0
            val avgMbps = (inputSize / (1024.0 * 1024.0)) / (elapsed / 1000.0)
            onLog(
                String.format(
                    Locale.US,
                    "DONE COMPRESS NSP->NSZ: %d -> %d B (saved %.1f%%) | compressed=%d passthrough=%d verified=%d | %.1f MB/s (%.2fs)",
                    inputSize, outSize, savedPct, compressedCount, passthroughCount, verifiedCount, avgMbps, elapsed / 1000.0,
                )
            )
            return NszResult(
                success = true,
                operation = NszOperation.COMPRESS,
                inputFormat = NszContainerType.NSP,
                outputFormat = NszContainerType.NSZ,
                outputPath = outputFile.absolutePath,
                inputBytes = inputSize,
                outputBytes = outSize,
                compressedNcaCount = compressedCount,
                passthroughEntryCount = passthroughCount,
                verifiedNcaCount = verifiedCount,
                elapsedMs = elapsed,
                message = "Compressed $compressedCount NCA(s) to NSZ (${options.mode.label}, level ${options.clampedLevel}).",
            )
        } catch (e: CancellationException) {
            tmpFile.delete()
            return failResult(NszOperation.COMPRESS, NszContainerType.NSP, NszContainerType.NSZ, inputSize, "Cancelled by user.", onLog)
        } catch (e: Throwable) {
            tmpFile.delete()
            return failResult(NszOperation.COMPRESS, NszContainerType.NSP, NszContainerType.NSZ, inputSize, e.message ?: e.javaClass.simpleName, onLog)
        }
    }

    fun decompressNszToNsp(
        inputChannel: FileChannel,
        outputFile: File,
        options: NszOptions = NszOptions(),
        cancelFlag: AtomicBoolean = AtomicBoolean(false),
        onProgress: (NszProgress) -> Unit = {},
        onLog: (String) -> Unit = {},
    ): NszResult {
        val startMs = System.currentTimeMillis()
        val inputSize = inputChannel.size()
        onLog("START DECOMPRESS NSZ->NSP: inputBytes=$inputSize verify=${options.verifyOutput} out=${outputFile.name}")
        val entries = readPfs0Entries(inputChannel, 0L)
        if (entries.isEmpty()) {
            return failResult(NszOperation.DECOMPRESS, NszContainerType.NSZ, NszContainerType.NSP, inputSize, "Could not parse PFS0 header in NSZ.", onLog)
        }
        onLog("PFS0 parsed: entries=${entries.size}")

        val outNames = entries.map { e ->
            if (e.name.lowercase(Locale.US).endsWith(".ncz")) {
                e.name.dropLast(4) + ".nca"
            } else {
                e.name
            }
        }
        val pfs0Layout = buildPfs0HeaderLayout(outNames)
        val tmpFile = prepareTempFile(outputFile)

        try {
            var decompressedCount = 0
            var passthroughCount = 0
            var verifiedCount = 0
            val writtenRecords = mutableListOf<Triple<String, Long, Long>>()
            val totalBytes = entries.sumOf { it.size }.coerceAtLeast(1L)
            var processedBytes = 0L

            RandomAccessFile(tmpFile, "rw").use { outRaf ->
                outRaf.setLength(0L)
                outRaf.write(ByteArray(pfs0Layout.headerSize))
                val dataBase = pfs0Layout.headerSize.toLong()

                for ((idx, entry) in entries.withIndex()) {
                    checkCancel(cancelFlag)
                    val outName = outNames[idx]
                    val entryStartRel = outRaf.filePointer - dataBase
                    val entryStartAbs = outRaf.filePointer
                    val entryStartMs = System.currentTimeMillis()

                    if (entry.name.lowercase(Locale.US).endsWith(".ncz")) {
                        val sha = if (options.verifyOutput) MessageDigest.getInstance("SHA-256") else null
                        decompressNczToNca(
                            inChannel = inputChannel,
                            entryOffset = entry.absoluteOffset,
                            entrySize = entry.size,
                            outRaf = outRaf,
                            sha256 = sha,
                            cancelFlag = cancelFlag,
                            onInputProgress = { inDelta ->
                                processedBytes += inDelta
                                emitProgress(
                                    onProgress, "Decompressing", outName, idx + 1, entries.size,
                                    processedBytes.coerceAtMost(totalBytes), totalBytes, outRaf.filePointer, startMs,
                                )
                            },
                        )
                        var shaStatus = "skipped"
                        if (sha != null) {
                            val expectedHex = extractNcaHashPrefix(outName)
                            if (expectedHex != null) {
                                val actualHex = NszCrypto.bytesToHex(sha.digest()).take(32)
                                if (!actualHex.equals(expectedHex, ignoreCase = true)) {
                                    throw IOException("SHA-256 mismatch on $outName (expected $expectedHex, got $actualHex).")
                                }
                                verifiedCount++
                                shaStatus = "verified"
                            } else {
                                shaStatus = "non-hash-name"
                            }
                        }
                        val writtenSize = outRaf.filePointer - entryStartAbs
                        val elapsedEntry = (System.currentTimeMillis() - entryStartMs).coerceAtLeast(1L)
                        val mbps = (writtenSize / (1024.0 * 1024.0)) / (elapsedEntry / 1000.0)
                        onLog(
                            String.format(
                                Locale.US,
                                "  [%d/%d] DECOMPRESSED %s -> %s | %d -> %d B | sha256=%s | %.1f MB/s (%dms)",
                                idx + 1, entries.size, entry.name, outName, entry.size, writtenSize, shaStatus, mbps, elapsedEntry,
                            )
                        )
                        writtenRecords.add(Triple(outName, entryStartRel, writtenSize))
                        decompressedCount++
                    } else {
                        copyChannelToRaf(
                            inChannel = inputChannel,
                            srcOffset = entry.absoluteOffset,
                            length = entry.size,
                            outRaf = outRaf,
                            cancelFlag = cancelFlag,
                            onChunk = { delta ->
                                processedBytes += delta
                                emitProgress(
                                    onProgress, "Copying", outName, idx + 1, entries.size,
                                    processedBytes.coerceAtMost(totalBytes), totalBytes, outRaf.filePointer, startMs,
                                )
                            },
                        )
                        val writtenSize = outRaf.filePointer - entryStartAbs
                        onLog("  [${idx + 1}/${entries.size}] PASSTHROUGH $outName ($writtenSize B)")
                        writtenRecords.add(Triple(outName, entryStartRel, writtenSize))
                        passthroughCount++
                    }
                }

                val headerBytes = buildPfs0HeaderBytes(pfs0Layout, writtenRecords)
                outRaf.seek(0L)
                outRaf.write(headerBytes)
                outRaf.fd.sync()
            }

            commitTempFile(tmpFile, outputFile)
            val outSize = outputFile.length()
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            val avgMbps = (outSize / (1024.0 * 1024.0)) / (elapsed / 1000.0)
            onLog(
                String.format(
                    Locale.US,
                    "DONE DECOMPRESS NSZ->NSP: %d -> %d B | decompressed=%d passthrough=%d verified=%d | %.1f MB/s (%.2fs)",
                    inputSize, outSize, decompressedCount, passthroughCount, verifiedCount, avgMbps, elapsed / 1000.0,
                )
            )
            return NszResult(
                success = true,
                operation = NszOperation.DECOMPRESS,
                inputFormat = NszContainerType.NSZ,
                outputFormat = NszContainerType.NSP,
                outputPath = outputFile.absolutePath,
                inputBytes = inputSize,
                outputBytes = outSize,
                compressedNcaCount = decompressedCount,
                passthroughEntryCount = passthroughCount,
                verifiedNcaCount = verifiedCount,
                elapsedMs = elapsed,
                message = "Decompressed $decompressedCount NCZ(s) back to NSP.",
            )
        } catch (e: CancellationException) {
            tmpFile.delete()
            return failResult(NszOperation.DECOMPRESS, NszContainerType.NSZ, NszContainerType.NSP, inputSize, "Cancelled by user.", onLog)
        } catch (e: Throwable) {
            tmpFile.delete()
            return failResult(NszOperation.DECOMPRESS, NszContainerType.NSZ, NszContainerType.NSP, inputSize, e.message ?: e.javaClass.simpleName, onLog)
        }
    }

    fun compressXciToXcz(
        inputChannel: FileChannel,
        outputFile: File,
        keys: Map<String, ByteArray>,
        options: NszOptions = NszOptions(),
        cancelFlag: AtomicBoolean = AtomicBoolean(false),
        onProgress: (NszProgress) -> Unit = {},
        onLog: (String) -> Unit = {},
    ): NszResult {
        val headerKey = keys["header_key"]
            ?: return failResult(NszOperation.COMPRESS, NszContainerType.XCI, NszContainerType.XCZ, inputChannel.size(), "Missing header_key in prod.keys. Import prod.keys first to compress games.", onLog)
        return transformXciContainer(
            inputChannel = inputChannel,
            outputFile = outputFile,
            compress = true,
            headerKey = headerKey,
            keys = keys,
            options = options,
            cancelFlag = cancelFlag,
            onProgress = onProgress,
            onLog = onLog,
        )
    }

    fun decompressXczToXci(
        inputChannel: FileChannel,
        outputFile: File,
        options: NszOptions = NszOptions(),
        cancelFlag: AtomicBoolean = AtomicBoolean(false),
        onProgress: (NszProgress) -> Unit = {},
        onLog: (String) -> Unit = {},
    ): NszResult {
        return transformXciContainer(
            inputChannel = inputChannel,
            outputFile = outputFile,
            compress = false,
            headerKey = null,
            keys = emptyMap(),
            options = options,
            cancelFlag = cancelFlag,
            onProgress = onProgress,
            onLog = onLog,
        )
    }

    private fun transformXciContainer(
        inputChannel: FileChannel,
        outputFile: File,
        compress: Boolean,
        headerKey: ByteArray?,
        keys: Map<String, ByteArray>,
        options: NszOptions,
        cancelFlag: AtomicBoolean,
        onProgress: (NszProgress) -> Unit,
        onLog: (String) -> Unit,
    ): NszResult {
        val op = if (compress) NszOperation.COMPRESS else NszOperation.DECOMPRESS
        val inFmt = if (compress) NszContainerType.XCI else NszContainerType.XCZ
        val outFmt = if (compress) NszContainerType.XCZ else NszContainerType.XCI
        val startMs = System.currentTimeMillis()
        val inputSize = inputChannel.size()
        onLog("START ${op.name} ${inFmt.label}->${outFmt.label}: inputBytes=$inputSize mode=${options.mode.name} zstdLevel=${options.clampedLevel} verify=${options.verifyOutput} out=${outputFile.name}")

        val xciHeader = NszCrypto.readBytesAt(inputChannel, 0L, 0x200)
            ?: return failResult(op, inFmt, outFmt, inputSize, "File too small to be a valid XCI/XCZ.", onLog)
        if (String(xciHeader, 0x100, 4, Charsets.US_ASCII) != "HEAD") {
            return failResult(op, inFmt, outFmt, inputSize, "Invalid XCI/XCZ magic (expected HEAD at 0x100).", onLog)
        }
        val rootHfs0Offset = ByteBuffer.wrap(xciHeader).order(ByteOrder.LITTLE_ENDIAN).getLong(0x130)
        val rootHfs0 = readHfs0(inputChannel, rootHfs0Offset)
            ?: return failResult(op, inFmt, outFmt, inputSize, "Could not parse root HFS0 partition table.", onLog)
        val securePart = rootHfs0.entries.firstOrNull { it.name.equals("secure", ignoreCase = true) }
            ?: return failResult(op, inFmt, outFmt, inputSize, "XCI/XCZ is missing the 'secure' partition.", onLog)
        val secureHfs0 = readHfs0(inputChannel, securePart.absoluteOffset)
            ?: return failResult(op, inFmt, outFmt, inputSize, "Could not parse 'secure' HFS0 partition.", onLog)
        onLog("XCI HFS0 parsed: rootPartitions=${rootHfs0.entries.map { it.name }} secureEntries=${secureHfs0.entries.size}")

        val tickets = if (compress) parseTickets(inputChannel, secureHfs0.entries) else emptyMap()
        val securePlans = if (compress) {
            secureHfs0.entries.map { e -> planNcaCompression(inputChannel, e, headerKey!!, tickets, keys) }
        } else {
            secureHfs0.entries.map { e ->
                val outName = if (e.name.lowercase(Locale.US).endsWith(".ncz")) e.name.dropLast(4) + ".nca" else e.name
                NcaCompressionPlan(entry = e, outputName = outName, sections = null)
            }
        }

        val rootNames = rootHfs0.entries.map { it.name }
        val rootLayout = buildHfs0HeaderLayout(rootNames)
        val secureOutNames = securePlans.map { it.outputName }
        val secureLayout = buildHfs0HeaderLayout(secureOutNames)

        val totalBytes = rootHfs0.entries.sumOf { p ->
            if (p.name.equals("secure", ignoreCase = true)) secureHfs0.entries.sumOf { it.size } else p.size
        }.coerceAtLeast(1L)

        val tmpFile = prepareTempFile(outputFile)
        try {
            var transformedCount = 0
            var passthroughCount = 0
            var verifiedCount = 0
            var processedBytes = 0L

            RandomAccessFile(tmpFile, "rw").use { outRaf ->
                outRaf.setLength(0L)
                // Copy pre-root XCI header & padding verbatim (0 .. rootHfs0Offset)
                copyChannelToRaf(inputChannel, 0L, rootHfs0Offset, outRaf, cancelFlag) {}

                val rootHeaderPos = outRaf.filePointer
                outRaf.write(ByteArray(rootLayout.headerSize))
                val rootDataBase = outRaf.filePointer

                val rootRecords = mutableListOf<Hfs0WriteRecord>()
                for (part in rootHfs0.entries) {
                    checkCancel(cancelFlag)
                    val partRelOff = outRaf.filePointer - rootDataBase
                    val partStartAbs = outRaf.filePointer

                    if (!part.name.equals("secure", ignoreCase = true)) {
                        copyChannelToRaf(
                            inChannel = inputChannel,
                            srcOffset = part.absoluteOffset,
                            length = part.size,
                            outRaf = outRaf,
                            cancelFlag = cancelFlag,
                            onChunk = { delta ->
                                processedBytes += delta
                                emitProgress(
                                    onProgress, "Copying ${part.name}", part.name, 0, securePlans.size,
                                    processedBytes.coerceAtMost(totalBytes), totalBytes, outRaf.filePointer, startMs,
                                )
                            },
                        )
                        val partWrittenSize = outRaf.filePointer - partStartAbs
                        val hashLen = part.hashSize.coerceIn(0, partWrittenSize.toInt().coerceAtMost(0x20000))
                        val partHash = sha256Range(outRaf.channel, partStartAbs, hashLen)
                        rootRecords.add(Hfs0WriteRecord(part.name, partRelOff, partWrittenSize, hashLen, partHash))
                    } else {
                        // Rebuild secure HFS0 partition
                        val secureHeaderPos = outRaf.filePointer
                        outRaf.write(ByteArray(secureLayout.headerSize))
                        val secureDataBase = outRaf.filePointer
                        val secureRecords = mutableListOf<Hfs0WriteRecord>()

                        for ((idx, item) in securePlans.withIndex()) {
                            checkCancel(cancelFlag)
                            val entry = item.entry
                            val entryRelOff = outRaf.filePointer - secureDataBase
                            val entryStartAbs = outRaf.filePointer

                            if (compress && item.sections != null) {
                                val origDigest = MessageDigest.getInstance("SHA-256")
                                compressNcaToNcz(
                                    inChannel = inputChannel,
                                    entry = entry,
                                    sections = item.sections,
                                    outRaf = outRaf,
                                    options = options,
                                    cancelFlag = cancelFlag,
                                    origDigest = origDigest,
                                    onChunk = { delta ->
                                        processedBytes += delta
                                        emitProgress(
                                            onProgress, "Compressing", entry.name, idx + 1, securePlans.size,
                                            processedBytes.coerceAtMost(totalBytes), totalBytes, outRaf.filePointer, startMs,
                                        )
                                    },
                                )
                                val writtenSize = outRaf.filePointer - entryStartAbs
                                if (options.verifyOutput) {
                                    emitProgress(
                                        onProgress, "Verifying", item.outputName, idx + 1, securePlans.size,
                                        processedBytes.coerceAtMost(totalBytes), totalBytes, outRaf.filePointer, startMs,
                                    )
                                    val expectedSha = origDigest.digest()
                                    if (!verifyCompressedNczAgainstSha256(outRaf.channel, entryStartAbs, writtenSize, expectedSha, cancelFlag)) {
                                        throw IOException("Verification failed for ${entry.name}.")
                                    }
                                    verifiedCount++
                                }
                                val hLen = minOf(0x200L, writtenSize).toInt()
                                val hSha = sha256Range(outRaf.channel, entryStartAbs, hLen)
                                secureRecords.add(Hfs0WriteRecord(item.outputName, entryRelOff, writtenSize, hLen, hSha))
                                transformedCount++
                            } else if (!compress && entry.name.lowercase(Locale.US).endsWith(".ncz")) {
                                val sha = if (options.verifyOutput) MessageDigest.getInstance("SHA-256") else null
                                decompressNczToNca(
                                    inChannel = inputChannel,
                                    entryOffset = entry.absoluteOffset,
                                    entrySize = entry.size,
                                    outRaf = outRaf,
                                    sha256 = sha,
                                    cancelFlag = cancelFlag,
                                    onInputProgress = { delta ->
                                        processedBytes += delta
                                        emitProgress(
                                            onProgress, "Decompressing", item.outputName, idx + 1, securePlans.size,
                                            processedBytes.coerceAtMost(totalBytes), totalBytes, outRaf.filePointer, startMs,
                                        )
                                    },
                                )
                                if (sha != null) {
                                    val expectedHex = extractNcaHashPrefix(item.outputName)
                                    if (expectedHex != null) {
                                        val actualHex = NszCrypto.bytesToHex(sha.digest()).take(32)
                                        if (!actualHex.equals(expectedHex, ignoreCase = true)) {
                                            throw IOException("SHA-256 mismatch on ${item.outputName}.")
                                        }
                                        verifiedCount++
                                    }
                                }
                                val writtenSize = outRaf.filePointer - entryStartAbs
                                val hLen = minOf(0x200L, writtenSize).toInt()
                                val hSha = sha256Range(outRaf.channel, entryStartAbs, hLen)
                                secureRecords.add(Hfs0WriteRecord(item.outputName, entryRelOff, writtenSize, hLen, hSha))
                                transformedCount++
                            } else {
                                copyChannelToRaf(
                                    inChannel = inputChannel,
                                    srcOffset = entry.absoluteOffset,
                                    length = entry.size,
                                    outRaf = outRaf,
                                    cancelFlag = cancelFlag,
                                    onChunk = { delta ->
                                        processedBytes += delta
                                        emitProgress(
                                            onProgress, "Copying", item.outputName, idx + 1, securePlans.size,
                                            processedBytes.coerceAtMost(totalBytes), totalBytes, outRaf.filePointer, startMs,
                                        )
                                    },
                                )
                                val writtenSize = outRaf.filePointer - entryStartAbs
                                val hLen = minOf(0x200L, writtenSize).toInt()
                                val hSha = sha256Range(outRaf.channel, entryStartAbs, hLen)
                                secureRecords.add(Hfs0WriteRecord(item.outputName, entryRelOff, writtenSize, hLen, hSha))
                                passthroughCount++
                            }
                        }

                        val secureEndPos = outRaf.filePointer
                        val secureHeaderBytes = buildHfs0HeaderBytes(secureLayout, secureRecords)
                        outRaf.seek(secureHeaderPos)
                        outRaf.write(secureHeaderBytes)
                        outRaf.seek(secureEndPos)

                        val secureTotalSize = secureEndPos - partStartAbs
                        val secureHeaderHash = MessageDigest.getInstance("SHA-256").digest(secureHeaderBytes)
                        rootRecords.add(
                            Hfs0WriteRecord(
                                name = part.name,
                                relOffset = partRelOff,
                                size = secureTotalSize,
                                hashSize = secureHeaderBytes.size,
                                sha256 = secureHeaderHash,
                            )
                        )
                    }
                }

                // Patch Root HFS0 header and XCI root HFS0 hash/size
                val rootHeaderBytes = buildHfs0HeaderBytes(rootLayout, rootRecords)
                outRaf.seek(rootHeaderPos)
                outRaf.write(rootHeaderBytes)

                val rootHeaderHash = MessageDigest.getInstance("SHA-256").digest(rootHeaderBytes)
                val sizeBuf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(rootHeaderBytes.size.toLong()).array()
                outRaf.seek(0x138L)
                outRaf.write(sizeBuf)
                outRaf.seek(0x140L)
                outRaf.write(rootHeaderHash)
                outRaf.fd.sync()
            }

            commitTempFile(tmpFile, outputFile)
            val outSize = outputFile.length()
            val elapsed = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            val throughputBasis = if (compress) inputSize else outSize
            val avgMbps = (throughputBasis / (1024.0 * 1024.0)) / (elapsed / 1000.0)
            val savedPct = if (inputSize > 0L) ((inputSize - outSize).toDouble() / inputSize.toDouble() * 100.0) else 0.0
            onLog(
                String.format(
                    Locale.US,
                    "DONE %s %s->%s: %d -> %d B (delta %.1f%%) | transformed=%d passthrough=%d verified=%d | %.1f MB/s (%.2fs)",
                    op.name, inFmt.label, outFmt.label, inputSize, outSize, savedPct, transformedCount, passthroughCount, verifiedCount, avgMbps, elapsed / 1000.0,
                )
            )
            val msg = if (compress) {
                "Compressed $transformedCount NCA(s) to XCZ (${options.mode.label}, level ${options.clampedLevel})."
            } else {
                "Decompressed $transformedCount NCZ(s) back to XCI."
            }
            return NszResult(
                success = true,
                operation = op,
                inputFormat = inFmt,
                outputFormat = outFmt,
                outputPath = outputFile.absolutePath,
                inputBytes = inputSize,
                outputBytes = outSize,
                compressedNcaCount = transformedCount,
                passthroughEntryCount = passthroughCount,
                verifiedNcaCount = verifiedCount,
                elapsedMs = elapsed,
                message = msg,
            )
        } catch (e: CancellationException) {
            tmpFile.delete()
            return failResult(op, inFmt, outFmt, inputSize, "Cancelled by user.", onLog)
        } catch (e: Throwable) {
            tmpFile.delete()
            return failResult(op, inFmt, outFmt, inputSize, e.message ?: e.javaClass.simpleName, onLog)
        }
    }

    // -------------------------------------------------------------------------
    // NCA -> NCZ compression & NCZ -> NCA decompression
    // -------------------------------------------------------------------------

    private data class NcaCompressionPlan(
        val entry: ContainerEntry,
        val outputName: String,
        val sections: List<NczSection>?,
        val skipReason: String = "non-nca",
    )

    private fun planNcaCompression(
        channel: FileChannel,
        entry: ContainerEntry,
        headerKey: ByteArray,
        tickets: Map<String, NszCrypto.RawTicket>,
        keys: Map<String, ByteArray>,
    ): NcaCompressionPlan {
        val lower = entry.name.lowercase(Locale.US)
        if (!lower.endsWith(".nca")) {
            return NcaCompressionPlan(entry, entry.name, null, "non-nca")
        }
        if (lower.endsWith(".cnmt.nca")) {
            return NcaCompressionPlan(entry, entry.name, null, "cnmt-metadata")
        }
        if (entry.size <= NszCrypto.NCA_HEADER_SIZE.toLong()) {
            return NcaCompressionPlan(entry, entry.name, null, "small-nca")
        }
        val encHdr = NszCrypto.readBytesAt(channel, entry.absoluteOffset, NszCrypto.NCA_ENCRYPTED_HEADER_READ_SIZE)
            ?: return NcaCompressionPlan(entry, entry.name, null, "header-read-failed")
        val decHdr = NszCrypto.decryptNcaHeaderXts(encHdr, headerKey)
            ?: return NcaCompressionPlan(entry, entry.name, null, "header-xts-failed")
        val magic = String(decHdr, 0x200, 4, Charsets.US_ASCII)
        if (magic != "NCA3" && magic != "NCA2") {
            return NcaCompressionPlan(entry, entry.name, null, "non-nca-magic")
        }
        val rawSections = NszCrypto.parseNcaSections(decHdr)
        val hasCompressibleCtr = rawSections.any {
            it.cryptoType == 3 && !it.hasSparse && !it.hasCompression && it.mediaEndOffset > NszCrypto.NCA_HEADER_SIZE.toLong()
        }
        if (!hasCompressibleCtr) {
            return NcaCompressionPlan(entry, entry.name, null, "no-ctr-section")
        }
        val bodyKey = NszCrypto.resolveBodyKeyForNca(channel, entry.absoluteOffset, decHdr, rawSections, tickets, keys)
            ?: return NcaCompressionPlan(entry, entry.name, null, "missing-body-key")

        val nczSections = buildContiguousNczSections(entry.size, rawSections, bodyKey)
        if (nczSections.isEmpty()) {
            return NcaCompressionPlan(entry, entry.name, null, "empty-sections")
        }
        val nczName = entry.name.dropLast(4) + ".ncz"
        return NcaCompressionPlan(entry, nczName, nczSections, "ok")
    }

    internal fun buildContiguousNczSections(
        ncaSize: Long,
        rawSections: List<NszCrypto.NcaSectionInfo>,
        bodyKey: ByteArray,
    ): List<NczSection> {
        val zeros = ByteArray(16)
        val out = mutableListOf<NczSection>()
        var cursor = NszCrypto.NCA_HEADER_SIZE.toLong()

        for (sec in rawSections.sortedBy { it.mediaStartOffset }) {
            val secStart = maxOf(cursor, sec.mediaStartOffset)
            val secEnd = minOf(ncaSize, sec.mediaEndOffset)
            if (secEnd <= secStart) continue

            if (secStart > cursor) {
                out.add(NczSection(cursor, secStart - cursor, 1L, zeros, zeros))
            }

            if (sec.cryptoType == 3 && !sec.hasSparse && !sec.hasCompression) {
                out.add(
                    NczSection(
                        offset = secStart,
                        size = secEnd - secStart,
                        cryptoType = 3L,
                        cryptoKey = bodyKey.copyOf(16),
                        cryptoCounter = NszCrypto.sectionCtrToNczCounter16(sec.sectionCtrRaw8),
                    )
                )
            } else {
                // Non-CTR (BKTR, sparse, compressed, or unencrypted): store verbatim with cryptoType=1 for 100% lossless round-trip
                out.add(NczSection(secStart, secEnd - secStart, 1L, zeros, zeros))
            }
            cursor = secEnd
        }

        if (cursor < ncaSize) {
            out.add(NczSection(cursor, ncaSize - cursor, 1L, zeros, zeros))
        }
        return out
    }

    private fun compressNcaToNcz(
        inChannel: FileChannel,
        entry: ContainerEntry,
        sections: List<NczSection>,
        outRaf: RandomAccessFile,
        options: NszOptions,
        cancelFlag: AtomicBoolean,
        origDigest: MessageDigest,
        onChunk: (Long) -> Unit,
    ) {
        // 1. Copy first 0x4000 bytes (encrypted NCA header) verbatim
        val headerRaw = NszCrypto.readBytesAt(inChannel, entry.absoluteOffset, NszCrypto.NCA_HEADER_SIZE)
            ?: throw IOException("Truncated NCA header in ${entry.name}")
        origDigest.update(headerRaw)
        outRaf.write(headerRaw)
        onChunk(headerRaw.size.toLong())

        // 2. Write NCZSECTN header
        writeNczSectionHeader(outRaf, sections)

        // 3. Compress payload (Solid or NCZBLOCK)
        val decompressedSize = entry.size - NszCrypto.NCA_HEADER_SIZE.toLong()
        if (options.mode == NszCompressionMode.SOLID) {
            val nonClosingOut = NonClosingRafOutputStream(outRaf)
            ZstdOutputStream(nonClosingOut, options.clampedLevel).use { zstdOut ->
                val buf = ByteArray(IO_BUFFER_SIZE)
                for (sec in sections) {
                    val keySpec = if (sec.cryptoType == 3L) SecretKeySpec(sec.cryptoKey, "AES") else null
                    var remaining = sec.size
                    var ncaPos = sec.offset
                    while (remaining > 0L) {
                        checkCancel(cancelFlag)
                        val toRead = minOf(remaining, buf.size.toLong()).toInt()
                        readFully(inChannel, entry.absoluteOffset + ncaPos, buf, 0, toRead)
                        origDigest.update(buf, 0, toRead)
                        if (keySpec != null) {
                            NszCrypto.aesCtrTransformInPlace(buf, 0, toRead, keySpec, sec.cryptoCounter, ncaPos)
                        }
                        zstdOut.write(buf, 0, toRead)
                        ncaPos += toRead
                        remaining -= toRead
                        onChunk(toRead.toLong())
                    }
                }
            }
        } else {
            // NCZBLOCK v2 (random-access independent zstd blocks)
            val blockExp = options.clampedBlockExponent
            val blockSize = 1 shl blockExp
            val numBlocks = ((decompressedSize + blockSize - 1L) / blockSize).toInt()
            val blockHeaderPos = outRaf.filePointer
            val placeholderHeader = ByteBuffer.allocate(24 + numBlocks * 4).order(ByteOrder.LITTLE_ENDIAN)
            placeholderHeader.put(NCZBLOCK_MAGIC.toByteArray(Charsets.US_ASCII))
            placeholderHeader.put(2.toByte()) // version
            placeholderHeader.put(1.toByte()) // type = zstd
            placeholderHeader.put(0.toByte()) // unused
            placeholderHeader.put(blockExp.toByte())
            placeholderHeader.putInt(numBlocks)
            placeholderHeader.putLong(decompressedSize)
            outRaf.write(placeholderHeader.array())

            val reader = SectionDecryptingReader(inChannel, entry.absoluteOffset, sections, origDigest)
            val rawBlock = ByteArray(blockSize)
            val compBuf = ByteArray(Zstd.compressBound(blockSize.toLong()).toInt() + 128)
            val compressedSizes = IntArray(numBlocks)

            for (b in 0 until numBlocks) {
                checkCancel(cancelFlag)
                val expectedRaw = minOf(blockSize.toLong(), decompressedSize - b.toLong() * blockSize.toLong()).toInt()
                reader.readDecrypted(rawBlock, 0, expectedRaw)
                onChunk(expectedRaw.toLong())

                val compLen = Zstd.compressByteArray(
                    compBuf, 0, compBuf.size,
                    rawBlock, 0, expectedRaw,
                    options.clampedLevel,
                )
                if (!Zstd.isError(compLen) && compLen > 0L && compLen < expectedRaw.toLong()) {
                    val cInt = compLen.toInt()
                    outRaf.write(compBuf, 0, cInt)
                    compressedSizes[b] = cInt
                } else {
                    // Incompressible block -> store raw plain block (standard NCZBLOCK rule)
                    outRaf.write(rawBlock, 0, expectedRaw)
                    compressedSizes[b] = expectedRaw
                }
            }

            val endPos = outRaf.filePointer
            val sizesBuf = ByteBuffer.allocate(numBlocks * 4).order(ByteOrder.LITTLE_ENDIAN)
            for (s in compressedSizes) sizesBuf.putInt(s)
            outRaf.seek(blockHeaderPos + 24L)
            outRaf.write(sizesBuf.array())
            outRaf.seek(endPos)
        }
    }

    private class SectionDecryptingReader(
        private val channel: FileChannel,
        private val ncaAbsOffset: Long,
        private val sections: List<NczSection>,
        private val origDigest: MessageDigest,
    ) {
        private var secIndex = 0
        private var secConsumed = 0L
        private var cachedKeySpec: SecretKeySpec? = null
        private var cachedKeySecIndex = -1

        fun readDecrypted(dst: ByteArray, dstOff: Int, length: Int) {
            var remaining = length
            var outPos = dstOff
            while (remaining > 0) {
                if (secIndex >= sections.size) throw IOException("Unexpected EOF while reading NCA sections")
                val sec = sections[secIndex]
                val avail = sec.size - secConsumed
                if (avail <= 0L) {
                    secIndex++
                    secConsumed = 0L
                    continue
                }
                val chunk = minOf(remaining.toLong(), avail).toInt()
                val ncaPos = sec.offset + secConsumed
                readFully(channel, ncaAbsOffset + ncaPos, dst, outPos, chunk)
                origDigest.update(dst, outPos, chunk)
                if (sec.cryptoType == 3L) {
                    if (cachedKeySecIndex != secIndex) {
                        cachedKeySpec = SecretKeySpec(sec.cryptoKey, "AES")
                        cachedKeySecIndex = secIndex
                    }
                    NszCrypto.aesCtrTransformInPlace(dst, outPos, chunk, cachedKeySpec!!, sec.cryptoCounter, ncaPos)
                }
                secConsumed += chunk
                outPos += chunk
                remaining -= chunk
            }
        }
    }

    private fun decompressNczToNca(
        inChannel: FileChannel,
        entryOffset: Long,
        entrySize: Long,
        outRaf: RandomAccessFile?,
        sha256: MessageDigest?,
        cancelFlag: AtomicBoolean,
        onInputProgress: (Long) -> Unit,
    ) {
        if (entrySize < NszCrypto.NCA_HEADER_SIZE + 16L) {
            throw IOException("NCZ entry is too small ($entrySize bytes).")
        }
        val headerRaw = NszCrypto.readBytesAt(inChannel, entryOffset, NszCrypto.NCA_HEADER_SIZE)
            ?: throw IOException("Failed to read NCZ NCA header.")
        outRaf?.write(headerRaw)
        sha256?.update(headerRaw)
        onInputProgress(headerRaw.size.toLong())

        var cursor = entryOffset + NszCrypto.NCA_HEADER_SIZE.toLong()
        val entryEnd = entryOffset + entrySize

        // Read NCZSECTN
        val sectHdr = NszCrypto.readBytesAt(inChannel, cursor, 16)
            ?: throw IOException("Truncated NCZSECTN header.")
        if (String(sectHdr, 0, 8, Charsets.US_ASCII) != NCZSECTN_MAGIC) {
            throw IOException("Missing NCZSECTN magic in NCZ.")
        }
        val sectionCount = ByteBuffer.wrap(sectHdr).order(ByteOrder.LITTLE_ENDIAN).getLong(8).toInt()
        if (sectionCount <= 0 || sectionCount > 65536) {
            throw IOException("Invalid NCZ section count: $sectionCount")
        }
        cursor += 16L
        val sectTableBytes = NszCrypto.readBytesAt(inChannel, cursor, sectionCount * 64)
            ?: throw IOException("Truncated NCZ section table.")
        cursor += sectionCount * 64L

        val sections = ArrayList<NczSection>(sectionCount)
        val sb = ByteBuffer.wrap(sectTableBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until sectionCount) {
            val base = i * 64
            val off = sb.getLong(base)
            val sz = sb.getLong(base + 8)
            val cType = sb.getLong(base + 16)
            val key = sectTableBytes.copyOfRange(base + 32, base + 48)
            val ctr = sectTableBytes.copyOfRange(base + 48, base + 64)
            sections.add(NczSection(off, sz, cType, key, ctr))
        }

        val reencWriter = SectionReencryptingSink(sections, outRaf, sha256)

        // Peek for optional NCZBLOCK header
        val peek8 = if (cursor + 8L <= entryEnd) NszCrypto.readBytesAt(inChannel, cursor, 8) else null
        if (peek8 != null && String(peek8, Charsets.US_ASCII) == NCZBLOCK_MAGIC) {
            val blkFixed = NszCrypto.readBytesAt(inChannel, cursor, 24)
                ?: throw IOException("Truncated NCZBLOCK header.")
            val bb = ByteBuffer.wrap(blkFixed).order(ByteOrder.LITTLE_ENDIAN)
            val version = blkFixed[8].toInt() and 0xFF
            val type = blkFixed[9].toInt() and 0xFF
            val unused = blkFixed[10].toInt() and 0xFF
            val exp = blkFixed[11].toInt() and 0xFF
            val numBlocks = bb.getInt(12)
            val decSize = bb.getLong(16)
            if (exp !in 14..30 || numBlocks <= 0) {
                throw IOException("Invalid NCZBLOCK parameters (exp=$exp, blocks=$numBlocks).")
            }
            cursor += 24L
            val sizesRaw = NszCrypto.readBytesAt(inChannel, cursor, numBlocks * 4)
                ?: throw IOException("Truncated NCZBLOCK size list.")
            cursor += numBlocks * 4L
            val sbb = ByteBuffer.wrap(sizesRaw).order(ByteOrder.LITTLE_ENDIAN)
            val sizes = IntArray(numBlocks) { sbb.getInt(it * 4) }
            val blockHeader = NczBlockHeader(version, type, unused, exp, numBlocks, decSize, sizes)

            val blockSize = blockHeader.blockSize
            val decBuf = ByteArray(blockSize)
            var compBuf = ByteArray(blockSize)
            var remainingDec = decSize
            var dataCursor = cursor

            for (b in 0 until numBlocks) {
                checkCancel(cancelFlag)
                val expectedRaw = minOf(blockSize.toLong(), remainingDec).toInt()
                val compLen = sizes[b]
                if (compLen <= 0 || compLen > expectedRaw) {
                    throw IOException("Invalid NCZBLOCK[$b] size $compLen > $expectedRaw.")
                }
                if (compLen == expectedRaw) {
                    readFully(inChannel, dataCursor, decBuf, 0, expectedRaw)
                    reencWriter.writeDecrypted(decBuf, 0, expectedRaw)
                } else {
                    if (compBuf.size < compLen) compBuf = ByteArray(compLen)
                    readFully(inChannel, dataCursor, compBuf, 0, compLen)
                    val outLen = Zstd.decompressByteArray(decBuf, 0, expectedRaw, compBuf, 0, compLen)
                    if (Zstd.isError(outLen) || outLen.toInt() != expectedRaw) {
                        throw IOException("Zstd block[$b] decompression failed: ${Zstd.getErrorName(outLen)}")
                    }
                    reencWriter.writeDecrypted(decBuf, 0, expectedRaw)
                }
                dataCursor += compLen
                remainingDec -= expectedRaw
                onInputProgress(compLen.toLong())
            }
        } else {
            // Solid zstd stream
            val boundedIn = BoundedChannelInputStream(inChannel, cursor, entryEnd - cursor, onInputProgress)
            ZstdInputStream(boundedIn).use { zstdIn ->
                val buf = ByteArray(IO_BUFFER_SIZE)
                while (true) {
                    checkCancel(cancelFlag)
                    val n = zstdIn.read(buf)
                    if (n <= 0) break
                    reencWriter.writeDecrypted(buf, 0, n)
                }
            }
        }
    }

    private class SectionReencryptingSink(
        private val sections: List<NczSection>,
        private val outRaf: RandomAccessFile?,
        private val sha256: MessageDigest?,
    ) {
        private var ncaPos = NszCrypto.NCA_HEADER_SIZE.toLong()
        private var secIndex = 0
        private var cachedKeySpec: SecretKeySpec? = null
        private var cachedKeySecIndex = -1

        fun writeDecrypted(buf: ByteArray, offset: Int, length: Int) {
            var pos = offset
            var remaining = length
            while (remaining > 0) {
                while (secIndex < sections.size && ncaPos >= sections[secIndex].offset + sections[secIndex].size) {
                    secIndex++
                }
                val sec = sections.getOrNull(secIndex)
                val chunk = if (sec == null) {
                    remaining
                } else if (ncaPos < sec.offset) {
                    minOf(remaining.toLong(), sec.offset - ncaPos).toInt()
                } else {
                    val avail = (sec.offset + sec.size) - ncaPos
                    minOf(remaining.toLong(), avail).toInt()
                }

                if (sec != null && ncaPos >= sec.offset && sec.cryptoType == 3L) {
                    if (cachedKeySecIndex != secIndex) {
                        cachedKeySpec = SecretKeySpec(sec.cryptoKey, "AES")
                        cachedKeySecIndex = secIndex
                    }
                    NszCrypto.aesCtrTransformInPlace(buf, pos, chunk, cachedKeySpec!!, sec.cryptoCounter, ncaPos)
                }

                outRaf?.write(buf, pos, chunk)
                sha256?.update(buf, pos, chunk)
                ncaPos += chunk
                pos += chunk
                remaining -= chunk
            }
        }
    }

    private fun verifyCompressedNczAgainstSha256(
        channel: FileChannel,
        entryOffset: Long,
        entrySize: Long,
        expectedSha256: ByteArray,
        cancelFlag: AtomicBoolean,
    ): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        decompressNczToNca(
            inChannel = channel,
            entryOffset = entryOffset,
            entrySize = entrySize,
            outRaf = null,
            sha256 = digest,
            cancelFlag = cancelFlag,
            onInputProgress = {},
        )
        return digest.digest().contentEquals(expectedSha256)
    }

    private fun writeNczSectionHeader(outRaf: RandomAccessFile, sections: List<NczSection>) {
        val buf = ByteBuffer.allocate(16 + sections.size * 64).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(NCZSECTN_MAGIC.toByteArray(Charsets.US_ASCII))
        buf.putLong(sections.size.toLong())
        for (sec in sections) {
            buf.putLong(sec.offset)
            buf.putLong(sec.size)
            buf.putLong(sec.cryptoType)
            buf.putLong(0L) // padding
            buf.put(sec.cryptoKey, 0, 16)
            buf.put(sec.cryptoCounter, 0, 16)
        }
        outRaf.write(buf.array())
    }

    // -------------------------------------------------------------------------
    // PFS0 / HFS0 parsing & writing helpers
    // -------------------------------------------------------------------------

    internal fun readPfs0Entries(channel: FileChannel, baseOffset: Long): List<ContainerEntry> {
        val hdr = NszCrypto.readBytesAt(channel, baseOffset, 16) ?: return emptyList()
        if (String(hdr, 0, 4, Charsets.US_ASCII) != "PFS0") return emptyList()
        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        val count = bb.getInt(4)
        val strSize = bb.getInt(8)
        if (count <= 0 || count > 8192 || strSize < 0 || strSize > 4 * 1024 * 1024) return emptyList()

        val tableSize = count * 0x18 + strSize
        val table = NszCrypto.readBytesAt(channel, baseOffset + 16L, tableSize) ?: return emptyList()
        val tb = ByteBuffer.wrap(table).order(ByteOrder.LITTLE_ENDIAN)
        val dataBase = baseOffset + 16L + tableSize
        val strBase = count * 0x18

        return List(count) { i ->
            val eOff = i * 0x18
            val relOff = tb.getLong(eOff)
            val size = tb.getLong(eOff + 8)
            val nameOff = tb.getInt(eOff + 16)
            val name = readCString(table, strBase + nameOff, table.size - (strBase + nameOff))
            ContainerEntry(name = name, absoluteOffset = dataBase + relOff, size = size)
        }
    }

    internal fun readHfs0(channel: FileChannel, baseOffset: Long): Hfs0HeaderInfo? {
        val hdr = NszCrypto.readBytesAt(channel, baseOffset, 16) ?: return null
        if (String(hdr, 0, 4, Charsets.US_ASCII) != "HFS0") return null
        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        val count = bb.getInt(4)
        val strSize = bb.getInt(8)
        if (count <= 0 || count > 8192 || strSize < 0 || strSize > 4 * 1024 * 1024) return null

        val tableSize = count * 0x40 + strSize
        val table = NszCrypto.readBytesAt(channel, baseOffset + 16L, tableSize) ?: return null
        val tb = ByteBuffer.wrap(table).order(ByteOrder.LITTLE_ENDIAN)
        val headerSize = 16 + tableSize
        val dataBase = baseOffset + headerSize.toLong()
        val strBase = count * 0x40

        val entries = List(count) { i ->
            val eOff = i * 0x40
            val relOff = tb.getLong(eOff)
            val size = tb.getLong(eOff + 8)
            val nameOff = tb.getInt(eOff + 16)
            val hashSize = tb.getInt(eOff + 20)
            val sha = table.copyOfRange(eOff + 32, eOff + 64)
            val name = readCString(table, strBase + nameOff, table.size - (strBase + nameOff))
            ContainerEntry(
                name = name,
                absoluteOffset = dataBase + relOff,
                size = size,
                hashSize = hashSize,
                sha256 = sha,
            )
        }
        return Hfs0HeaderInfo(headerSize = headerSize, entries = entries)
    }

    private data class HeaderLayout(
        val headerSize: Int,
        val stringTable: ByteArray,
        val nameOffsets: IntArray,
    )

    private fun buildPfs0HeaderLayout(names: List<String>): HeaderLayout {
        val baos = ByteArrayOutputStream()
        val offsets = IntArray(names.size)
        for ((i, name) in names.withIndex()) {
            offsets[i] = baos.size()
            baos.write(name.toByteArray(Charsets.UTF_8))
            baos.write(0)
        }
        val rawHeader = 16 + names.size * 24 + baos.size()
        val alignedHeader = (rawHeader + 0x1F) and 0x1F.inv()
        val pad = alignedHeader - rawHeader
        repeat(pad) { baos.write(0) }
        return HeaderLayout(alignedHeader, baos.toByteArray(), offsets)
    }

    private fun buildPfs0HeaderBytes(
        layout: HeaderLayout,
        records: List<Triple<String, Long, Long>>,
    ): ByteArray {
        val bb = ByteBuffer.allocate(layout.headerSize).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("PFS0".toByteArray(Charsets.US_ASCII))
        bb.putInt(records.size)
        bb.putInt(layout.stringTable.size)
        bb.putInt(0)
        for ((i, rec) in records.withIndex()) {
            bb.putLong(rec.second) // relOffset
            bb.putLong(rec.third) // size
            bb.putInt(layout.nameOffsets[i])
            bb.putInt(0)
        }
        bb.put(layout.stringTable)
        return bb.array()
    }

    private data class Hfs0WriteRecord(
        val name: String,
        val relOffset: Long,
        val size: Long,
        val hashSize: Int,
        val sha256: ByteArray,
    )

    private fun buildHfs0HeaderLayout(names: List<String>): HeaderLayout {
        val baos = ByteArrayOutputStream()
        val offsets = IntArray(names.size)
        for ((i, name) in names.withIndex()) {
            offsets[i] = baos.size()
            baos.write(name.toByteArray(Charsets.UTF_8))
            baos.write(0)
        }
        val rawHeader = 16 + names.size * 64 + baos.size()
        val alignedHeader = (rawHeader + 0x1FF) and 0x1FF.inv()
        val pad = alignedHeader - rawHeader
        repeat(pad) { baos.write(0) }
        return HeaderLayout(alignedHeader, baos.toByteArray(), offsets)
    }

    private fun buildHfs0HeaderBytes(
        layout: HeaderLayout,
        records: List<Hfs0WriteRecord>,
    ): ByteArray {
        val bb = ByteBuffer.allocate(layout.headerSize).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("HFS0".toByteArray(Charsets.US_ASCII))
        bb.putInt(records.size)
        bb.putInt(layout.stringTable.size)
        bb.putInt(0)
        for ((i, rec) in records.withIndex()) {
            bb.putLong(rec.relOffset)
            bb.putLong(rec.size)
            bb.putInt(layout.nameOffsets[i])
            bb.putInt(rec.hashSize)
            bb.putLong(0L)
            bb.put(rec.sha256, 0, 32)
        }
        bb.put(layout.stringTable)
        return bb.array()
    }

    // -------------------------------------------------------------------------
    // Utility helpers
    // -------------------------------------------------------------------------

    private fun parseTickets(
        channel: FileChannel,
        entries: List<ContainerEntry>,
    ): Map<String, NszCrypto.RawTicket> {
        val out = mutableMapOf<String, NszCrypto.RawTicket>()
        for (e in entries) {
            if (!e.name.lowercase(Locale.US).endsWith(".tik")) continue
            if (e.size < 0x200L || e.size > 0x10000L) continue
            val raw = NszCrypto.readBytesAt(channel, e.absoluteOffset, e.size.toInt()) ?: continue
            val parsed = NszCrypto.parseRawTicketBytes(raw) ?: continue
            out[parsed.rightsIdHex] = parsed
        }
        return out
    }

    private fun extractNcaHashPrefix(ncaName: String): String? {
        val stem = ncaName.substringAfterLast('/').substringBeforeLast('.')
        if (stem.length == 32 && stem.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            return stem.lowercase(Locale.US)
        }
        return null
    }

    private fun copyChannelToRaf(
        inChannel: FileChannel,
        srcOffset: Long,
        length: Long,
        outRaf: RandomAccessFile,
        cancelFlag: AtomicBoolean,
        onChunk: (Long) -> Unit,
    ) {
        val buf = ByteArray(IO_BUFFER_SIZE)
        var remaining = length
        var pos = srcOffset
        while (remaining > 0L) {
            checkCancel(cancelFlag)
            val chunk = minOf(remaining, buf.size.toLong()).toInt()
            readFully(inChannel, pos, buf, 0, chunk)
            outRaf.write(buf, 0, chunk)
            pos += chunk
            remaining -= chunk
            onChunk(chunk.toLong())
        }
    }

    private fun sha256Range(channel: FileChannel, offset: Long, length: Int): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        if (length > 0) {
            val bytes = NszCrypto.readBytesAt(channel, offset, length)
                ?: throw IOException("Failed to read $length bytes at $offset for SHA-256")
            md.update(bytes)
        }
        return md.digest()
    }

    private fun readFully(channel: FileChannel, offset: Long, dst: ByteArray, dstOff: Int, length: Int) {
        val bb = ByteBuffer.wrap(dst, dstOff, length)
        var pos = offset
        while (bb.hasRemaining()) {
            val n = channel.read(bb, pos)
            if (n <= 0) throw IOException("Unexpected EOF reading at offset $pos")
            pos += n
        }
    }

    private fun readCString(bytes: ByteArray, offset: Int, maxLen: Int): String {
        if (offset < 0 || offset >= bytes.size || maxLen <= 0) return ""
        val end = minOf(bytes.size, offset + maxLen)
        var len = 0
        while (offset + len < end && bytes[offset + len].toInt() != 0) len++
        return String(bytes, offset, len, Charsets.UTF_8)
    }

    private fun prepareTempFile(outputFile: File): File {
        outputFile.parentFile?.mkdirs()
        return File(outputFile.parentFile, "${outputFile.name}.tmp").also {
            if (it.exists()) it.delete()
        }
    }

    private fun commitTempFile(tmpFile: File, outputFile: File) {
        if (outputFile.exists() && !outputFile.delete()) {
            throw IOException("Could not overwrite existing file: ${outputFile.name}")
        }
        if (!tmpFile.renameTo(outputFile)) {
            throw IOException("Could not finalize output file: ${outputFile.name}")
        }
    }

    private fun checkCancel(cancelFlag: AtomicBoolean) {
        if (cancelFlag.get()) throw CancellationException("Cancelled by user")
    }

    private fun emitProgress(
        onProgress: (NszProgress) -> Unit,
        phase: String,
        currentEntry: String,
        entryIndex: Int,
        entryCount: Int,
        bytesProcessed: Long,
        totalBytes: Long,
        outputWritten: Long,
        startMs: Long,
    ) {
        val elapsedSec = ((System.currentTimeMillis() - startMs).coerceAtLeast(1L)) / 1000.0
        val speed = (bytesProcessed / elapsedSec).toLong()
        onProgress(
            NszProgress(
                phase = phase,
                currentEntry = currentEntry,
                entryIndex = entryIndex,
                entryCount = entryCount,
                bytesProcessed = bytesProcessed,
                totalBytes = totalBytes,
                outputBytesWritten = outputWritten,
                speedBytesPerSec = speed,
            )
        )
    }

    private fun failResult(
        op: NszOperation,
        inFmt: NszContainerType,
        outFmt: NszContainerType,
        inputBytes: Long,
        error: String,
        onLog: (String) -> Unit = {},
    ): NszResult {
        onLog("FAILED ${op.name} ${inFmt.label}->${outFmt.label}: $error")
        return NszResult(
            success = false,
            operation = op,
            inputFormat = inFmt,
            outputFormat = outFmt,
            inputBytes = inputBytes,
            error = error,
        )
    }

    private class NonClosingRafOutputStream(private val raf: RandomAccessFile) : OutputStream() {
        override fun write(b: Int) {
            raf.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            raf.write(b, off, len)
        }
    }

    private class BoundedChannelInputStream(
        private val channel: FileChannel,
        startOffset: Long,
        private var remaining: Long,
        private val onRead: (Long) -> Unit,
    ) : InputStream() {
        private var pos = startOffset
        private val single = ByteArray(1)

        override fun read(): Int {
            val n = read(single, 0, 1)
            return if (n <= 0) -1 else (single[0].toInt() and 0xFF)
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0L) return -1
            val toRead = minOf(remaining, len.toLong()).toInt()
            val bb = ByteBuffer.wrap(b, off, toRead)
            val n = channel.read(bb, pos)
            if (n <= 0) return -1
            pos += n
            remaining -= n
            onRead(n.toLong())
            return n
        }
    }
}
