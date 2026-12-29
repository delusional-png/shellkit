package dev.shellkit.app.engine

import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

data class NacpInfo(
    val title: String,
    val publisher: String,
    val displayVersion: String,
)

data class ContainerSurveyData(
    val titleId: String?,
    val gameName: String?,
    val displayVersion: String?,
    val mainBuildId: String?,
    val romfsEntries: List<String>,
    val iconJpegBytes: ByteArray?,
    val notes: String,
    val exefsModules: List<String> = emptyList(),
    val largestRomfsEntry: String? = null,
    val is64Bit: Boolean? = null,
    val addressSpaceBits: Int? = null,
    val exefsTotalMemoryBytes: Long? = null,
)

/**
 * Zero-copy, hardware-accelerated AES-CTR RomFS session exposed to Chaquopy Python
 * so shader_split.py can stream encrypted .xci/.nsp archives without copying RomFS to disk.
 */
class RomfsSession internal constructor(
    private val channel: FileChannel,
    private val romfsBase: Long,
    private val romfsSectionRelOffset: Long,
    private val mediaStartOffset: Long,
    private val cryptoType: Int,
    private val sectionCtr: ByteArray,
    private val bodyKey: ByteArray,
    private val fileIndex: Map<String, Pair<Long, Long>>,
    val exefsModules: List<String>,
    val mainNsoPath: String,
    private val customRomfsReader: ((Long, Int) -> ByteArray?)? = null,
) {
    private val bodyKeySpec: SecretKeySpec? =
        if (cryptoType != 1 && bodyKey.size == 16) SecretKeySpec(bodyKey, "AES") else null

    fun listFiles(): Array<String> = fileIndex.keys.sorted().toTypedArray()

    fun fileSize(path: String): Long {
        val clean = path.replace('\\', '/').trimStart('/')
        return fileIndex[clean]?.second ?: 0L
    }

    fun readRange(path: String, offset: Long, length: Int): ByteArray? {
        if (length <= 0 || offset < 0L) return ByteArray(0)
        val clean = path.replace('\\', '/').trimStart('/')
        val entry = fileIndex[clean] ?: return null
        val (dataRelOff, fileSize) = entry
        if (offset >= fileSize) return ByteArray(0)
        val clamped = minOf(length.toLong(), fileSize - offset).toInt()
        if (clamped <= 0) return ByteArray(0)

        val custom = customRomfsReader
        if (custom != null) {
            return custom(dataRelOff + offset, clamped)
        }

        val fileAbsOffset = romfsBase + dataRelOff + offset
        val sectionRel = romfsSectionRelOffset + dataRelOff + offset
        val raw = SwitchContainerReader.readBytesAtInternal(channel, fileAbsOffset, clamped) ?: return null
        if (cryptoType == 1) return raw
        val absInNca = mediaStartOffset + sectionRel
        return SwitchContainerReader.aesCtrDecryptInternal(raw, bodyKey, sectionCtr, absInNca, bodyKeySpec)
    }
}

/**
 * Streaming, zero-copy reader for raw Switch .xci (HFS0) and .nsp (PFS0) containers.
 * Reads only partition tables, NCA headers, ExeFS/control.nacp/icon metadata, and RomFS
 * file trees directly from a FileChannel using the user's local prod.keys.
 */
object SwitchContainerReader {

    private data class PartitionEntry(
        val name: String,
        val absoluteOffset: Long,
        val size: Long,
    )

    private data class NcaSection(
        val mediaStartOffset: Long,
        val mediaEndOffset: Long,
        val fsType: Int,
        val cryptoType: Int,
        val sectionCtr: ByteArray,
        val pfs0Offset: Long,
        val pfs0Size: Long,
        val romfsOffset: Long,
        val romfsSize: Long,
        val hasBktr: Boolean = false,
        val bktrRelocOffset: Long = 0L,
        val bktrRelocSize: Long = 0L,
        val bktrSubsecOffset: Long = 0L,
        val bktrSubsecSize: Long = 0L,
        val bktrSubsecEntries: Int = 0,
        val hasSparse: Boolean = false,
        val sparseTableOffset: Long = 0L,
        val sparseTableSize: Long = 0L,
        val sparseEntryCount: Int = 0,
        val sparsePhysBase: Long = 0L,
        val sparseGen: Int = 0,
        val hasCompression: Boolean = false,
        val compTableOffset: Long = 0L,
        val compTableSize: Long = 0L,
        val compEntryCount: Int = 0,
    )

    private class SparseSectionReader(
        private val channel: FileChannel,
        private val ncaAbsOffset: Long,
        private val sec: NcaSection,
        private val bodyKey: ByteArray,
        private val physBase: Long,
        private val relocVirt: LongArray,
        private val relocEnd: LongArray,
        private val relocPhys: LongArray,
        private val relocIsZero: BooleanArray,
    ) {
        private val keySpec: SecretKeySpec? =
            if (sec.cryptoType != 1 && bodyKey.size == 16) SecretKeySpec(bodyKey, "AES") else null

        private fun findIdx(v: Long): Int {
            var lo = 0
            var hi = relocVirt.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (relocVirt[mid] <= v) lo = mid + 1 else hi = mid
            }
            return lo - 1
        }

        fun readSection(sectionRelOffset: Long, length: Int): ByteArray? {
            if (length <= 0) return ByteArray(0)
            if (relocVirt.isEmpty()) return ByteArray(length)
            val out = ByteArray(length)
            var outPos = 0
            var cur = sectionRelOffset
            var rem = length
            while (rem > 0) {
                val idx = findIdx(cur)
                if (idx < 0 || cur >= relocEnd[idx]) return null
                val k = minOf(rem.toLong(), relocEnd[idx] - cur).toInt()
                if (!relocIsZero[idx]) {
                    val absInNca = physBase + relocPhys[idx] + (cur - relocVirt[idx])
                    val raw = readBytesAtInternal(channel, ncaAbsOffset + absInNca, k) ?: return null
                    val dec = if (sec.cryptoType == 1) {
                        raw
                    } else {
                        aesCtrDecryptInternal(raw, bodyKey, sec.sectionCtr, sec.mediaStartOffset + cur, keySpec) ?: return null
                    }
                    System.arraycopy(dec, 0, out, outPos, k)
                }
                outPos += k
                cur += k
                rem -= k
            }
            return out
        }
    }

    private class CompressedRomfsReader(
        private val underlying: (Long, Int) -> ByteArray?,
        private val eVirt: LongArray,
        private val eEnd: LongArray,
        private val ePhys: LongArray,
        private val eType: ByteArray,
        private val ePsize: IntArray,
    ) {
        private val cacheLock = Any()
        private val cacheKeys = IntArray(8) { -1 }
        private val cacheVals = arrayOfNulls<ByteArray>(8)
        private var cacheNext = 0
        private var cacheBytes = 0L

        private fun clearCacheLocked() {
            for (i in cacheKeys.indices) {
                cacheKeys[i] = -1
                cacheVals[i] = null
            }
            cacheNext = 0
            cacheBytes = 0L
        }

        private fun findIdx(v: Long): Int {
            var lo = 0
            var hi = eVirt.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (eVirt[mid] <= v) lo = mid + 1 else hi = mid
            }
            return lo - 1
        }

        private fun decodeEntry(idx: Int): ByteArray? {
            synchronized(cacheLock) {
                for (i in cacheKeys.indices) {
                    if (cacheKeys[i] == idx) return cacheVals[i]
                }
            }
            val vs = (eEnd[idx] - eVirt[idx]).toInt()
            if (vs <= 0 || vs > 64 * 1024 * 1024) return null
            val dec = try {
                val raw = underlying(ePhys[idx], ePsize[idx]) ?: return null
                decompressLz4Block(raw, vs) ?: return null
            } catch (_: OutOfMemoryError) {
                synchronized(cacheLock) { clearCacheLocked() }
                System.gc()
                val raw = underlying(ePhys[idx], ePsize[idx]) ?: return null
                decompressLz4Block(raw, vs) ?: return null
            }
            if (dec.size <= 4 * 1024 * 1024) {
                synchronized(cacheLock) {
                    if (cacheBytes + dec.size > 16 * 1024 * 1024) {
                        clearCacheLocked()
                    }
                    val prev = cacheVals[cacheNext]
                    if (prev != null) cacheBytes -= prev.size
                    cacheKeys[cacheNext] = idx
                    cacheVals[cacheNext] = dec
                    cacheBytes += dec.size
                    cacheNext = (cacheNext + 1) and 7
                }
            }
            return dec
        }

        fun read(relOffset: Long, length: Int): ByteArray? {
            if (length <= 0) return ByteArray(0)
            val out = ByteArray(length)
            var outPos = 0
            var cur = relOffset
            var rem = length
            while (rem > 0) {
                val idx = findIdx(cur)
                if (idx < 0 || cur >= eEnd[idx]) return null
                val offInEntry = (cur - eVirt[idx]).toInt()
                val k = minOf(rem.toLong(), eEnd[idx] - cur).toInt()
                when (eType[idx].toInt()) {
                    0 -> {
                        val chunk = underlying(ePhys[idx] + offInEntry, k) ?: return null
                        System.arraycopy(chunk, 0, out, outPos, k)
                    }
                    1 -> { /* zeros: out is already zero-initialized */ }
                    3 -> {
                        val blk = decodeEntry(idx) ?: return null
                        if (offInEntry + k > blk.size) return null
                        System.arraycopy(blk, offInEntry, out, outPos, k)
                    }
                    else -> return null
                }
                outPos += k
                cur += k
                rem -= k
            }
            return out
        }
    }

    private fun decompressLz4Block(src: ByteArray, dstLen: Int): ByteArray? {
        val dst = ByteArray(dstLen)
        var s = 0
        var d = 0
        val sEnd = src.size
        while (s < sEnd) {
            val token = src[s++].toInt() and 0xFF
            var litLen = token ushr 4
            if (litLen == 15) {
                var b: Int
                do {
                    if (s >= sEnd) return null
                    b = src[s++].toInt() and 0xFF
                    litLen += b
                } while (b == 255)
            }
            if (s + litLen > sEnd || d + litLen > dstLen) return null
            System.arraycopy(src, s, dst, d, litLen)
            s += litLen
            d += litLen
            if (s >= sEnd) break
            if (s + 2 > sEnd) return null
            val offset = (src[s].toInt() and 0xFF) or ((src[s + 1].toInt() and 0xFF) shl 8)
            s += 2
            if (offset <= 0 || offset > d) return null
            var matchLen = (token and 0x0F) + 4
            if ((token and 0x0F) == 15) {
                var b: Int
                do {
                    if (s >= sEnd) return null
                    b = src[s++].toInt() and 0xFF
                    matchLen += b
                } while (b == 255)
            }
            if (d + matchLen > dstLen) return null
            var mPos = d - offset
            for (i in 0 until matchLen) {
                dst[d++] = dst[mPos++]
            }
        }
        return if (d == dstLen) dst else null
    }

    private data class BaseRomfsHandle(
        val channel: FileChannel,
        val ncaAbsOffset: Long,
        val sec: NcaSection,
        val bodyKey: ByteArray,
        val sparseReader: SparseSectionReader? = null,
    ) {
        private val keySpec: SecretKeySpec? =
            if (sec.cryptoType != 1 && bodyKey.size == 16) SecretKeySpec(bodyKey, "AES") else null

        fun readSection(sectionRelOffset: Long, length: Int): ByteArray? {
            if (length <= 0) return ByteArray(0)
            if (sparseReader != null) return sparseReader.readSection(sectionRelOffset, length)
            val fileOff = ncaAbsOffset + sec.mediaStartOffset + sectionRelOffset
            val raw = readBytesAtInternal(channel, fileOff, length) ?: return null
            if (sec.cryptoType == 1) return raw
            val absInNca = sec.mediaStartOffset + sectionRelOffset
            return aesCtrDecryptInternal(raw, bodyKey, sec.sectionCtr, absInNca, keySpec)
        }
    }

    /**
     * Zero-copy, thread-safe BKTR (AES-CTR-Ex, cryptoType == 4) section reader for Switch update NCAs.
     * Supports both standard updates over a base RomFS and sparse-base updates (e.g. MLB The Show 26).
     */
    private class BktrSectionReader(
        private val updateChannel: FileChannel,
        private val updateNcaAbsOffset: Long,
        private val sec: NcaSection,
        private val bodyKey: ByteArray,
        private val baseHandle: BaseRomfsHandle?,
        private val relocVirt: LongArray,
        private val relocEnd: LongArray,
        private val relocPhys: LongArray,
        private val relocIsPatch: BooleanArray,
        private val subOff: LongArray,
        private val subEnd: LongArray,
        private val subCtrVal: IntArray,
    ) {
        private val keySpec = SecretKeySpec(bodyKey, "AES")

        private fun findRelocIdx(v: Long): Int {
            var lo = 0
            var hi = relocVirt.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (relocVirt[mid] <= v) lo = mid + 1 else hi = mid
            }
            return lo - 1
        }

        private fun findSubIdx(p: Long): Int {
            var lo = 0
            var hi = subOff.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (subOff[mid] <= p) lo = mid + 1 else hi = mid
            }
            return lo - 1
        }

        private fun decryptPatchRun(physOff: Long, length: Int, ctrVal: Int): ByteArray? {
            val fileOff = updateNcaAbsOffset + sec.mediaStartOffset + physOff
            val raw = readBytesAtInternal(updateChannel, fileOff, length) ?: return null
            val ctr = sec.sectionCtr.copyOf()
            ctr[0] = (ctrVal and 0xFF).toByte()
            ctr[1] = ((ctrVal ushr 8) and 0xFF).toByte()
            ctr[2] = ((ctrVal ushr 16) and 0xFF).toByte()
            ctr[3] = ((ctrVal ushr 24) and 0xFF).toByte()
            val absInNca = sec.mediaStartOffset + physOff
            return aesCtrDecryptInternal(raw, bodyKey, ctr, absInNca, keySpec)
        }

        fun readVirtual(sectionRelOffset: Long, length: Int): ByteArray? {
            if (length <= 0) return ByteArray(0)
            // Fast path: entire read inside a single relocation and single subsection (99.9% of reads)
            val firstIdx = findRelocIdx(sectionRelOffset)
            if (firstIdx < 0 || sectionRelOffset >= relocEnd[firstIdx]) return null
            if (sectionRelOffset + length <= relocEnd[firstIdx]) {
                val phys = relocPhys[firstIdx] + (sectionRelOffset - relocVirt[firstIdx])
                if (!relocIsPatch[firstIdx]) {
                    return baseHandle?.readSection(phys, length)
                }
                val sIdx = findSubIdx(phys)
                if (sIdx >= 0 && phys + length <= subEnd[sIdx]) {
                    return decryptPatchRun(phys, length, subCtrVal[sIdx])
                }
            }

            // Multi-chunk path across relocation or subsection boundaries
            val out = ByteArray(length)
            var outPos = 0
            var curOff = sectionRelOffset
            var rem = length
            while (rem > 0) {
                val rIdx = findRelocIdx(curOff)
                if (rIdx < 0 || curOff >= relocEnd[rIdx]) return null
                val k = minOf(rem.toLong(), relocEnd[rIdx] - curOff).toInt()
                val phys = relocPhys[rIdx] + (curOff - relocVirt[rIdx])
                if (!relocIsPatch[rIdx]) {
                    val chunk = baseHandle?.readSection(phys, k) ?: return null
                    System.arraycopy(chunk, 0, out, outPos, k)
                } else {
                    var done = 0
                    while (done < k) {
                        val pCur = phys + done
                        val sIdx = findSubIdx(pCur)
                        if (sIdx < 0 || pCur >= subEnd[sIdx]) return null
                        val m = minOf((k - done).toLong(), subEnd[sIdx] - pCur).toInt()
                        val chunk = decryptPatchRun(pCur, m, subCtrVal[sIdx]) ?: return null
                        System.arraycopy(chunk, 0, out, outPos + done, m)
                        done += m
                    }
                }
                outPos += k
                curOff += k
                rem -= k
            }
            return out
        }
    }

    fun inspectContainer(
        channel: FileChannel,
        format: DumpFormat,
        keys: Map<String, ByteArray>,
        allowSelfBktrFallback: Boolean = true,
    ): ContainerSurveyData {
        val headerKey = keys["header_key"]
        if (headerKey == null || headerKey.size != 32) {
            return ContainerSurveyData(
                titleId = null,
                gameName = null,
                displayVersion = null,
                mainBuildId = null,
                romfsEntries = emptyList(),
                iconJpegBytes = null,
                notes = "header_key missing from prod.keys; cannot decrypt NCA headers.",
            )
        }

        val entries = when (format) {
            DumpFormat.XCI_HEAD -> readXciSecureEntries(channel)
            DumpFormat.NSP_PFS0 -> readPfs0Entries(channel, 0L)
            else -> emptyList()
        }
        if (entries.isEmpty()) {
            return ContainerSurveyData(
                titleId = null,
                gameName = null,
                displayVersion = null,
                mainBuildId = null,
                romfsEntries = emptyList(),
                iconJpegBytes = null,
                notes = "No NCA entries found inside container partition table.",
            )
        }

        val tickets = parseTicketsFromContainer(channel, entries)
        var detectedTid: String? = null
        var nacp: NacpInfo? = null
        var iconBytes: ByteArray? = null
        var mainBuildId: String? = null
        var is64Bit: Boolean? = null
        var addressSpaceBits: Int? = null
        var exefsTotalMemoryBytes: Long? = null
        var hasPatchProgramNca = false
        var programNcaSeen = false
        var primaryProgramRomfsSize = -1L
        val distinctProgramBaseTids = mutableSetOf<Long>()
        var exefsModules: List<String> = emptyList()
        val romfsNames = mutableListOf<String>()
        var largestRomfsName: String? = null
        var largestRomfsSize = -1L
        var decryptedNcaCount = 0

        for (entry in entries) {
            if (!entry.name.lowercase(Locale.US).endsWith(".nca")) continue
            if (entry.size < 0xC00L) continue
            val encHeader = readBytesAtInternal(channel, entry.absoluteOffset, 0xC00) ?: continue
            val decHeader = decryptNcaHeaderXts(encHeader, headerKey) ?: continue
            val magic = String(decHeader, 0x200, 4, Charsets.US_ASCII)
            if (magic != "NCA3" && magic != "NCA2") continue
            decryptedNcaCount += 1

            val bb = ByteBuffer.wrap(decHeader).order(ByteOrder.LITTLE_ENDIAN)
            val contentType = decHeader[0x205].toInt() and 0xFF
            val titleIdLong = bb.getLong(0x210)
            val titleIdHex = "%016X".format(titleIdLong)
            val sections = parseNcaSections(decHeader)
            val isPatchProgram = contentType == 0 && (((titleIdLong and 0xFFFL) == 0x800L) || sections.any { it.cryptoType == 4 })
            val ncaRomfsSize = if (contentType == 0) {
                sections.filter { it.fsType == 0 && (it.cryptoType == 3 || it.cryptoType == 1 || it.cryptoType == 4) }
                    .maxOfOrNull { it.romfsSize } ?: 0L
            } else -1L
            val preferThisProgram = contentType == 0 && (
                (isPatchProgram && (!hasPatchProgramNca || ncaRomfsSize > primaryProgramRomfsSize)) ||
                (!hasPatchProgramNca && (mainBuildId == null || ncaRomfsSize > primaryProgramRomfsSize))
            )
            if (contentType == 0) {
                programNcaSeen = true
                distinctProgramBaseTids.add(titleIdLong and -0x1000L)
            }
            if (preferThisProgram || detectedTid == null) {
                detectedTid = titleIdHex
            }

            val bodyKey = resolveBodyKeyForNca(channel, entry.absoluteOffset, decHeader, sections, tickets, keys)
                ?: continue
            for (sec in sections) {
                if (sec.cryptoType != 3 && sec.cryptoType != 1) continue
                val secBase = entry.absoluteOffset + sec.mediaStartOffset

                // ContentType 1 = Control NCA (contains control.nacp + icon_*.dat in RomFS)
                if (contentType == 2 && sec.fsType == 0 && sec.romfsSize > 0L) {
                    val romfsBase = secBase + sec.romfsOffset
                    val files = readRomfsFileTree(channel, romfsBase, sec.romfsOffset, sec, bodyKey, maxFiles = 64)
                    for ((fname, fOff, fSize) in files) {
                        val baseName = fname.substringAfterLast('/').lowercase(Locale.US)
                        if (baseName == "control.nacp" && fSize >= 0x3000L && nacp == null) {
                            val raw = readDecryptedSection(channel, romfsBase + fOff, sec.romfsOffset + fOff, minOf(fSize, 0x4000L).toInt(), sec, bodyKey)
                            if (raw != null) nacp = parseNacp(raw)
                        } else if (baseName.startsWith("icon_") && baseName.endsWith(".dat") && fSize in 1024L..524288L && iconBytes == null) {
                            val raw = readDecryptedSection(channel, romfsBase + fOff, sec.romfsOffset + fOff, fSize.toInt(), sec, bodyKey)
                            if (raw != null && raw.size > 4 && raw[0] == 0xFF.toByte() && raw[1] == 0xD8.toByte()) {
                                iconBytes = raw
                            }
                        }
                    }
                }

                // ContentType 0 = Program NCA (ExeFS for main build ID + modules, RomFS for archive markers)
                if (contentType == 0 && sec.fsType == 1 && sec.pfs0Size > 0L) {
                    val exefsBase = secBase + sec.pfs0Offset
                    if (mainBuildId == null || preferThisProgram) {
                        val bid = readMainNsoBuildId(channel, exefsBase, sec.pfs0Offset, sec, bodyKey)
                        if (bid != null) mainBuildId = bid
                    }
                    if (is64Bit == null || preferThisProgram) {
                        val bits64 = readMainNpdmIs64Bit(channel, exefsBase, sec.pfs0Offset, sec, bodyKey)
                        if (bits64 != null) is64Bit = bits64
                    }
                    if (addressSpaceBits == null || preferThisProgram) {
                        val asBits = readMainNpdmAddressSpaceBits(channel, exefsBase, sec.pfs0Offset, sec, bodyKey)
                        if (asBits != null) addressSpaceBits = asBits
                    }
                    if (exefsModules.isEmpty() || preferThisProgram) {
                        val mods = readExefsModuleNames(channel, exefsBase, sec.pfs0Offset, sec, bodyKey)
                        if (mods.isNotEmpty()) exefsModules = mods
                    }
                    if (exefsTotalMemoryBytes == null || preferThisProgram) {
                        val memBytes = readExefsTotalModuleMemoryBytes(channel, exefsBase, sec.pfs0Offset, sec, bodyKey)
                        if (memBytes != null) exefsTotalMemoryBytes = memBytes
                    }
                    if (preferThisProgram) {
                        primaryProgramRomfsSize = ncaRomfsSize
                        if (isPatchProgram) hasPatchProgramNca = true
                    }
                }
                if (contentType == 0 && sec.fsType == 0 && sec.romfsSize > 0L && !(sec.hasSparse && sec.sparseEntryCount == 0)) {
                    val romfsBase = secBase + sec.romfsOffset
                    val sparse = if (sec.hasSparse) buildSparseReader(channel, entry.absoluteOffset, sec, bodyKey) else null
                    val rawReader: (Long, Int) -> ByteArray? = if (sparse != null) {
                        { relOff, len -> sparse.readSection(sec.romfsOffset + relOff, len) }
                    } else {
                        { relOff, len -> readDecryptedSection(channel, romfsBase + relOff, sec.romfsOffset + relOff, len, sec, bodyKey) }
                    }
                    val readerFn = wrapCompressedRomfsReader(sec, rawReader) ?: rawReader
                    val files = readRomfsFileTreeFromReader(readerFn, maxFiles = 2048)
                    files.forEach { (name, _, size) ->
                        romfsNames.add(name)
                        if (size > largestRomfsSize) {
                            largestRomfsSize = size
                            largestRomfsName = name.trimStart('/')
                        }
                    }
                }
            }
        }

        val summary = buildString {
            append("Inspected $decryptedNcaCount NCA(s)")
            if (romfsNames.isNotEmpty()) append(", ${romfsNames.size} RomFS entries")
            if (exefsModules.isNotEmpty()) append(", modules=[${exefsModules.joinToString(" ")}]")
            if (is64Bit == false) append(", arch=ARM32")
            if (distinctProgramBaseTids.size > 1) append(", multi-program (${distinctProgramBaseTids.size} titles)")
            if (nacp != null) append(", NACP=${nacp.title}")
            if (iconBytes != null) append(", icon extracted")
            if (programNcaSeen && romfsNames.isEmpty() && mainBuildId == null) {
                append(", program NCA failed to decrypt (check prod.keys/titlekek)")
            }
        }
        val plain = ContainerSurveyData(
            titleId = detectedTid,
            gameName = nacp?.title?.ifBlank { null },
            displayVersion = nacp?.displayVersion?.ifBlank { null },
            mainBuildId = mainBuildId,
            romfsEntries = romfsNames,
            iconJpegBytes = iconBytes,
            notes = summary,
            exefsModules = exefsModules,
            largestRomfsEntry = largestRomfsName,
            is64Bit = is64Bit,
            addressSpaceBits = addressSpaceBits,
            exefsTotalMemoryBytes = exefsTotalMemoryBytes,
        )
        return if (allowSelfBktrFallback && romfsNames.isEmpty() && programNcaSeen) {
            inspectBktrFallback(
                plain = plain,
                baseChannel = channel,
                baseFormat = format,
                updateChannel = channel,
                updateFormat = format,
                keys = keys,
            )
        } else {
            plain
        }
    }

    /**
     * Opens a zero-copy RomfsSession for the Program NCA and extracts ExeFS `main` to `exefsMainOut`.
     */
    fun openProgramRomfsSession(
        channel: FileChannel,
        format: DumpFormat,
        keys: Map<String, ByteArray>,
        exefsMainOut: File,
    ): RomfsSession? {
        val headerKey = keys["header_key"] ?: return null
        if (headerKey.size != 32) return null

        val entries = when (format) {
            DumpFormat.XCI_HEAD -> readXciSecureEntries(channel)
            DumpFormat.NSP_PFS0 -> readPfs0Entries(channel, 0L)
            else -> emptyList()
        }
        if (entries.isEmpty()) return null

        val tickets = parseTicketsFromContainer(channel, entries)
        var bestEntry: PartitionEntry? = null
        var bestBodyKey: ByteArray? = null
        var bestExefsSec: NcaSection? = null
        var bestRomfsSec: NcaSection? = null
        for (entry in entries) {
            if (!entry.name.lowercase(Locale.US).endsWith(".nca")) continue
            if (entry.size < 0xC00L) continue
            val encHeader = readBytesAtInternal(channel, entry.absoluteOffset, 0xC00) ?: continue
            val decHeader = decryptNcaHeaderXts(encHeader, headerKey) ?: continue
            val magic = String(decHeader, 0x200, 4, Charsets.US_ASCII)
            if (magic != "NCA3" && magic != "NCA2") continue

            val contentType = decHeader[0x205].toInt() and 0xFF
            if (contentType != 0) continue // Program NCA only

            val sections = parseNcaSections(decHeader)
            val bodyKey = resolveBodyKeyForNca(channel, entry.absoluteOffset, decHeader, sections, tickets, keys)
                ?: continue
            var exefsSec: NcaSection? = null
            var romfsSec: NcaSection? = null
            for (sec in sections) {
                if (sec.cryptoType != 3 && sec.cryptoType != 1) continue
                if (sec.fsType == 1 && sec.pfs0Size > 0L && exefsSec == null) {
                    exefsSec = sec
                } else if (sec.fsType == 0 && sec.romfsSize > 0L && romfsSec == null && !(sec.hasSparse && sec.sparseEntryCount == 0)) {
                    romfsSec = sec
                }
            }
            if (exefsSec != null && romfsSec != null) {
                if (bestRomfsSec == null || romfsSec.romfsSize > bestRomfsSec.romfsSize) {
                    bestEntry = entry
                    bestBodyKey = bodyKey
                    bestExefsSec = exefsSec
                    bestRomfsSec = romfsSec
                }
            }
        }
        val chosenEntry = bestEntry ?: return null
        val chosenBodyKey = bestBodyKey ?: return null
        val chosenExefsSec = bestExefsSec ?: return null
        val romfsSec = bestRomfsSec ?: return null
        val exefsBase = chosenEntry.absoluteOffset + chosenExefsSec.mediaStartOffset + chosenExefsSec.pfs0Offset
        val extracted = extractExefsMain(channel, exefsBase, chosenExefsSec.pfs0Offset, chosenExefsSec, chosenBodyKey, exefsMainOut)
        if (!extracted) return null
        val exefsModules = readExefsModuleNames(channel, exefsBase, chosenExefsSec.pfs0Offset, chosenExefsSec, chosenBodyKey)
        val romfsBase = chosenEntry.absoluteOffset + romfsSec.mediaStartOffset + romfsSec.romfsOffset
        val sparse = if (romfsSec.hasSparse) buildSparseReader(channel, chosenEntry.absoluteOffset, romfsSec, chosenBodyKey) else null
        val rawReader: (Long, Int) -> ByteArray? = if (sparse != null) {
            { relOff, len -> sparse.readSection(romfsSec.romfsOffset + relOff, len) }
        } else {
            { relOff, len ->
                readDecryptedSection(channel, romfsBase + relOff, romfsSec.romfsOffset + relOff, len, romfsSec, chosenBodyKey)
            }
        }
        val customReader = if (sparse != null || romfsSec.hasCompression) {
            wrapCompressedRomfsReader(romfsSec, rawReader) ?: return null
        } else null
        val allFiles = if (customReader != null) {
            readRomfsFileTreeFromReader(customReader, maxFiles = 200_000)
        } else {
            readRomfsFileTree(
                channel = channel,
                romfsBase = romfsBase,
                romfsSectionRelOffset = romfsSec.romfsOffset,
                sec = romfsSec,
                bodyKey = chosenBodyKey,
                maxFiles = 200_000,
            )
        }
        val index = HashMap<String, Pair<Long, Long>>(allFiles.size)
        for ((path, relOff, size) in allFiles) {
            index[path.replace('\\', '/').trimStart('/')] = Pair(relOff, size)
        }
        return RomfsSession(
            channel = channel,
            romfsBase = romfsBase,
            romfsSectionRelOffset = romfsSec.romfsOffset,
            mediaStartOffset = romfsSec.mediaStartOffset,
            cryptoType = romfsSec.cryptoType,
            sectionCtr = romfsSec.sectionCtr.copyOf(),
            bodyKey = chosenBodyKey.copyOf(),
            fileIndex = index,
            exefsModules = exefsModules,
            mainNsoPath = exefsMainOut.absolutePath,
            customRomfsReader = customReader,
        )
    }

    /**
     * Locates the Base Program NCA's plain RomFS section (if any). Returns null for sparse bases
     * (e.g. MLB The Show 26, Batman: Arkham Knight) where 100% of RomFS lives in the Update BKTR.
     */
    private fun findBaseProgramRomfs(
        channel: FileChannel,
        format: DumpFormat,
        keys: Map<String, ByteArray>,
        targetBaseTitleId: Long? = null,
    ): BaseRomfsHandle? {
        val headerKey = keys["header_key"] ?: return null
        if (headerKey.size != 32) return null
        val entries = when (format) {
            DumpFormat.XCI_HEAD -> readXciSecureEntries(channel)
            DumpFormat.NSP_PFS0 -> readPfs0Entries(channel, 0L)
            else -> emptyList()
        }
        if (entries.isEmpty()) return null
        val tickets = parseTicketsFromContainer(channel, entries)
        var fallback: BaseRomfsHandle? = null
        var fallbackSize = -1L
        for (entry in entries) {
            if (!entry.name.lowercase(Locale.US).endsWith(".nca") || entry.size < 0xC00L) continue
            val encHeader = readBytesAtInternal(channel, entry.absoluteOffset, 0xC00) ?: continue
            val decHeader = decryptNcaHeaderXts(encHeader, headerKey) ?: continue
            val magic = String(decHeader, 0x200, 4, Charsets.US_ASCII)
            if (magic != "NCA3" && magic != "NCA2") continue
            if ((decHeader[0x205].toInt() and 0xFF) != 0) continue // Program NCA
            val bb = ByteBuffer.wrap(decHeader).order(ByteOrder.LITTLE_ENDIAN)
            val titleIdLong = bb.getLong(0x210)
            val sections = parseNcaSections(decHeader)
            // Skip patch Program NCAs when searching for a base RomFS
            if ((titleIdLong and 0xFFFL) == 0x800L || sections.any { it.cryptoType == 4 }) continue
            val bodyKey = resolveBodyKeyForNca(channel, entry.absoluteOffset, decHeader, sections, tickets, keys)
                ?: continue
            for (sec in sections) {
                if ((sec.cryptoType == 3 || sec.cryptoType == 1) && sec.fsType == 0 && (sec.romfsSize > 0L || sec.hasSparse)) {
                    val sparse = if (sec.hasSparse) {
                        buildSparseReader(channel, entry.absoluteOffset, sec, bodyKey) ?: continue
                    } else null
                    val handle = BaseRomfsHandle(channel, entry.absoluteOffset, sec, bodyKey.copyOf(), sparse)
                    if (targetBaseTitleId != null && titleIdLong == targetBaseTitleId) {
                        return handle
                    }
                    if (fallback == null || sec.romfsSize > fallbackSize) {
                        fallback = handle
                        fallbackSize = sec.romfsSize
                    }
                }
            }
        }
        return fallback
    }

    private fun buildSparseReader(
        channel: FileChannel,
        ncaAbsOffset: Long,
        sec: NcaSection,
        bodyKey: ByteArray,
    ): SparseSectionReader? {
        if (!sec.hasSparse) return null
        val cnt = sec.sparseEntryCount
        val pbase = sec.sparsePhysBase
        if (cnt == 0) {
            return SparseSectionReader(
                channel = channel,
                ncaAbsOffset = ncaAbsOffset,
                sec = sec,
                bodyKey = bodyKey.copyOf(),
                physBase = pbase,
                relocVirt = LongArray(0),
                relocEnd = LongArray(0),
                relocPhys = LongArray(0),
                relocIsZero = BooleanArray(0),
            )
        }
        val tOff = sec.sparseTableOffset
        val tSize = sec.sparseTableSize
        if (tSize < 0x8000L || tSize > 256L * 1024L * 1024L) return null
        val raw = readBytesAtInternal(channel, ncaAbsOffset + pbase + tOff, tSize.toInt()) ?: return null
        val tb = if (sec.cryptoType == 1) {
            raw
        } else {
            val ctr = sec.sectionCtr.copyOf()
            val g = (sec.sparseGen and 0xFFFF) shl 16
            ctr[0] = (g and 0xFF).toByte()
            ctr[1] = ((g ushr 8) and 0xFF).toByte()
            ctr[2] = ((g ushr 16) and 0xFF).toByte()
            ctr[3] = ((g ushr 24) and 0xFF).toByte()
            aesCtrDecryptInternal(raw, bodyKey, ctr, pbase + tOff) ?: return null
        }

        val tbb = ByteBuffer.wrap(tb).order(ByteOrder.LITTLE_ENDIAN)
        val nb = tbb.getInt(4)
        val total = tbb.getLong(8)
        if (nb <= 0 || 0x4000L * (nb.toLong() + 1L) > tSize) return null

        data class TmpSparse(val virt: Long, var end: Long, val phys: Long, val isZero: Boolean)
        val list = ArrayList<TmpSparse>(cnt.coerceAtMost(65536))
        for (i in 0 until nb) {
            val bkOff = 0x4000 * (i + 1)
            val ne = tbb.getInt(bkOff + 4)
            val vEnd = tbb.getLong(bkOff + 8)
            if (ne < 0 || ne > (0x3FF0 / 0x14)) return null
            for (j in 0 until ne) {
                val eOff = bkOff + 0x10 + 0x14 * j
                val virt = tbb.getLong(eOff)
                val phys = tbb.getLong(eOff + 8)
                val storage = tbb.getInt(eOff + 16)
                if (storage != 0 && storage != 1) return null
                val end = if (j + 1 < ne) tbb.getLong(eOff + 0x14) else vEnd
                list.add(TmpSparse(virt, end, phys, storage == 1))
            }
        }
        if (list.size != cnt) return null
        list.sortBy { it.virt }
        for (i in 0 until list.size - 1) {
            if (list[i].end > list[i + 1].virt) list[i].end = list[i + 1].virt
        }
        if (list.isNotEmpty()) list[list.size - 1].end = total
        return SparseSectionReader(
            channel = channel,
            ncaAbsOffset = ncaAbsOffset,
            sec = sec,
            bodyKey = bodyKey.copyOf(),
            physBase = pbase,
            relocVirt = LongArray(list.size) { list[it].virt },
            relocEnd = LongArray(list.size) { list[it].end },
            relocPhys = LongArray(list.size) { list[it].phys },
            relocIsZero = BooleanArray(list.size) { list[it].isZero },
        )
    }

    private fun wrapCompressedRomfsReader(
        sec: NcaSection,
        underlying: (Long, Int) -> ByteArray?,
    ): ((Long, Int) -> ByteArray?)? {
        if (!sec.hasCompression) return underlying
        val cnt = sec.compEntryCount
        val per = (0x4000 - 0x10) / 0x18 // 682
        val sets = if (cnt > 0) (cnt + per - 1) / per else 0
        if (cnt <= 0 || sets <= 0 || sets > (0x4000 - 0x10) / 8) return null
        val need = 0x4000L * (1L + sets.toLong())
        if (sec.compTableSize < need || sec.compTableSize > 256L * 1024L * 1024L) return null

        val tb = underlying(sec.compTableOffset, need.toInt()) ?: return null
        val tbb = ByteBuffer.wrap(tb).order(ByteOrder.LITTLE_ENDIAN)
        if (tbb.getInt(4) != sets) return null
        val total = tbb.getLong(8)

        data class TmpComp(val virt: Long, var end: Long, val phys: Long, val type: Byte, val psize: Int)
        val list = ArrayList<TmpComp>(cnt.coerceAtMost(262144))
        for (i in 0 until sets) {
            val bkOff = 0x4000 * (i + 1)
            val ne = tbb.getInt(bkOff + 4)
            val vEnd = tbb.getLong(bkOff + 8)
            val expectedNe = if (i + 1 < sets) per else cnt - per * i
            if (ne != expectedNe) return null
            for (j in 0 until ne) {
                val eOff = bkOff + 0x10 + 0x18 * j
                val virt = tbb.getLong(eOff)
                val phys = tbb.getLong(eOff + 8)
                val type = tb[eOff + 0x10]
                val psize = tbb.getInt(eOff + 0x14)
                val end = if (j + 1 < ne) tbb.getLong(eOff + 0x18) else vEnd
                list.add(TmpComp(virt, end, phys, type, psize))
            }
        }
        list.sortBy { it.virt }
        for (i in 0 until list.size) {
            list[i].end = if (i + 1 < list.size) list[i + 1].virt else total
            val vs = list[i].end - list[i].virt
            if (vs <= 0L) return null
            val t = list[i].type.toInt()
            if (t != 0 && t != 1 && t != 3) return null
        }
        val comp = CompressedRomfsReader(
            underlying = underlying,
            eVirt = LongArray(list.size) { list[it].virt },
            eEnd = LongArray(list.size) { list[it].end },
            ePhys = LongArray(list.size) { list[it].phys },
            eType = ByteArray(list.size) { list[it].type },
            ePsize = IntArray(list.size) { list[it].psize },
        )
        return { relOff, len -> comp.read(relOff, len) }
    }

    private fun buildBktrReader(
        updateChannel: FileChannel,
        updateNcaAbsOffset: Long,
        sec: NcaSection,
        bodyKey: ByteArray,
        baseHandle: BaseRomfsHandle?,
    ): BktrSectionReader? {
        if (!sec.hasBktr || sec.cryptoType != 4) return null
        val secSize = sec.mediaEndOffset - sec.mediaStartOffset
        val rOff = sec.bktrRelocOffset
        val rSize = sec.bktrRelocSize
        val sOff = sec.bktrSubsecOffset
        val sSize = sec.bktrSubsecSize
        val baseOnly = (rOff == 0L && sSize == 0L && sec.bktrSubsecEntries == 0)
        if (rSize < 0x4000L || rSize > 64L * 1024L * 1024L) return null
        if (!baseOnly && (sSize < 0x4000L || sSize > 64L * 1024L * 1024L)) return null
        if (rOff + rSize != sOff || sOff + sSize > secSize) return null

        val secBase = updateNcaAbsOffset + sec.mediaStartOffset
        val rb = readDecryptedSection(updateChannel, secBase + rOff, rOff, rSize.toInt(), sec, bodyKey) ?: return null
        val sb = if (sSize > 0L) {
            readDecryptedSection(updateChannel, secBase + sOff, sOff, sSize.toInt(), sec, bodyKey) ?: return null
        } else null

        val rbb = ByteBuffer.wrap(rb).order(ByteOrder.LITTLE_ENDIAN)
        val nbReloc = rbb.getInt(4)
        val totalSize = rbb.getLong(8)
        if (nbReloc <= 0 || 0x4000L * (nbReloc.toLong() + 1L) > rSize) return null

        data class TmpReloc(val virt: Long, var end: Long, val phys: Long, val isPatch: Boolean)
        val relocs = ArrayList<TmpReloc>(nbReloc * 16)
        for (i in 0 until nbReloc) {
            val bkOff = 0x4000 * (i + 1)
            val ne = rbb.getInt(bkOff + 4)
            val vEnd = rbb.getLong(bkOff + 8)
            if (ne < 0 || ne > (0x3FF0 / 0x14)) return null
            for (j in 0 until ne) {
                val eOff = bkOff + 0x10 + 0x14 * j
                val virt = rbb.getLong(eOff)
                val phys = rbb.getLong(eOff + 8)
                val isPatch = rbb.getInt(eOff + 16) != 0
                val end = if (j + 1 < ne) rbb.getLong(eOff + 0x14) else vEnd
                relocs.add(TmpReloc(virt, end, phys, isPatch))
            }
        }
        if (relocs.isEmpty()) return null
        relocs.sortBy { it.virt }
        for (i in 0 until relocs.size - 1) {
            if (relocs[i].end > relocs[i + 1].virt) relocs[i].end = relocs[i + 1].virt
        }
        relocs[relocs.size - 1].end = totalSize

        if (baseOnly) {
            if (baseHandle == null || relocs.any { it.isPatch }) return null
            return BktrSectionReader(
                updateChannel = updateChannel,
                updateNcaAbsOffset = updateNcaAbsOffset,
                sec = sec,
                bodyKey = bodyKey.copyOf(),
                baseHandle = baseHandle,
                relocVirt = LongArray(relocs.size) { relocs[it].virt },
                relocEnd = LongArray(relocs.size) { relocs[it].end },
                relocPhys = LongArray(relocs.size) { relocs[it].phys },
                relocIsPatch = BooleanArray(relocs.size) { relocs[it].isPatch },
                subOff = LongArray(0),
                subEnd = LongArray(0),
                subCtrVal = IntArray(0),
            )
        }

        if (baseHandle == null && relocs.any { !it.isPatch && it.end > it.virt }) {
            // Update references base RomFS bytes, but base has no RomFS section
            return null
        }

        val sbb = ByteBuffer.wrap(sb!!).order(ByteOrder.LITTLE_ENDIAN)
        val nbSub = sbb.getInt(4)
        val dataEnd = sbb.getLong(8)
        if (nbSub <= 0 || 0x4000L * (nbSub.toLong() + 1L) > sSize) return null
        if (dataEnd != rOff && dataEnd != sOff) return null

        data class TmpSub(val off: Long, var end: Long, val ctrVal: Int)
        val subs = ArrayList<TmpSub>(nbSub * 16 + 1)
        for (i in 0 until nbSub) {
            val bkOff = 0x4000 * (i + 1)
            val ne = sbb.getInt(bkOff + 4)
            if (ne < 0 || ne > 0x3FF) return null
            for (j in 0 until ne) {
                val eOff = bkOff + 0x10 + 0x10 * j
                val off = sbb.getLong(eOff)
                val ctrVal = sbb.getInt(eOff + 0x0C)
                subs.add(TmpSub(off, 0L, ctrVal))
            }
        }
        val sectionCtrLow = ByteBuffer.wrap(sec.sectionCtr).order(ByteOrder.LITTLE_ENDIAN).getInt(0)
        subs.add(TmpSub(dataEnd, secSize, sectionCtrLow))
        subs.sortBy { it.off }
        for (i in 0 until subs.size - 1) {
            subs[i].end = subs[i + 1].off
        }

        return BktrSectionReader(
            updateChannel = updateChannel,
            updateNcaAbsOffset = updateNcaAbsOffset,
            sec = sec,
            bodyKey = bodyKey.copyOf(),
            baseHandle = baseHandle,
            relocVirt = LongArray(relocs.size) { relocs[it].virt },
            relocEnd = LongArray(relocs.size) { relocs[it].end },
            relocPhys = LongArray(relocs.size) { relocs[it].phys },
            relocIsPatch = BooleanArray(relocs.size) { relocs[it].isPatch },
            subOff = LongArray(subs.size) { subs[it].off },
            subEnd = LongArray(subs.size) { subs[it].end },
            subCtrVal = IntArray(subs.size) { subs[it].ctrVal },
        )
    }

    /**
     * Inspects an Update NSP/XCI overlaid on an optional Base NSP/XCI, supporting both
     * BKTR (AES-CTR-Ex, cryptoType == 4) and plain RomFS sections.
     */
    fun inspectUpdateContainer(
        baseChannel: FileChannel?,
        baseFormat: DumpFormat?,
        updateChannel: FileChannel,
        updateFormat: DumpFormat,
        keys: Map<String, ByteArray>,
    ): ContainerSurveyData {
        val plain = inspectContainer(updateChannel, updateFormat, keys, allowSelfBktrFallback = false)
        if (plain.romfsEntries.isNotEmpty()) return plain
        return inspectBktrFallback(
            plain = plain,
            baseChannel = baseChannel,
            baseFormat = baseFormat,
            updateChannel = updateChannel,
            updateFormat = updateFormat,
            keys = keys,
        )
    }

    private fun inspectBktrFallback(
        plain: ContainerSurveyData,
        baseChannel: FileChannel?,
        baseFormat: DumpFormat?,
        updateChannel: FileChannel,
        updateFormat: DumpFormat,
        keys: Map<String, ByteArray>,
    ): ContainerSurveyData {
        val headerKey = keys["header_key"] ?: return plain
        if (headerKey.size != 32) return plain
        val entries = when (updateFormat) {
            DumpFormat.XCI_HEAD -> readXciSecureEntries(updateChannel)
            DumpFormat.NSP_PFS0 -> readPfs0Entries(updateChannel, 0L)
            else -> emptyList()
        }
        if (entries.isEmpty()) return plain
        val tickets = parseTicketsFromContainer(updateChannel, entries)

        val romfsNames = mutableListOf<String>()
        var largestName: String? = null
        var largestSize = -1L
        val diagNotes = mutableListOf<String>()

        for (entry in entries) {
            if (!entry.name.lowercase(Locale.US).endsWith(".nca") || entry.size < 0xC00L) continue
            val encHeader = readBytesAtInternal(updateChannel, entry.absoluteOffset, 0xC00) ?: continue
            val decHeader = decryptNcaHeaderXts(encHeader, headerKey) ?: continue
            val magic = String(decHeader, 0x200, 4, Charsets.US_ASCII)
            if (magic != "NCA3" && magic != "NCA2") continue
            if ((decHeader[0x205].toInt() and 0xFF) != 0) continue

            val bb = ByteBuffer.wrap(decHeader).order(ByteOrder.LITTLE_ENDIAN)
            val updateTitleIdLong = bb.getLong(0x210)
            val expectedBaseTid = updateTitleIdLong and -0x1000L
            val cryptoType1 = decHeader[0x206].toInt() and 0xFF
            val cryptoType2 = decHeader[0x220].toInt() and 0xFF
            val keyGen = maxOf(cryptoType1, cryptoType2).let { if (it > 0) it - 1 else 0 }
            val rightsId = decHeader.copyOfRange(0x230, 0x240)
            val hasRightsId = rightsId.any { it.toInt() != 0 }
            val sections = parseNcaSections(decHeader)
            val bodyKey = resolveBodyKeyForNca(updateChannel, entry.absoluteOffset, decHeader, sections, tickets, keys)
            if (bodyKey == null) {
                diagNotes.add("updKey=missing(rights=$hasRightsId,gen=$keyGen)")
                continue
            }

            for (sec in sections) {
                if (sec.fsType != 0) continue
                if (sec.cryptoType == 4 && sec.hasBktr && sec.romfsSize > 0L) {
                    val baseHandle = if (baseChannel != null && baseFormat != null) {
                        findBaseProgramRomfs(baseChannel, baseFormat, keys, targetBaseTitleId = expectedBaseTid)
                    } else null
                    val bktr = buildBktrReader(updateChannel, entry.absoluteOffset, sec, bodyKey, baseHandle)
                    if (bktr == null) {
                        val baseTag = if (baseHandle != null) {
                            if (baseHandle.sparseReader != null) "sparse" else "plain"
                        } else "none"
                        diagNotes.add("bktr=fail(base=$baseTag,rOff=${sec.bktrRelocOffset},rSz=${sec.bktrRelocSize},sOff=${sec.bktrSubsecOffset},sSz=${sec.bktrSubsecSize},comp=${sec.hasCompression})")
                        continue
                    }
                    val rawReader: (Long, Int) -> ByteArray? = { relOff, len ->
                        bktr.readVirtual(sec.romfsOffset + relOff, len)
                    }
                    val readerFn = wrapCompressedRomfsReader(sec, rawReader)
                    if (readerFn == null) {
                        diagNotes.add("comp=fail(cnt=${sec.compEntryCount},off=${sec.compTableOffset})")
                        continue
                    }
                    val files = readRomfsFileTreeFromReader(
                        reader = readerFn,
                        maxFiles = 2048,
                    )
                    if (files.isEmpty()) {
                        diagNotes.add("romfsTree=0(comp=${sec.hasCompression},romfsOff=${sec.romfsOffset})")
                    }
                    files.forEach { (name, _, size) ->
                        romfsNames.add(name)
                        if (size > largestSize) {
                            largestSize = size
                            largestName = name.trimStart('/')
                        }
                    }
                    if (romfsNames.isNotEmpty()) break
                } else {
                    diagNotes.add("sec(crypto=${sec.cryptoType},bktr=${sec.hasBktr},sparse=${sec.hasSparse},comp=${sec.hasCompression},romfsSz=${sec.romfsSize})")
                }
            }
            if (romfsNames.isNotEmpty()) break
        }

        return if (romfsNames.isNotEmpty()) {
            plain.copy(
                romfsEntries = romfsNames,
                largestRomfsEntry = largestName ?: plain.largestRomfsEntry,
                notes = "${plain.notes}, ${romfsNames.size} patched BKTR RomFS entries",
            )
        } else {
            val diag = if (diagNotes.isNotEmpty()) " [${diagNotes.joinToString("; ")}]" else ""
            plain.copy(notes = "${plain.notes}$diag")
        }
    }

    /**
     * Opens a zero-copy RomfsSession supporting an optional Update NSP/XCI (including BKTR
     * patches and sparse-base games like MLB The Show 26). Falls back cleanly to Base when
     * no Update RomFS is present.
     */
    fun openProgramRomfsSessionWithUpdate(
        baseChannel: FileChannel,
        baseFormat: DumpFormat,
        updateChannel: FileChannel?,
        updateFormat: DumpFormat?,
        keys: Map<String, ByteArray>,
        exefsMainOut: File,
    ): RomfsSession? {
        val isMergedSingleContainer = (updateChannel == null || updateFormat == null)
        val effUpdateChannel = updateChannel ?: baseChannel
        val effUpdateFormat = updateFormat ?: baseFormat
        val headerKey = keys["header_key"] ?: return openProgramRomfsSession(baseChannel, baseFormat, keys, exefsMainOut)
        if (headerKey.size != 32) return openProgramRomfsSession(baseChannel, baseFormat, keys, exefsMainOut)

        val entries = when (effUpdateFormat) {
            DumpFormat.XCI_HEAD -> readXciSecureEntries(effUpdateChannel)
            DumpFormat.NSP_PFS0 -> readPfs0Entries(effUpdateChannel, 0L)
            else -> emptyList()
        }
        val tickets = parseTicketsFromContainer(effUpdateChannel, entries)

        for (entry in entries) {
            if (!entry.name.lowercase(Locale.US).endsWith(".nca") || entry.size < 0xC00L) continue
            val encHeader = readBytesAtInternal(effUpdateChannel, entry.absoluteOffset, 0xC00) ?: continue
            val decHeader = decryptNcaHeaderXts(encHeader, headerKey) ?: continue
            val magic = String(decHeader, 0x200, 4, Charsets.US_ASCII)
            if (magic != "NCA3" && magic != "NCA2") continue
            if ((decHeader[0x205].toInt() and 0xFF) != 0) continue

            val bb = ByteBuffer.wrap(decHeader).order(ByteOrder.LITTLE_ENDIAN)
            val updateTitleIdLong = bb.getLong(0x210)
            val expectedBaseTid = updateTitleIdLong and -0x1000L
            val sections = parseNcaSections(decHeader)
            val bodyKey = resolveBodyKeyForNca(effUpdateChannel, entry.absoluteOffset, decHeader, sections, tickets, keys)
                ?: continue
            if (isMergedSingleContainer && sections.none { it.cryptoType == 4 && it.hasBktr && it.fsType == 0 && it.romfsSize > 0L }) {
                continue
            }
            var exefsModules: List<String> = emptyList()
            var mainExtracted = false
            var bktrSec: NcaSection? = null
            var plainRomfsSec: NcaSection? = null
            var plainRomfsBase = 0L

            for (sec in sections) {
                val secBase = entry.absoluteOffset + sec.mediaStartOffset
                if ((sec.cryptoType == 3 || sec.cryptoType == 1) && sec.fsType == 1 && sec.pfs0Size > 0L && !mainExtracted) {
                    val exefsBase = secBase + sec.pfs0Offset
                    if (extractExefsMain(effUpdateChannel, exefsBase, sec.pfs0Offset, sec, bodyKey, exefsMainOut)) {
                        mainExtracted = true
                        exefsModules = readExefsModuleNames(effUpdateChannel, exefsBase, sec.pfs0Offset, sec, bodyKey)
                    }
                } else if (sec.cryptoType == 4 && sec.hasBktr && sec.fsType == 0 && sec.romfsSize > 0L && bktrSec == null) {
                    bktrSec = sec
                } else if ((sec.cryptoType == 3 || sec.cryptoType == 1) && sec.fsType == 0 && sec.romfsSize > 0L && plainRomfsSec == null) {
                    plainRomfsSec = sec
                    plainRomfsBase = secBase + sec.romfsOffset
                }
            }

            if (bktrSec != null && mainExtracted) {
                val baseHandle = findBaseProgramRomfs(baseChannel, baseFormat, keys, targetBaseTitleId = expectedBaseTid)
                val bktr = buildBktrReader(effUpdateChannel, entry.absoluteOffset, bktrSec, bodyKey, baseHandle)
                if (bktr != null) {
                    val romfsOff = bktrSec.romfsOffset
                    val rawReader: (Long, Int) -> ByteArray? = { relOff, len ->
                        bktr.readVirtual(romfsOff + relOff, len)
                    }
                    val readerFn = wrapCompressedRomfsReader(bktrSec, rawReader)
                    val allFiles = if (readerFn != null) readRomfsFileTreeFromReader(readerFn, maxFiles = 200_000) else emptyList()
                    if (readerFn != null && allFiles.isNotEmpty()) {
                        val index = HashMap<String, Pair<Long, Long>>(allFiles.size)
                        for ((path, relOff, size) in allFiles) {
                            index[path.replace('\\', '/').trimStart('/')] = Pair(relOff, size)
                        }
                        return RomfsSession(
                            channel = effUpdateChannel,
                            romfsBase = 0L,
                            romfsSectionRelOffset = romfsOff,
                            mediaStartOffset = bktrSec.mediaStartOffset,
                            cryptoType = bktrSec.cryptoType,
                            sectionCtr = bktrSec.sectionCtr.copyOf(),
                            bodyKey = bodyKey.copyOf(),
                            fileIndex = index,
                            exefsModules = exefsModules,
                            mainNsoPath = exefsMainOut.absolutePath,
                            customRomfsReader = readerFn,
                        )
                    }
                }
            } else if (plainRomfsSec != null && mainExtracted) {
                val rawReader: (Long, Int) -> ByteArray? = { relOff, len ->
                    readDecryptedSection(effUpdateChannel, plainRomfsBase + relOff, plainRomfsSec.romfsOffset + relOff, len, plainRomfsSec, bodyKey)
                }
                val customReader = if (plainRomfsSec.hasCompression) {
                    wrapCompressedRomfsReader(plainRomfsSec, rawReader)
                } else null
                val allFiles = if (customReader != null) {
                    readRomfsFileTreeFromReader(customReader, maxFiles = 200_000)
                } else {
                    readRomfsFileTree(
                        channel = effUpdateChannel,
                        romfsBase = plainRomfsBase,
                        romfsSectionRelOffset = plainRomfsSec.romfsOffset,
                        sec = plainRomfsSec,
                        bodyKey = bodyKey,
                        maxFiles = 200_000,
                    )
                }
                if (allFiles.isNotEmpty()) {
                    val index = HashMap<String, Pair<Long, Long>>(allFiles.size)
                    for ((path, relOff, size) in allFiles) {
                        index[path.replace('\\', '/').trimStart('/')] = Pair(relOff, size)
                    }
                    return RomfsSession(
                        channel = effUpdateChannel,
                        romfsBase = plainRomfsBase,
                        romfsSectionRelOffset = plainRomfsSec.romfsOffset,
                        mediaStartOffset = plainRomfsSec.mediaStartOffset,
                        cryptoType = plainRomfsSec.cryptoType,
                        sectionCtr = plainRomfsSec.sectionCtr.copyOf(),
                        bodyKey = bodyKey.copyOf(),
                        fileIndex = index,
                        exefsModules = exefsModules,
                        mainNsoPath = exefsMainOut.absolutePath,
                        customRomfsReader = customReader,
                    )
                }
            }
        }
        return openProgramRomfsSession(baseChannel, baseFormat, keys, exefsMainOut)
    }

    fun parseNacp(bytes: ByteArray): NacpInfo? {
        if (bytes.size < 0x3070) return null
        var title = ""
        var publisher = ""
        for (lang in 0 until 16) {
            val base = lang * 0x300
            if (base + 0x300 > bytes.size) break
            val t = readCString(bytes, base, 0x200).trim()
            val p = readCString(bytes, base + 0x200, 0x100).trim()
            if (t.isNotEmpty()) {
                title = t
                publisher = p
                break
            }
        }
        val displayVersion = readCString(bytes, 0x3060, 0x10).trim()
        if (title.isEmpty() && displayVersion.isEmpty()) return null
        return NacpInfo(title = title, publisher = publisher, displayVersion = displayVersion)
    }

    private fun readXciSecureEntries(channel: FileChannel): List<PartitionEntry> {
        val hdr = readBytesAtInternal(channel, 0L, 0x200) ?: return emptyList()
        val magic = String(hdr, 0x100, 4, Charsets.US_ASCII)
        if (magic != "HEAD") return emptyList()
        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        val rootHfs0Offset = bb.getLong(0x130)
        val rootPartitions = readHfs0Entries(channel, rootHfs0Offset)
        val secure = rootPartitions.firstOrNull { it.name.equals("secure", ignoreCase = true) } ?: return emptyList()
        return readHfs0Entries(channel, secure.absoluteOffset)
    }

    private fun readHfs0Entries(channel: FileChannel, baseOffset: Long): List<PartitionEntry> {
        val hdr = readBytesAtInternal(channel, baseOffset, 16) ?: return emptyList()
        if (String(hdr, 0, 4, Charsets.US_ASCII) != "HFS0") return emptyList()
        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        val count = bb.getInt(4)
        val strSize = bb.getInt(8)
        if (count <= 0 || count > 4096 || strSize < 0 || strSize > 2 * 1024 * 1024) return emptyList()

        val tableSize = count * 0x40 + strSize
        val table = readBytesAtInternal(channel, baseOffset + 16L, tableSize) ?: return emptyList()
        val tb = ByteBuffer.wrap(table).order(ByteOrder.LITTLE_ENDIAN)
        val dataBase = baseOffset + 16L + tableSize
        val strBase = count * 0x40

        val out = mutableListOf<PartitionEntry>()
        for (i in 0 until count) {
            val eOff = i * 0x40
            val relOffset = tb.getLong(eOff)
            val size = tb.getLong(eOff + 8)
            val nameOff = tb.getInt(eOff + 16)
            val name = readCString(table, strBase + nameOff, table.size - (strBase + nameOff))
            out.add(PartitionEntry(name = name, absoluteOffset = dataBase + relOffset, size = size))
        }
        return out
    }

    private fun readPfs0Entries(channel: FileChannel, baseOffset: Long): List<PartitionEntry> {
        val hdr = readBytesAtInternal(channel, baseOffset, 16) ?: return emptyList()
        if (String(hdr, 0, 4, Charsets.US_ASCII) != "PFS0") return emptyList()
        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        val count = bb.getInt(4)
        val strSize = bb.getInt(8)
        if (count <= 0 || count > 4096 || strSize < 0 || strSize > 2 * 1024 * 1024) return emptyList()

        val tableSize = count * 0x18 + strSize
        val table = readBytesAtInternal(channel, baseOffset + 16L, tableSize) ?: return emptyList()
        val tb = ByteBuffer.wrap(table).order(ByteOrder.LITTLE_ENDIAN)
        val dataBase = baseOffset + 16L + tableSize
        val strBase = count * 0x18

        val out = mutableListOf<PartitionEntry>()
        for (i in 0 until count) {
            val eOff = i * 0x18
            val relOffset = tb.getLong(eOff)
            val size = tb.getLong(eOff + 8)
            val nameOff = tb.getInt(eOff + 16)
            val name = readCString(table, strBase + nameOff, table.size - (strBase + nameOff))
            out.add(PartitionEntry(name = name, absoluteOffset = dataBase + relOffset, size = size))
        }
        return out
    }

    internal data class RawTicket(
        val rightsIdHex: String,
        val encTitleKey: ByteArray,
        val tikKeyGenRaw: Int,
        val rightsIdKeyGenRaw: Int,
        val titleKeyType: Int,
    )

    internal fun parseRawTicketBytes(tik: ByteArray): RawTicket? {
        if (tik.size < 0x200) return null
        val sigLe = ByteBuffer.wrap(tik, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
        val sigBe = ByteBuffer.wrap(tik, 0, 4).order(ByteOrder.BIG_ENDIAN).int
        val dataOff = when {
            sigLe == 0x00010004 || sigBe == 0x00010004 || sigLe == 0x00010001 || sigBe == 0x00010001 -> 0x140
            sigLe == 0x00010003 || sigBe == 0x00010003 || sigLe == 0x00010000 || sigBe == 0x00010000 -> 0x240
            sigLe == 0x00010005 || sigBe == 0x00010005 || sigLe == 0x00010002 || sigBe == 0x00010002 -> 0x80
            else -> 0x140
        }
        if (tik.size < dataOff + 0x170) return null
        val encTitleKey = tik.copyOfRange(dataOff + 0x40, dataOff + 0x50)
        val titleKeyType = tik[dataOff + 0x141].toInt() and 0xFF
        val tikKeyGenRaw = tik[dataOff + 0x145].toInt() and 0xFF
        val rightsIdBytes = tik.copyOfRange(dataOff + 0x160, dataOff + 0x170)
        val rightsIdHex = bytesToHex(rightsIdBytes).lowercase(Locale.US)
        val rightsIdKeyGenRaw = rightsIdBytes[15].toInt() and 0xFF
        return RawTicket(
            rightsIdHex = rightsIdHex,
            encTitleKey = encTitleKey,
            tikKeyGenRaw = tikKeyGenRaw,
            rightsIdKeyGenRaw = rightsIdKeyGenRaw,
            titleKeyType = titleKeyType,
        )
    }

    private fun parseTicketsFromContainer(
        channel: FileChannel,
        entries: List<PartitionEntry>,
    ): Map<String, RawTicket> {
        val out = mutableMapOf<String, RawTicket>()
        for (e in entries) {
            if (!e.name.lowercase(Locale.US).endsWith(".tik")) continue
            if (e.size < 0x200L || e.size > 0x10000L) continue
            val tik = readBytesAtInternal(channel, e.absoluteOffset, e.size.toInt()) ?: continue
            val parsed = parseRawTicketBytes(tik) ?: continue
            out[parsed.rightsIdHex] = parsed
        }
        return out
    }

    private fun verifyBodyKeyAgainstSections(
        channel: FileChannel,
        ncaAbsOffset: Long,
        sections: List<NcaSection>,
        candidateKey: ByteArray,
    ): Boolean {
        for (sec in sections) {
            if (sec.cryptoType != 3) continue
            val secBase = ncaAbsOffset + sec.mediaStartOffset
            if (sec.fsType == 1 && sec.pfs0Size > 0L) {
                val head = readDecryptedSection(channel, secBase + sec.pfs0Offset, sec.pfs0Offset, 4, sec, candidateKey)
                if (head != null && head.size == 4 && String(head, Charsets.US_ASCII) == "PFS0") {
                    return true
                }
            } else if (sec.fsType == 0 && sec.romfsSize > 0L && !sec.hasSparse && !sec.hasCompression) {
                val head = readDecryptedSection(channel, secBase + sec.romfsOffset, sec.romfsOffset, 8, sec, candidateKey)
                if (head != null && head.size == 8) {
                    val hdrSize = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN).long
                    if (hdrSize == 0x50L) return true
                }
            }
        }
        return false
    }

    private fun resolveBodyKeyForNca(
        channel: FileChannel,
        ncaAbsOffset: Long,
        decHeader: ByteArray,
        sections: List<NcaSection>,
        tickets: Map<String, RawTicket>,
        keys: Map<String, ByteArray>,
    ): ByteArray? {
        val keyAreaIdx = decHeader[0x207].toInt() and 0xFF
        val cryptoType1 = decHeader[0x206].toInt() and 0xFF
        val cryptoType2 = decHeader[0x220].toInt() and 0xFF
        val ncaKeyGen = maxOf(cryptoType1, cryptoType2).let { if (it > 0) it - 1 else 0 }
        val rightsId = decHeader.copyOfRange(0x230, 0x240)
        val hasRightsId = rightsId.any { it.toInt() != 0 }

        if (!hasRightsId) {
            return decryptNcaBodyKey(decHeader, ncaKeyGen, keyAreaIdx, keys)
        }

        val rightsIdHex = bytesToHex(rightsId).lowercase(Locale.US)
        val candidates = mutableListOf<ByteArray>()
        fun addUnique(k: ByteArray?) {
            if (k != null && k.size == 16 && candidates.none { it.contentEquals(k) }) {
                candidates.add(k)
            }
        }

        // 1. Direct pre-decrypted titlekey in keys map (if provided via title.keys / prod.keys)
        addUnique(keys[rightsIdHex])

        // 2. Ticket titlekey decrypted with candidate titlekek revisions (preferring NCA keyGen)
        val tik = tickets[rightsIdHex]
        if (tik != null) {
            val preferredGens = linkedSetOf(
                ncaKeyGen,
                if (tik.tikKeyGenRaw > 0) tik.tikKeyGenRaw - 1 else 0,
                if (tik.rightsIdKeyGenRaw > 0) tik.rightsIdKeyGenRaw - 1 else 0,
                tik.tikKeyGenRaw,
                tik.rightsIdKeyGenRaw,
            )
            for (g in preferredGens) {
                val tkek = keys["titlekek_%02x".format(g)] ?: continue
                addUnique(aesEcbDecrypt(tik.encTitleKey, tkek))
            }
            // Last-resort probe across any remaining loaded titlekek_XX keys for mis-tagged tickets
            keys.entries
                .filter { it.key.startsWith("titlekek_") && it.value.size == 16 }
                .sortedBy { it.key }
                .forEach { (_, tkek) ->
                    addUnique(aesEcbDecrypt(tik.encTitleKey, tkek))
                }
        }

        // 3. Standard key-area fallback (for converted NSPs that left rightsId non-zero)
        addUnique(decryptNcaBodyKey(decHeader, ncaKeyGen, keyAreaIdx, keys))

        if (candidates.isEmpty()) return null
        if (candidates.size == 1) return candidates.first()

        val hasVerifiableCtr = sections.any {
            it.cryptoType == 3 && ((it.fsType == 1 && it.pfs0Size > 0L) || (it.fsType == 0 && it.romfsSize > 0L && !it.hasSparse && !it.hasCompression))
        }
        if (hasVerifiableCtr) {
            for (cand in candidates) {
                if (verifyBodyKeyAgainstSections(channel, ncaAbsOffset, sections, cand)) {
                    return cand
                }
            }
        }
        return candidates.first()
    }

    private fun decryptNcaBodyKey(
        decHeader: ByteArray,
        keyGen: Int,
        keyAreaIdx: Int,
        keys: Map<String, ByteArray>,
    ): ByteArray? {
        val kakPrefix = when (keyAreaIdx) {
            0 -> "key_area_key_application"
            1 -> "key_area_key_ocean"
            2 -> "key_area_key_system"
            else -> "key_area_key_application"
        }
        val kakName = "${kakPrefix}_%02x".format(keyGen)
        val kak = keys[kakName] ?: return null
        val encKeyArea = decHeader.copyOfRange(0x300, 0x340)
        val decKeyArea = aesEcbDecrypt(encKeyArea, kak) ?: return null
        return decKeyArea.copyOfRange(0x20, 0x30)
    }

    private fun parseNcaSections(decHeader: ByteArray): List<NcaSection> {
        val bb = ByteBuffer.wrap(decHeader).order(ByteOrder.LITTLE_ENDIAN)
        val out = mutableListOf<NcaSection>()
        for (i in 0 until 4) {
            val tblOff = 0x240 + i * 0x10
            val startBlk = bb.getInt(tblOff).toLong() and 0xFFFFFFFFL
            val endBlk = bb.getInt(tblOff + 4).toLong() and 0xFFFFFFFFL
            if (endBlk == 0L || endBlk < startBlk) continue

            val fsOff = 0x400 + i * 0x200
            val fsType = decHeader[fsOff + 2].toInt() and 0xFF
            val cryptoType = decHeader[fsOff + 4].toInt() and 0xFF
            val sectionCtr = decHeader.copyOfRange(fsOff + 0x140, fsOff + 0x148)

            var pfs0Offset = 0L
            var pfs0Size = 0L
            var romfsOffset = 0L
            var romfsSize = 0L

            if (fsType == 1) {
                // PFS0 (Hierarchical SHA-256): master_hash(0x08..0x28), block_size(0x28), layer_count(0x2C),
                // hash_table(0x30, 0x38), pfs0_offset(0x40), pfs0_size(0x48)
                pfs0Offset = bb.getLong(fsOff + 0x40)
                pfs0Size = bb.getLong(fsOff + 0x48)
            } else if (fsType == 0) {
                // RomFS (IVFC): magic "IVFC"(0x08), magic_num(0x0C), master_hash_size(0x10),
                // max_layers(0x14), level[i] at 0x18 + 24 * i (offset:u64, size:u64, block_size:u32, pad:u32)
                val ivfcMagic = String(decHeader, fsOff + 0x08, 4, Charsets.US_ASCII)
                val maxLayers = bb.getInt(fsOff + 0x14)
                val levels = maxLayers - 1
                if (ivfcMagic == "IVFC" && levels in 2..6) {
                    val lastLevelOff = fsOff + 0x18 + (levels - 1) * 0x18
                    romfsOffset = bb.getLong(lastLevelOff)
                    romfsSize = bb.getLong(lastLevelOff + 8)
                }
            }

            var hasBktr = false
            var bktrRelocOffset = 0L
            var bktrRelocSize = 0L
            var bktrSubsecOffset = 0L
            var bktrSubsecSize = 0L
            var bktrSubsecEntries = 0
            if (cryptoType == 4 &&
                String(decHeader, fsOff + 0x110, 4, Charsets.US_ASCII) == "BKTR" &&
                String(decHeader, fsOff + 0x130, 4, Charsets.US_ASCII) == "BKTR"
            ) {
                hasBktr = true
                bktrRelocOffset = bb.getLong(fsOff + 0x100)
                bktrRelocSize = bb.getLong(fsOff + 0x108)
                bktrSubsecOffset = bb.getLong(fsOff + 0x120)
                bktrSubsecSize = bb.getLong(fsOff + 0x128)
                bktrSubsecEntries = bb.getInt(fsOff + 0x138)
            }

            var hasSparse = false
            var sparseTableOffset = 0L
            var sparseTableSize = 0L
            var sparseEntryCount = 0
            var sparsePhysBase = 0L
            var sparseGen = 0
            val sparseNonZero = (0x148 until 0x178).any { decHeader[fsOff + it].toInt() != 0 }
            if (sparseNonZero &&
                String(decHeader, fsOff + 0x158, 4, Charsets.US_ASCII) == "BKTR" &&
                bb.getInt(fsOff + 0x15C) == 1
            ) {
                hasSparse = true
                sparseTableOffset = bb.getLong(fsOff + 0x148)
                sparseTableSize = bb.getLong(fsOff + 0x150)
                sparseEntryCount = bb.getInt(fsOff + 0x160)
                sparsePhysBase = bb.getLong(fsOff + 0x168)
                sparseGen = bb.getShort(fsOff + 0x170).toInt() and 0xFFFF
            }

            var hasCompression = false
            var compTableOffset = 0L
            var compTableSize = 0L
            var compEntryCount = 0
            val compNonZero = (0x178 until 0x1A0).any { decHeader[fsOff + it].toInt() != 0 }
            if (compNonZero &&
                String(decHeader, fsOff + 0x188, 4, Charsets.US_ASCII) == "BKTR" &&
                bb.getInt(fsOff + 0x18C) == 1
            ) {
                hasCompression = true
                compTableOffset = bb.getLong(fsOff + 0x178)
                compTableSize = bb.getLong(fsOff + 0x180)
                compEntryCount = bb.getInt(fsOff + 0x190)
            }

            out.add(
                NcaSection(
                    mediaStartOffset = startBlk * 0x200L,
                    mediaEndOffset = endBlk * 0x200L,
                    fsType = fsType,
                    cryptoType = cryptoType,
                    sectionCtr = sectionCtr,
                    pfs0Offset = pfs0Offset,
                    pfs0Size = pfs0Size,
                    romfsOffset = romfsOffset,
                    romfsSize = romfsSize,
                    hasBktr = hasBktr,
                    bktrRelocOffset = bktrRelocOffset,
                    bktrRelocSize = bktrRelocSize,
                    bktrSubsecOffset = bktrSubsecOffset,
                    bktrSubsecSize = bktrSubsecSize,
                    bktrSubsecEntries = bktrSubsecEntries,
                    hasSparse = hasSparse,
                    sparseTableOffset = sparseTableOffset,
                    sparseTableSize = sparseTableSize,
                    sparseEntryCount = sparseEntryCount,
                    sparsePhysBase = sparsePhysBase,
                    sparseGen = sparseGen,
                    hasCompression = hasCompression,
                    compTableOffset = compTableOffset,
                    compTableSize = compTableSize,
                    compEntryCount = compEntryCount,
                )
            )
        }
        return out
    }

    private fun readExefsEntries(
        channel: FileChannel,
        exefsBase: Long,
        exefsSectionRelOffset: Long,
        sec: NcaSection,
        bodyKey: ByteArray,
    ): List<Triple<String, Long, Long>> {
        val hdr = readDecryptedSection(channel, exefsBase, exefsSectionRelOffset, 16, sec, bodyKey) ?: return emptyList()
        if (String(hdr, 0, 4, Charsets.US_ASCII) != "PFS0") return emptyList()
        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        val count = bb.getInt(4)
        val strSize = bb.getInt(8)
        if (count <= 0 || count > 64 || strSize < 0 || strSize > 65536) return emptyList()

        val tableSize = count * 0x18 + strSize
        val table = readDecryptedSection(channel, exefsBase + 16L, exefsSectionRelOffset + 16L, tableSize, sec, bodyKey)
            ?: return emptyList()
        val tb = ByteBuffer.wrap(table).order(ByteOrder.LITTLE_ENDIAN)
        val strBase = count * 0x18
        val dataRel = 16L + tableSize

        val out = mutableListOf<Triple<String, Long, Long>>()
        for (i in 0 until count) {
            val eOff = i * 0x18
            val relOff = tb.getLong(eOff)
            val size = tb.getLong(eOff + 8)
            val nameOff = tb.getInt(eOff + 16)
            val name = readCString(table, strBase + nameOff, table.size - (strBase + nameOff))
            if (name.isNotEmpty()) {
                out.add(Triple(name, dataRel + relOff, size))
            }
        }
        return out
    }

    private fun readExefsModuleNames(
        channel: FileChannel,
        exefsBase: Long,
        exefsSectionRelOffset: Long,
        sec: NcaSection,
        bodyKey: ByteArray,
    ): List<String> {
        val entries = readExefsEntries(channel, exefsBase, exefsSectionRelOffset, sec, bodyKey)
        // Guard against Program NCA Logo partitions (NintendoLogo.png / StartupMovie.gif)
        // being mistaken for ExeFS code modules when ExeFS itself failed to decrypt.
        val hasCodeEntry = entries.any { (name, _, _) ->
            val low = name.lowercase(Locale.US)
            low == "main" || low == "main.npdm" || low == "rtld" || low == "sdk" || low.startsWith("subsdk")
        }
        if (!hasCodeEntry) return emptyList()
        val mods = entries.map { it.first }
            .filter { name ->
                val low = name.lowercase(Locale.US)
                low != "main.npdm" && low != "rtld" && !low.endsWith(".npdm") &&
                    !low.endsWith(".png") && !low.endsWith(".gif") && !low.endsWith(".bmp")
            }
        // Order: main first, then subsdk0..subsdkN, then sdk, then any others
        return mods.sortedWith(
            compareBy<String> {
                when {
                    it == "main" -> 0
                    it.startsWith("subsdk") -> 1
                    it == "sdk" -> 2
                    else -> 3
                }
            }.thenBy { it }
        )
    }

    private fun extractExefsMain(
        channel: FileChannel,
        exefsBase: Long,
        exefsSectionRelOffset: Long,
        sec: NcaSection,
        bodyKey: ByteArray,
        outFile: File,
    ): Boolean {
        val entries = readExefsEntries(channel, exefsBase, exefsSectionRelOffset, sec, bodyKey)
        val main = entries.firstOrNull { it.first == "main" } ?: return false
        val (_, relOff, size) = main
        if (size <= 0L || size > 512L * 1024L * 1024L) return false
        outFile.parentFile?.mkdirs()
        val chunkSize = 1024 * 1024
        var copied = 0L
        FileOutputStream(outFile).use { fos ->
            while (copied < size) {
                val want = minOf(chunkSize.toLong(), size - copied).toInt()
                val buf = readDecryptedSection(
                    channel = channel,
                    fileOffset = exefsBase + relOff + copied,
                    sectionRelOffset = exefsSectionRelOffset + relOff + copied,
                    length = want,
                    sec = sec,
                    bodyKey = bodyKey,
                ) ?: return false
                fos.write(buf)
                copied += buf.size
            }
        }
        if (outFile.length() != size) return false
        // Best-effort extract sibling subsdk* NSOs (<= 48 MiB) so Python can identify and exclude
        // NVIDIA GPU driver modules (NintendoSDK_OpenGL / NintendoSDK_Vulkan) from game.tsv.
        val parentDir = outFile.parentFile
        if (parentDir != null) {
            for ((subName, subRelOff, subSize) in entries) {
                if (!subName.startsWith("subsdk") || subSize <= 0L || subSize > 48L * 1024L * 1024L) continue
                val subOut = File(parentDir, subName)
                runCatching {
                    var subCopied = 0L
                    FileOutputStream(subOut).use { fos ->
                        while (subCopied < subSize) {
                            val want = minOf(chunkSize.toLong(), subSize - subCopied).toInt()
                            val buf = readDecryptedSection(
                                channel = channel,
                                fileOffset = exefsBase + subRelOff + subCopied,
                                sectionRelOffset = exefsSectionRelOffset + subRelOff + subCopied,
                                length = want,
                                sec = sec,
                                bodyKey = bodyKey,
                            ) ?: break
                            fos.write(buf)
                            subCopied += buf.size
                        }
                    }
                    if (subOut.length() != subSize) subOut.delete()
                }.onFailure { subOut.delete() }
            }
        }
        return true
    }

    private fun readMainNsoBuildId(
        channel: FileChannel,
        exefsBase: Long,
        exefsSectionRelOffset: Long,
        sec: NcaSection,
        bodyKey: ByteArray,
    ): String? {
        val entries = readExefsEntries(channel, exefsBase, exefsSectionRelOffset, sec, bodyKey)
        val main = entries.firstOrNull { it.first == "main" } ?: return null
        val (_, relOff, size) = main
        if (size < 0x100L) return null
        val nsoHdr = readDecryptedSection(
            channel,
            exefsBase + relOff,
            exefsSectionRelOffset + relOff,
            0x60,
            sec,
            bodyKey,
        ) ?: return null
        if (String(nsoHdr, 0, 4, Charsets.US_ASCII) != "NSO0") return null
        return bytesToHex(nsoHdr.copyOfRange(0x40, 0x50))
    }

    private fun readMainNpdmIs64Bit(
        channel: FileChannel,
        exefsBase: Long,
        exefsSectionRelOffset: Long,
        sec: NcaSection,
        bodyKey: ByteArray,
    ): Boolean? {
        val entries = readExefsEntries(channel, exefsBase, exefsSectionRelOffset, sec, bodyKey)
        val npdm = entries.firstOrNull { it.first == "main.npdm" } ?: return null
        val (_, relOff, size) = npdm
        if (size < 0x10L) return null
        val hdr = readDecryptedSection(
            channel,
            exefsBase + relOff,
            exefsSectionRelOffset + relOff,
            0x10,
            sec,
            bodyKey,
        ) ?: return null
        if (String(hdr, 0, 4, Charsets.US_ASCII) != "META") return null
        return (hdr[0x0C].toInt() and 0x01) != 0
    }

    private fun readMainNpdmAddressSpaceBits(
        channel: FileChannel,
        exefsBase: Long,
        exefsSectionRelOffset: Long,
        sec: NcaSection,
        bodyKey: ByteArray,
    ): Int? {
        val entries = readExefsEntries(channel, exefsBase, exefsSectionRelOffset, sec, bodyKey)
        val npdm = entries.firstOrNull { it.first == "main.npdm" } ?: return null
        val (_, relOff, size) = npdm
        if (size < 0x10L) return null
        val hdr = readDecryptedSection(
            channel,
            exefsBase + relOff,
            exefsSectionRelOffset + relOff,
            0x10,
            sec,
            bodyKey,
        ) ?: return null
        if (String(hdr, 0, 4, Charsets.US_ASCII) != "META") return null
        return when (((hdr[0x0C].toInt() and 0xFF) ushr 1) and 0x07) {
            3 -> 39
            1 -> 36
            0, 2 -> 32
            else -> null
        }
    }

    /**
     * Sums the uncompressed virtual memory footprint of all NSO0 modules in ExeFS
     * (text/ro/data + bss, page-aligned with a small per-module patch/gate headroom) so
     * profiles for large-module games (exceeding Horizon's 64 MiB default) report an
     * accurate `mem_used` and avoid `SetHeapSize > app_pool` crashes during `nninitStartup`.
     */
    private fun readExefsTotalModuleMemoryBytes(
        channel: FileChannel,
        exefsBase: Long,
        exefsSectionRelOffset: Long,
        sec: NcaSection,
        bodyKey: ByteArray,
    ): Long? {
        val entries = readExefsEntries(channel, exefsBase, exefsSectionRelOffset, sec, bodyKey)
        if (entries.isEmpty()) return null
        var totalBytes = 0L
        var nsoCount = 0
        for ((name, relOff, size) in entries) {
            if (name == "main.npdm" || size < 0x40L) continue
            val hdr = readDecryptedSection(
                channel,
                exefsBase + relOff,
                exefsSectionRelOffset + relOff,
                0x40,
                sec,
                bodyKey,
            ) ?: continue
            if (hdr.size < 0x40 || String(hdr, 0, 4, Charsets.US_ASCII) != "NSO0") continue
            val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
            val textEnd = (bb.getInt(0x14).toLong() and 0xFFFFFFFFL) + (bb.getInt(0x18).toLong() and 0xFFFFFFFFL)
            val roEnd = (bb.getInt(0x24).toLong() and 0xFFFFFFFFL) + (bb.getInt(0x28).toLong() and 0xFFFFFFFFL)
            val dataEnd = (bb.getInt(0x34).toLong() and 0xFFFFFFFFL) +
                (bb.getInt(0x38).toLong() and 0xFFFFFFFFL) +
                (bb.getInt(0x3C).toLong() and 0xFFFFFFFFL)
            val modEnd = maxOf(textEnd, roEnd, dataEnd)
            // Sanity guard against malformed headers (> 512 MiB for a single NSO)
            if (modEnd <= 0L || modEnd > 0x20000000L) continue
            val alignedMod = ((modEnd + 0xFFFL) and -0x1000L) + 0x40000L // +256 KiB gate/patch headroom
            totalBytes += alignedMod
            nsoCount++
        }
        return if (nsoCount > 0 && totalBytes > 0L) totalBytes else null
    }

    /**
     * Walks the RomFS directory and file metadata tables to reconstruct exact full relative paths
     * (e.g., `kowloonVRC_4_14/Content/Paks/kowloonVRC_4_14-Switch.pak`).
     */
    private fun readRomfsFileTree(
        channel: FileChannel,
        romfsBase: Long,
        romfsSectionRelOffset: Long,
        sec: NcaSection,
        bodyKey: ByteArray,
        maxFiles: Int,
    ): List<Triple<String, Long, Long>> {
        return readRomfsFileTreeFromReader(
            reader = { relOff, len ->
                readDecryptedSection(channel, romfsBase + relOff, romfsSectionRelOffset + relOff, len, sec, bodyKey)
            },
            maxFiles = maxFiles,
        )
    }

    private fun readRomfsFileTreeFromReader(
        reader: (Long, Int) -> ByteArray?,
        maxFiles: Int,
    ): List<Triple<String, Long, Long>> {
        val hdr = reader(0L, 0x50) ?: return emptyList()
        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        val hdrLen = bb.getLong(0x00)
        if (hdrLen != 0x50L) return emptyList()

        val dirMetaOff = bb.getLong(0x18)
        val dirMetaSize = bb.getLong(0x20)
        val fileMetaOff = bb.getLong(0x38)
        val fileMetaSize = bb.getLong(0x40)
        val dataOff = bb.getLong(0x48)
        if (fileMetaSize <= 0L || fileMetaSize > 64L * 1024L * 1024L) return emptyList()
        if (dirMetaSize < 0L || dirMetaSize > 32L * 1024L * 1024L) return emptyList()

        val dirBytes = if (dirMetaSize >= 24L) {
            reader(dirMetaOff, dirMetaSize.toInt())
        } else null
        val fileBytes = reader(fileMetaOff, fileMetaSize.toInt()) ?: return emptyList()

        val out = mutableListOf<Triple<String, Long, Long>>()
        if (dirBytes != null && dirBytes.size >= 24) {
            val db = ByteBuffer.wrap(dirBytes).order(ByteOrder.LITTLE_ENDIAN)
            val fb = ByteBuffer.wrap(fileBytes).order(ByteOrder.LITTLE_ENDIAN)
            val seenDirs = HashSet<Int>()
            val seenFiles = HashSet<Int>()
            val none = -1

            fun visitDir(startDirOff: Int, prefix: String, depth: Int) {
                if (depth > 256) return
                var d = startDirOff
                while (d != none && d >= 0 && d + 24 <= dirBytes.size && out.size < maxFiles) {
                    if (!seenDirs.add(d)) break
                    val sib = db.getInt(d + 4)
                    val child = db.getInt(d + 8)
                    val firstFile = db.getInt(d + 12)
                    val nameLen = db.getInt(d + 20)
                    if (nameLen < 0 || nameLen > 512 || d + 24 + nameLen > dirBytes.size) break
                    val label = if (nameLen > 0) String(dirBytes, d + 24, nameLen, Charsets.UTF_8) else ""
                    val here = when {
                        prefix.isNotEmpty() && label.isNotEmpty() -> "$prefix/$label"
                        prefix.isNotEmpty() -> prefix
                        else -> label
                    }
                    var f = firstFile
                    while (f != none && f >= 0 && f + 32 <= fileBytes.size && out.size < maxFiles) {
                        if (!seenFiles.add(f)) break
                        val nxt = fb.getInt(f + 4)
                        val fOff = fb.getLong(f + 8)
                        val fSize = fb.getLong(f + 16)
                        val fnLen = fb.getInt(f + 28)
                        if (fnLen <= 0 || fnLen > 512 || f + 32 + fnLen > fileBytes.size) break
                        val fName = String(fileBytes, f + 32, fnLen, Charsets.UTF_8)
                        val fullPath = if (here.isNotEmpty()) "$here/$fName" else fName
                        out.add(Triple(fullPath, dataOff + fOff, fSize))
                        f = nxt
                    }
                    if (child != none) visitDir(child, here, depth + 1)
                    d = sib
                }
            }

            visitDir(0, "", 0)
            if (out.isNotEmpty()) return out
        }

        // Fallback flat scan if dir table was unavailable
        val mb = ByteBuffer.wrap(fileBytes).order(ByteOrder.LITTLE_ENDIAN)
        var cursor = 0
        while (cursor + 32 <= fileBytes.size && out.size < maxFiles) {
            val fOff = mb.getLong(cursor + 8)
            val fSize = mb.getLong(cursor + 16)
            val nameLen = mb.getInt(cursor + 28)
            if (nameLen <= 0 || nameLen > 512 || cursor + 32 + nameLen > fileBytes.size) break
            val name = String(fileBytes, cursor + 32, nameLen, Charsets.UTF_8)
            out.add(Triple(name, dataOff + fOff, fSize))
            val padded = (nameLen + 3) and 3.inv()
            cursor += 32 + padded
        }
        return out
    }

    private fun readDecryptedSection(
        channel: FileChannel,
        fileOffset: Long,
        sectionRelOffset: Long,
        length: Int,
        sec: NcaSection,
        bodyKey: ByteArray,
    ): ByteArray? {
        val raw = readBytesAtInternal(channel, fileOffset, length) ?: return null
        if (sec.cryptoType == 1) return raw // plaintext
        val absInNca = sec.mediaStartOffset + sectionRelOffset
        return aesCtrDecryptInternal(raw, bodyKey, sec.sectionCtr, absInNca)
    }

    private val aesCtrCipherTls = object : ThreadLocal<Cipher>() {
        override fun initialValue(): Cipher = Cipher.getInstance("AES/CTR/NoPadding")
    }

    internal fun aesCtrDecryptInternal(
        data: ByteArray,
        key: ByteArray,
        sectionCtr: ByteArray,
        ncaOffset: Long,
        keySpec: SecretKeySpec? = null,
    ): ByteArray? {
        return try {
            val blockOffset = ncaOffset ushr 4
            val intraOffset = (ncaOffset and 0xFL).toInt()
            val iv = ByteArray(16)
            for (i in 0 until 8) {
                iv[i] = sectionCtr[7 - i]
            }
            for (i in 0 until 8) {
                iv[15 - i] = ((blockOffset ushr (i * 8)) and 0xFFL).toByte()
            }
            val cipher = aesCtrCipherTls.get() ?: Cipher.getInstance("AES/CTR/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keySpec ?: SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            if (intraOffset == 0) {
                cipher.doFinal(data)
            } else {
                val padded = ByteArray(intraOffset + data.size)
                System.arraycopy(data, 0, padded, intraOffset, data.size)
                val dec = cipher.doFinal(padded)
                dec.copyOfRange(intraOffset, padded.size)
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Standard Nintendo Switch AES-128-XTS NCA header decryption (0x200-byte sectors, big-endian tweak).
     */
    fun decryptNcaHeaderXts(enc: ByteArray, headerKey32: ByteArray): ByteArray? {
        if (enc.size < 0xC00 || headerKey32.size != 32) return null
        val dataKey = headerKey32.copyOfRange(0, 16)
        val tweakKey = headerKey32.copyOfRange(16, 32)
        return try {
            val tweakCipher = Cipher.getInstance("AES/ECB/NoPadding")
            tweakCipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(tweakKey, "AES"))
            val dataCipher = Cipher.getInstance("AES/ECB/NoPadding")
            dataCipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(dataKey, "AES"))

            val out = ByteArray(enc.size)
            val sectorSize = 0x200
            val numSectors = enc.size / sectorSize
            for (sec in 0 until numSectors) {
                val tweakIn = ByteArray(16)
                var s = sec.toLong()
                for (i in 15 downTo 8) {
                    tweakIn[i] = (s and 0xFFL).toByte()
                    s = s ushr 8
                }
                val tweak = tweakCipher.doFinal(tweakIn)
                val secBase = sec * sectorSize
                for (blk in 0 until sectorSize step 16) {
                    val xored = ByteArray(16)
                    for (j in 0 until 16) {
                        xored[j] = (enc[secBase + blk + j].toInt() xor tweak[j].toInt()).toByte()
                    }
                    val dec = dataCipher.doFinal(xored)
                    for (j in 0 until 16) {
                        out[secBase + blk + j] = (dec[j].toInt() xor tweak[j].toInt()).toByte()
                    }
                    gf128MulAlpha(tweak)
                }
            }
            out
        } catch (_: Exception) {
            null
        }
    }

    private fun gf128MulAlpha(tweak: ByteArray) {
        var carry = 0
        for (i in 0 until 16) {
            val b = tweak[i].toInt() and 0xFF
            val nextCarry = (b ushr 7) and 1
            tweak[i] = (((b shl 1) or carry) and 0xFF).toByte()
            carry = nextCarry
        }
        if (carry != 0) {
            tweak[0] = (tweak[0].toInt() xor 0x87).toByte()
        }
    }

    private fun aesEcbDecrypt(data: ByteArray, key: ByteArray): ByteArray? {
        return try {
            val cipher = Cipher.getInstance("AES/ECB/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
            cipher.doFinal(data)
        } catch (_: Exception) {
            null
        }
    }

    internal fun readBytesAtInternal(channel: FileChannel, offset: Long, length: Int): ByteArray? {
        if (offset < 0L || length <= 0) return null
        val buf = ByteBuffer.allocate(length)
        var pos = offset
        while (buf.hasRemaining()) {
            val n = channel.read(buf, pos)
            if (n <= 0) break
            pos += n
        }
        return if (buf.position() == length) buf.array() else null
    }

    private fun readCString(bytes: ByteArray, offset: Int, maxLen: Int): String {
        if (offset < 0 || offset >= bytes.size || maxLen <= 0) return ""
        val end = minOf(bytes.size, offset + maxLen)
        var len = 0
        while (offset + len < end && bytes[offset + len].toInt() != 0) len++
        return String(bytes, offset, len, Charsets.UTF_8)
    }

    private fun bytesToHex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}
