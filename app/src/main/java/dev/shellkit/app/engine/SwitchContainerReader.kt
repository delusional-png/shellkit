package dev.shellkit.app.engine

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
)

/**
 * Streaming, zero-copy reader for raw Switch .xci (HFS0) and .nsp (PFS0) containers.
 * Reads only partition tables, NCA headers, ExeFS/control.nacp/icon metadata, and RomFS
 * file tables directly from a FileChannel using the user's local prod.keys.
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
        val romfsNames = mutableListOf<String>()
        var decryptedNcaCount = 0

        for (entry in entries) {
            if (!entry.name.lowercase(Locale.US).endsWith(".nca")) continue
            if (entry.size < 0xC00L) continue
            val encHeader = readBytesAt(channel, entry.absoluteOffset, 0xC00) ?: continue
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
                if (contentType == 1 && sec.fsType == 0 && sec.romfsSize > 0L) {
                    val romfsBase = secBase + sec.romfsOffset
                    val files = readRomfsFileList(channel, romfsBase, sec.romfsOffset, sec, bodyKey, maxFiles = 64)
                    for ((fname, fOff, fSize) in files) {
                        val lower = fname.lowercase(Locale.US)
                        if (lower == "control.nacp" && fSize >= 0x3000L && nacp == null) {
                            val raw = readDecryptedSection(channel, romfsBase + fOff, sec.romfsOffset + fOff, minOf(fSize, 0x4000L).toInt(), sec, bodyKey)
                            if (raw != null) nacp = parseNacp(raw)
                        } else if (lower.startsWith("icon_") && lower.endsWith(".dat") && fSize in 1024L..524288L && iconBytes == null) {
                            val raw = readDecryptedSection(channel, romfsBase + fOff, sec.romfsOffset + fOff, fSize.toInt(), sec, bodyKey)
                            if (raw != null && raw.size > 4 && raw[0] == 0xFF.toByte() && raw[1] == 0xD8.toByte()) {
                                iconBytes = raw
                            }
                        }
                    }
                }

                // ContentType 0 = Program NCA (ExeFS for main build ID, RomFS for archive markers)
                if (contentType == 0 && sec.fsType == 1 && sec.pfs0Size > 0L && mainBuildId == null) {
                    val exefsBase = secBase + sec.pfs0Offset
                    mainBuildId = readMainNsoBuildId(channel, exefsBase, sec.pfs0Offset, sec, bodyKey)
                }
                if (contentType == 0 && sec.fsType == 0 && sec.romfsSize > 0L) {
                    val romfsBase = secBase + sec.romfsOffset
                    val files = readRomfsFileList(channel, romfsBase, sec.romfsOffset, sec, bodyKey, maxFiles = 512)
                    files.forEach { (name, _, _) -> romfsNames.add(name) }
                }
            }
        }

        val summary = buildString {
            append("Inspected $decryptedNcaCount NCA(s)")
            if (romfsNames.isNotEmpty()) append(", ${romfsNames.size} RomFS entries")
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
        )
    }

    fun parseNacp(bytes: ByteArray): NacpInfo? {
        if (bytes.size < 0x3070) return null
        var title = ""
        var publisher = ""
        for (lang in 0 until 16) {
            val base = lang * 0x300
            val t = readCString(bytes, base, 0x200)
            val p = readCString(bytes, base + 0x200, 0x100)
            if (t.isNotBlank()) {
                title = t
                publisher = p
                break
            }
        }
        val ver = readCString(bytes, 0x3060, 0x10)
        if (title.isBlank()) return null
        return NacpInfo(title = title, publisher = publisher, displayVersion = ver.ifBlank { "v0" })
    }

    private fun readXciSecureEntries(channel: FileChannel): List<PartitionEntry> {
        val header = readBytesAt(channel, 0L, 0x200) ?: return emptyList()
        if (String(header, 0x100, 4, Charsets.US_ASCII) != "HEAD") return emptyList()
        val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val rootHfs0Offset = bb.getLong(0x130)
        val rootParts = readHfs0Entries(channel, rootHfs0Offset)
        val secure = rootParts.firstOrNull { it.name.equals("secure", ignoreCase = true) }
            ?: return rootParts
        return readHfs0Entries(channel, secure.absoluteOffset)
    }

    private fun readHfs0Entries(channel: FileChannel, baseOffset: Long): List<PartitionEntry> {
        val hdr = readBytesAt(channel, baseOffset, 16) ?: return emptyList()
        if (String(hdr, 0, 4, Charsets.US_ASCII) != "HFS0") return emptyList()
        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        bb.int
        val count = bb.int
        val strSize = bb.int
        if (count <= 0 || count > 4096 || strSize <= 0 || strSize > 2 * 1024 * 1024) return emptyList()

        val tableBytes = readBytesAt(channel, baseOffset + 16L, count * 64) ?: return emptyList()
        val strBytes = readBytesAt(channel, baseOffset + 16L + count * 64L, strSize) ?: return emptyList()
        val dataStart = baseOffset + 16L + count * 64L + strSize.toLong()
        val tb = ByteBuffer.wrap(tableBytes).order(ByteOrder.LITTLE_ENDIAN)
        val out = mutableListOf<PartitionEntry>()
        for (i in 0 until count) {
            val pos = i * 64
            val off = tb.getLong(pos)
            val sz = tb.getLong(pos + 8)
            val nameOff = tb.getInt(pos + 16)
            if (nameOff in strBytes.indices) {
                val name = readCString(strBytes, nameOff, strBytes.size - nameOff)
                out.add(PartitionEntry(name, dataStart + off, sz))
            }
        }
        return out
    }

    private fun readPfs0Entries(channel: FileChannel, baseOffset: Long): List<PartitionEntry> {
        val hdr = readBytesAt(channel, baseOffset, 16) ?: return emptyList()
        if (String(hdr, 0, 4, Charsets.US_ASCII) != "PFS0") return emptyList()
        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        bb.int
        val count = bb.int
        val strSize = bb.int
        if (count <= 0 || count > 4096 || strSize <= 0 || strSize > 2 * 1024 * 1024) return emptyList()

        val tableBytes = readBytesAt(channel, baseOffset + 16L, count * 24) ?: return emptyList()
        val strBytes = readBytesAt(channel, baseOffset + 16L + count * 24L, strSize) ?: return emptyList()
        val dataStart = baseOffset + 16L + count * 24L + strSize.toLong()
        val tb = ByteBuffer.wrap(tableBytes).order(ByteOrder.LITTLE_ENDIAN)
        val out = mutableListOf<PartitionEntry>()
        for (i in 0 until count) {
            val pos = i * 24
            val off = tb.getLong(pos)
            val sz = tb.getLong(pos + 8)
            val nameOff = tb.getInt(pos + 16)
            if (nameOff in strBytes.indices) {
                val name = readCString(strBytes, nameOff, strBytes.size - nameOff)
                out.add(PartitionEntry(name, dataStart + off, sz))
            }
        }
        return out
    }

    private fun parseTitleKeysFromTickets(
        channel: FileChannel,
        entries: List<PartitionEntry>,
        keys: Map<String, ByteArray>,
    ): Map<String, ByteArray> {
        val map = mutableMapOf<String, ByteArray>()
        for (e in entries) {
            if (!e.name.lowercase(Locale.US).endsWith(".tik")) continue
            if (e.size < 0x2C0L || e.size > 0x4000L) continue
            val tik = readBytesAt(channel, e.absoluteOffset, e.size.toInt()) ?: continue
            val encTitleKey = tik.copyOfRange(0x180, 0x190)
            val keyGen = (tik[0x285].toInt() and 0xFF).let { if (it > 0) it - 1 else 0 }
            val rightsId = bytesToHex(tik.copyOfRange(0x2A0, 0x2B0)).lowercase(Locale.US)
            val kekName = "titlekek_%02x".format(keyGen)
            val kek = keys[kekName] ?: continue
            val dec = aesEcbDecrypt(encTitleKey, kek) ?: continue
            map[rightsId] = dec
        }
        return map
    }

    private fun decryptNcaBodyKey(
        decHeader: ByteArray,
        keyGen: Int,
        keyAreaIdx: Int,
        keys: Map<String, ByteArray>,
    ): ByteArray? {
        val prefix = when (keyAreaIdx) {
            0 -> "key_area_key_application"
            1 -> "key_area_key_ocean"
            2 -> "key_area_key_system"
            else -> "key_area_key_application"
        }
        val kak = keys["%s_%02x".format(prefix, keyGen)] ?: return null
        val encArea = decHeader.copyOfRange(0x300, 0x340)
        val decArea = aesEcbDecrypt(encArea, kak) ?: return null
        // Slot 2 (bytes 0x20..0x30) is the standard AES-CTR key for NCA sections.
        return decArea.copyOfRange(0x20, 0x30)
    }

    private fun parseNcaSections(decHeader: ByteArray): List<NcaSection> {
        val bb = ByteBuffer.wrap(decHeader).order(ByteOrder.LITTLE_ENDIAN)
        val list = mutableListOf<NcaSection>()
        for (i in 0 until 4) {
            val tblOff = 0x240 + i * 16
            val startBlk = bb.getInt(tblOff).toLong() and 0xFFFFFFFFL
            val endBlk = bb.getInt(tblOff + 4).toLong() and 0xFFFFFFFFL
            if (startBlk == 0L || endBlk <= startBlk) continue

            val fsOff = 0x400 + i * 0x200
            val fsType = decHeader[fsOff + 2].toInt() and 0xFF
            val cryptoType = decHeader[fsOff + 4].toInt() and 0xFF
            val ctr = decHeader.copyOfRange(fsOff + 0x140, fsOff + 0x148)

            // PFS0 superblock (ExeFS) at fsOff + 0x08
            val pfs0Off = bb.getLong(fsOff + 0x08 + 0x38)
            val pfs0Sz = bb.getLong(fsOff + 0x08 + 0x40)

            // IVFC RomFS level 6 offset at fsOff + 0x08 + 0x10 + 5*24 = fsOff + 0x90
            val romfsOff = bb.getLong(fsOff + 0x90)
            val romfsSz = bb.getLong(fsOff + 0x98)

            list.add(
                NcaSection(
                    mediaStartOffset = startBlk * 0x200L,
                    mediaEndOffset = endBlk * 0x200L,
                    fsType = fsType,
                    cryptoType = cryptoType,
                    sectionCtr = ctr,
                    pfs0Offset = pfs0Off,
                    pfs0Size = pfs0Sz,
                    romfsOffset = romfsOff,
                    romfsSize = romfsSz,
                )
            )
        }
        return list
    }

    private fun readMainNsoBuildId(
        channel: FileChannel,
        exefsBase: Long,
        exefsSectionRelOffset: Long,
        sec: NcaSection,
        bodyKey: ByteArray,
    ): String? {
        val hdr = readDecryptedSection(channel, exefsBase, exefsSectionRelOffset, 16, sec, bodyKey) ?: return null
        if (String(hdr, 0, 4, Charsets.US_ASCII) != "PFS0") return null
        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.LITTLE_ENDIAN)
        bb.int
        val count = bb.int
        val strSize = bb.int
        if (count <= 0 || count > 128 || strSize <= 0 || strSize > 65536) return null
        val tableLen = 16 + count * 24 + strSize
        val full = readDecryptedSection(channel, exefsBase, exefsSectionRelOffset, tableLen, sec, bodyKey) ?: return null
        val tb = ByteBuffer.wrap(full).order(ByteOrder.LITTLE_ENDIAN)
        val strBase = 16 + count * 24
        for (i in 0 until count) {
            val pos = 16 + i * 24
            val off = tb.getLong(pos)
            val sz = tb.getLong(pos + 8)
            val nameOff = tb.getInt(pos + 16)
            if (strBase + nameOff >= full.size) continue
            val name = readCString(full, strBase + nameOff, full.size - (strBase + nameOff))
            if (name == "main" && sz >= 0x60L) {
                val nsoHdr = readDecryptedSection(
                    channel,
                    exefsBase + tableLen + off,
                    exefsSectionRelOffset + tableLen + off,
                    0x60,
                    sec,
                    bodyKey,
                ) ?: return null
                if (String(nsoHdr, 0, 4, Charsets.US_ASCII) == "NSO0") {
                    return bytesToHex(nsoHdr.copyOfRange(0x40, 0x60)).lowercase(Locale.US)
                }
            }
        }
        return null
    }

    private fun readRomfsFileList(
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
        val fileMetaOff = bb.getLong(0x38)
        val fileMetaSize = bb.getLong(0x40)
        val dataOff = bb.getLong(0x48)
        if (fileMetaSize <= 0L || fileMetaSize > 4 * 1024 * 1024) return emptyList()

        val metaBytes = readDecryptedSection(
            channel,
            romfsBase + fileMetaOff,
            romfsSectionRelOffset + fileMetaOff,
            minOf(fileMetaSize, 256 * 1024L).toInt(),
            sec,
            bodyKey,
        ) ?: return emptyList()

        val mb = ByteBuffer.wrap(metaBytes).order(ByteOrder.LITTLE_ENDIAN)
        val out = mutableListOf<Triple<String, Long, Long>>()
        var cursor = 0
        while (cursor + 32 <= metaBytes.size && out.size < maxFiles) {
            val fOff = mb.getLong(cursor + 8)
            val fSize = mb.getLong(cursor + 16)
            val nameLen = mb.getInt(cursor + 28)
            if (nameLen <= 0 || nameLen > 512 || cursor + 32 + nameLen > metaBytes.size) break
            val name = String(metaBytes, cursor + 32, nameLen, Charsets.UTF_8)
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
        val raw = readBytesAt(channel, fileOffset, length) ?: return null
        if (sec.cryptoType == 1) return raw // plaintext
        val absInNca = sec.mediaStartOffset + sectionRelOffset
        return aesCtrDecrypt(raw, bodyKey, sec.sectionCtr, absInNca)
    }

    private fun aesCtrDecrypt(data: ByteArray, key: ByteArray, sectionCtr: ByteArray, ncaOffset: Long): ByteArray? {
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
            val cipher = Cipher.getInstance("AES/CTR/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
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
     * Nintendo Switch NCA header AES-128-XTS decryption (0x200-byte sectors, big-endian tweak).
     */
    fun decryptNcaHeaderXts(enc: ByteArray, headerKey32: ByteArray): ByteArray? {
        if (headerKey32.size != 32 || enc.size % 0x200 != 0) return null
        return try {
            val dataKey = SecretKeySpec(headerKey32.copyOfRange(0, 16), "AES")
            val tweakKey = SecretKeySpec(headerKey32.copyOfRange(16, 32), "AES")
            val ecbEnc = Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.ENCRYPT_MODE, tweakKey) }
            val ecbDec = Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.DECRYPT_MODE, dataKey) }

            val out = ByteArray(enc.size)
            val sectors = enc.size / 0x200
            for (sector in 0 until sectors) {
                val tweakIn = ByteArray(16)
                var s = sector.toLong()
                for (i in 15 downTo 8) {
                    tweakIn[i] = (s and 0xFFL).toByte()
                    s = s ushr 8
                }
                val tweak = ecbEnc.doFinal(tweakIn)
                val base = sector * 0x200
                val blk = ByteArray(16)
                for (b in 0 until 0x200 step 16) {
                    for (j in 0 until 16) blk[j] = (enc[base + b + j].toInt() xor tweak[j].toInt()).toByte()
                    val decBlk = ecbDec.doFinal(blk)
                    for (j in 0 until 16) out[base + b + j] = (decBlk[j].toInt() xor tweak[j].toInt()).toByte()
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
            val v = tweak[i].toInt() and 0xFF
            tweak[i] = (((v shl 1) or carry) and 0xFF).toByte()
            carry = (v ushr 7) and 1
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

    private fun readBytesAt(channel: FileChannel, offset: Long, length: Int): ByteArray? {
        if (offset < 0L || length <= 0) return null
        val buf = ByteBuffer.allocate(length)
        var pos = offset
        while (buf.hasRemaining()) {
            val n = channel.read(buf, pos)
            if (n <= 0) break
            pos += n.toLong()
        }
        return if (buf.position() == length) buf.array() else null
    }

    private fun readCString(bytes: ByteArray, offset: Int, maxLen: Int): String {
        val limit = minOf(bytes.size, offset + maxLen)
        var end = offset
        while (end < limit && bytes[end].toInt() != 0) end += 1
        return String(bytes, offset, end - offset, Charsets.UTF_8).trim()
    }

    private fun bytesToHex(bytes: ByteArray): String {
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
