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
) {
    private val lock = Any()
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

        val fileAbsOffset = romfsBase + dataRelOff + offset
        val sectionRel = romfsSectionRelOffset + dataRelOff + offset
        val raw = synchronized(lock) {
            SwitchContainerReader.readBytesAtInternal(channel, fileAbsOffset, clamped)
        } ?: return null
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
    )

    fun inspectContainer(
        channel: FileChannel,
        format: DumpFormat,
        keys: Map<String, ByteArray>,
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

        val titleKeys = parseTitleKeysFromTickets(channel, entries, keys)
        var detectedTid: String? = null
        var nacp: NacpInfo? = null
        var iconBytes: ByteArray? = null
        var mainBuildId: String? = null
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
            val keyAreaIdx = decHeader[0x207].toInt() and 0xFF
            val titleIdLong = bb.getLong(0x210)
            val titleIdHex = "%016X".format(titleIdLong)
            if (contentType == 0 || detectedTid == null) {
                detectedTid = titleIdHex
            }

            val cryptoType1 = decHeader[0x206].toInt() and 0xFF
            val cryptoType2 = decHeader[0x220].toInt() and 0xFF
            val keyGen = maxOf(cryptoType1, cryptoType2).let { if (it > 0) it - 1 else 0 }
            val rightsId = decHeader.copyOfRange(0x230, 0x240)
            val hasRightsId = rightsId.any { it.toInt() != 0 }

            val bodyKey = if (hasRightsId) {
                titleKeys[bytesToHex(rightsId).lowercase(Locale.US)]
            } else {
                decryptNcaBodyKey(decHeader, keyGen, keyAreaIdx, keys)
            } ?: continue

            val sections = parseNcaSections(decHeader)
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
                    if (mainBuildId == null) {
                        mainBuildId = readMainNsoBuildId(channel, exefsBase, sec.pfs0Offset, sec, bodyKey)
                    }
                    if (exefsModules.isEmpty()) {
                        exefsModules = readExefsModuleNames(channel, exefsBase, sec.pfs0Offset, sec, bodyKey)
                    }
                }
                if (contentType == 0 && sec.fsType == 0 && sec.romfsSize > 0L) {
                    val romfsBase = secBase + sec.romfsOffset
                    val files = readRomfsFileTree(channel, romfsBase, sec.romfsOffset, sec, bodyKey, maxFiles = 2048)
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
            if (nacp != null) append(", NACP=${nacp.title}")
            if (iconBytes != null) append(", icon extracted")
        }
        return ContainerSurveyData(
            titleId = detectedTid,
            gameName = nacp?.title?.ifBlank { null },
            displayVersion = nacp?.displayVersion?.ifBlank { null },
            mainBuildId = mainBuildId,
            romfsEntries = romfsNames,
            iconJpegBytes = iconBytes,
            notes = summary,
            exefsModules = exefsModules,
            largestRomfsEntry = largestRomfsName,
        )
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

        val titleKeys = parseTitleKeysFromTickets(channel, entries, keys)
        for (entry in entries) {
            if (!entry.name.lowercase(Locale.US).endsWith(".nca")) continue
            if (entry.size < 0xC00L) continue
            val encHeader = readBytesAtInternal(channel, entry.absoluteOffset, 0xC00) ?: continue
            val decHeader = decryptNcaHeaderXts(encHeader, headerKey) ?: continue
            val magic = String(decHeader, 0x200, 4, Charsets.US_ASCII)
            if (magic != "NCA3" && magic != "NCA2") continue

            val contentType = decHeader[0x205].toInt() and 0xFF
            if (contentType != 0) continue // Program NCA only

            val keyAreaIdx = decHeader[0x207].toInt() and 0xFF
            val cryptoType1 = decHeader[0x206].toInt() and 0xFF
            val cryptoType2 = decHeader[0x220].toInt() and 0xFF
            val keyGen = maxOf(cryptoType1, cryptoType2).let { if (it > 0) it - 1 else 0 }
            val rightsId = decHeader.copyOfRange(0x230, 0x240)
            val hasRightsId = rightsId.any { it.toInt() != 0 }

            val bodyKey = if (hasRightsId) {
                titleKeys[bytesToHex(rightsId).lowercase(Locale.US)]
            } else {
                decryptNcaBodyKey(decHeader, keyGen, keyAreaIdx, keys)
            } ?: continue

            val sections = parseNcaSections(decHeader)
            var exefsModules: List<String> = emptyList()
            var mainExtracted = false
            var romfsSec: NcaSection? = null
            var romfsBase = 0L

            for (sec in sections) {
                if (sec.cryptoType != 3 && sec.cryptoType != 1) continue
                val secBase = entry.absoluteOffset + sec.mediaStartOffset
                if (sec.fsType == 1 && sec.pfs0Size > 0L && !mainExtracted) {
                    val exefsBase = secBase + sec.pfs0Offset
                    val extracted = extractExefsMain(channel, exefsBase, sec.pfs0Offset, sec, bodyKey, exefsMainOut)
                    if (extracted) {
                        mainExtracted = true
                        exefsModules = readExefsModuleNames(channel, exefsBase, sec.pfs0Offset, sec, bodyKey)
                    }
                } else if (sec.fsType == 0 && sec.romfsSize > 0L && romfsSec == null) {
                    romfsSec = sec
                    romfsBase = secBase + sec.romfsOffset
                }
            }

            if (romfsSec != null && mainExtracted) {
                val allFiles = readRomfsFileTree(
                    channel = channel,
                    romfsBase = romfsBase,
                    romfsSectionRelOffset = romfsSec.romfsOffset,
                    sec = romfsSec,
                    bodyKey = bodyKey,
                    maxFiles = 200_000,
                )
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
                    bodyKey = bodyKey.copyOf(),
                    fileIndex = index,
                    exefsModules = exefsModules,
                    mainNsoPath = exefsMainOut.absolutePath,
                )
            }
        }
        return null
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

    private fun parseTitleKeysFromTickets(
        channel: FileChannel,
        entries: List<PartitionEntry>,
        keys: Map<String, ByteArray>,
    ): Map<String, ByteArray> {
        val out = mutableMapOf<String, ByteArray>()
        for (e in entries) {
            if (!e.name.lowercase(Locale.US).endsWith(".tik")) continue
            if (e.size < 0x2C0L || e.size > 0x10000L) continue
            val tik = readBytesAtInternal(channel, e.absoluteOffset, e.size.toInt()) ?: continue
            val encTitleKey = tik.copyOfRange(0x180, 0x190)
            val rightsIdHex = bytesToHex(tik.copyOfRange(0x2A0, 0x2B0)).lowercase(Locale.US)
            val keyGenRaw = tik[0x285].toInt() and 0xFF
            val keyGen = if (keyGenRaw > 0) keyGenRaw - 1 else 0
            val tkekName = "titlekek_%02x".format(keyGen)
            val tkek = keys[tkekName] ?: continue
            val dec = aesEcbDecrypt(encTitleKey, tkek) ?: continue
            out[rightsIdHex] = dec
        }
        return out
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
            if (startBlk == 0L || endBlk <= startBlk) continue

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
        val mods = entries.map { it.first }
            .filter { name ->
                val low = name.lowercase(Locale.US)
                low != "main.npdm" && low != "rtld" && !low.endsWith(".npdm")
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
        return outFile.length() == size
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
        val hdr = readDecryptedSection(channel, romfsBase, romfsSectionRelOffset, 0x50, sec, bodyKey) ?: return emptyList()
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
            readDecryptedSection(channel, romfsBase + dirMetaOff, romfsSectionRelOffset + dirMetaOff, dirMetaSize.toInt(), sec, bodyKey)
        } else null
        val fileBytes = readDecryptedSection(
            channel,
            romfsBase + fileMetaOff,
            romfsSectionRelOffset + fileMetaOff,
            fileMetaSize.toInt(),
            sec,
            bodyKey,
        ) ?: return emptyList()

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
