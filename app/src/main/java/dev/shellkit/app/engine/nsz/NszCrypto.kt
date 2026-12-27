package dev.shellkit.app.engine.nsz

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Isolated Nintendo Switch NCA/Ticket crypto helpers for NSZ/XCZ compression & decompression.
 * Kept completely separate from SwitchContainerReader so existing .pnk / shader pipelines
 * are never affected.
 */
internal object NszCrypto {

    const val NCA_HEADER_SIZE = 0x4000
    const val NCA_ENCRYPTED_HEADER_READ_SIZE = 0xC00

    data class NcaSectionInfo(
        val index: Int,
        val mediaStartOffset: Long,
        val mediaEndOffset: Long,
        val fsType: Int,
        val cryptoType: Int,
        val sectionCtrRaw8: ByteArray,
        val hasSparse: Boolean,
        val hasCompression: Boolean,
        val pfs0Offset: Long,
        val pfs0Size: Long,
        val romfsOffset: Long,
        val romfsSize: Long,
    )

    data class RawTicket(
        val rightsIdHex: String,
        val encTitleKey: ByteArray,
        val tikKeyGenRaw: Int,
        val rightsIdKeyGenRaw: Int,
    )

    private val aesCtrTls = object : ThreadLocal<Cipher>() {
        override fun initialValue(): Cipher = Cipher.getInstance("AES/CTR/NoPadding")
    }

    /**
     * Converts NCA FS-header 8-byte little-endian sectionCtr into the 16-byte NCZSECTN cryptoCounter
     * (first 8 bytes = big-endian upper 64 bits of CTR IV, last 8 bytes = 0).
     */
    fun sectionCtrToNczCounter16(sectionCtrRaw8: ByteArray): ByteArray {
        val out = ByteArray(16)
        for (i in 0 until 8) {
            out[i] = sectionCtrRaw8[7 - i]
        }
        return out
    }

    /**
     * Transforms `data[offset .. offset+length)` in place with Nintendo Switch AES-128-CTR.
     * Because CTR mode is symmetric XOR, this serves as both decrypt (compress) and encrypt (decompress).
     * `nczCounter16` must have the big-endian upper 64-bit counter in bytes 0..7.
     */
    fun aesCtrTransformInPlace(
        data: ByteArray,
        offset: Int,
        length: Int,
        keySpec: SecretKeySpec,
        nczCounter16: ByteArray,
        ncaByteOffset: Long,
    ) {
        if (length <= 0) return
        val blockOffset = ncaByteOffset ushr 4
        val intraOffset = (ncaByteOffset and 0xFL).toInt()
        val iv = ByteArray(16)
        System.arraycopy(nczCounter16, 0, iv, 0, 8)
        for (i in 0 until 8) {
            iv[15 - i] = ((blockOffset ushr (i * 8)) and 0xFFL).toByte()
        }
        val cipher = aesCtrTls.get() ?: Cipher.getInstance("AES/CTR/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, keySpec, IvParameterSpec(iv))
        if (intraOffset == 0) {
            cipher.doFinal(data, offset, length, data, offset)
        } else {
            val padded = ByteArray(intraOffset + length)
            System.arraycopy(data, offset, padded, intraOffset, length)
            val out = cipher.doFinal(padded)
            System.arraycopy(out, intraOffset, data, offset, length)
        }
    }

    fun decryptNcaHeaderXts(enc: ByteArray, headerKey32: ByteArray): ByteArray? =
        xtsTransform(enc, headerKey32, encrypt = false)

    fun encryptNcaHeaderXts(plain: ByteArray, headerKey32: ByteArray): ByteArray? =
        xtsTransform(plain, headerKey32, encrypt = true)

    private fun xtsTransform(input: ByteArray, headerKey32: ByteArray, encrypt: Boolean): ByteArray? {
        if (input.size < NCA_ENCRYPTED_HEADER_READ_SIZE || headerKey32.size != 32) return null
        val dataKey = headerKey32.copyOfRange(0, 16)
        val tweakKey = headerKey32.copyOfRange(16, 32)
        return try {
            val tweakCipher = Cipher.getInstance("AES/ECB/NoPadding")
            tweakCipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(tweakKey, "AES"))
            val dataCipher = Cipher.getInstance("AES/ECB/NoPadding")
            dataCipher.init(if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, SecretKeySpec(dataKey, "AES"))

            val out = ByteArray(input.size)
            val sectorSize = 0x200
            val numSectors = input.size / sectorSize
            val xored = ByteArray(16)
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
                    for (j in 0 until 16) {
                        xored[j] = (input[secBase + blk + j].toInt() xor tweak[j].toInt()).toByte()
                    }
                    val transformed = dataCipher.doFinal(xored)
                    for (j in 0 until 16) {
                        out[secBase + blk + j] = (transformed[j].toInt() xor tweak[j].toInt()).toByte()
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

    fun aesEcbDecrypt(data: ByteArray, key: ByteArray): ByteArray? = try {
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"))
        cipher.doFinal(data)
    } catch (_: Exception) {
        null
    }

    fun aesEcbEncrypt(data: ByteArray, key: ByteArray): ByteArray? = try {
        val cipher = Cipher.getInstance("AES/ECB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        cipher.doFinal(data)
    } catch (_: Exception) {
        null
    }

    fun parseNcaSections(decHeader: ByteArray): List<NcaSectionInfo> {
        if (decHeader.size < NCA_ENCRYPTED_HEADER_READ_SIZE) return emptyList()
        val bb = ByteBuffer.wrap(decHeader).order(ByteOrder.LITTLE_ENDIAN)
        val out = mutableListOf<NcaSectionInfo>()
        for (i in 0 until 4) {
            val tblOff = 0x240 + i * 0x10
            val startBlk = bb.getInt(tblOff).toLong() and 0xFFFFFFFFL
            val endBlk = bb.getInt(tblOff + 4).toLong() and 0xFFFFFFFFL
            val enabled = bb.getInt(tblOff + 8)
            if (enabled == 0 || endBlk <= startBlk) continue

            val fsHdrOff = 0x400 + i * 0x200
            val fsType = decHeader[fsHdrOff + 2].toInt() and 0xFF
            val cryptoType = decHeader[fsHdrOff + 4].toInt() and 0xFF
            val sectionCtrRaw8 = decHeader.copyOfRange(fsHdrOff + 0x140, fsHdrOff + 0x148)

            // Sparse info at +0x148 (magic "BKTR" / non-zero generation) and Compression info at +0x178
            val sparseMagic = String(decHeader, fsHdrOff + 0x148 + 0x10, 4, Charsets.US_ASCII)
            val hasSparse = sparseMagic == "BKTR" || bb.getLong(fsHdrOff + 0x148 + 8) != 0L
            val compMagic = String(decHeader, fsHdrOff + 0x178 + 0x10, 4, Charsets.US_ASCII)
            val hasCompression = compMagic == "BKTR" || bb.getLong(fsHdrOff + 0x178 + 8) != 0L

            var pfs0Offset = 0L
            var pfs0Size = 0L
            var romfsOffset = 0L
            var romfsSize = 0L
            if (fsType == 1) {
                pfs0Offset = bb.getLong(fsHdrOff + 0x08 + 0x38)
                pfs0Size = bb.getLong(fsHdrOff + 0x08 + 0x40)
            } else if (fsType == 0) {
                val lv6Off = fsHdrOff + 0x08 + 0x10 + 5 * 0x18
                romfsOffset = bb.getLong(lv6Off)
                romfsSize = bb.getLong(lv6Off + 8)
            }

            out.add(
                NcaSectionInfo(
                    index = i,
                    mediaStartOffset = startBlk * 0x200L,
                    mediaEndOffset = endBlk * 0x200L,
                    fsType = fsType,
                    cryptoType = cryptoType,
                    sectionCtrRaw8 = sectionCtrRaw8,
                    hasSparse = hasSparse,
                    hasCompression = hasCompression,
                    pfs0Offset = pfs0Offset,
                    pfs0Size = pfs0Size,
                    romfsOffset = romfsOffset,
                    romfsSize = romfsSize,
                )
            )
        }
        return out.sortedBy { it.mediaStartOffset }
    }

    fun parseRawTicketBytes(tik: ByteArray): RawTicket? {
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
        val tikKeyGenRaw = tik[dataOff + 0x145].toInt() and 0xFF
        val rightsIdBytes = tik.copyOfRange(dataOff + 0x160, dataOff + 0x170)
        val rightsIdHex = bytesToHex(rightsIdBytes)
        val rightsIdKeyGenRaw = rightsIdBytes[15].toInt() and 0xFF
        return RawTicket(
            rightsIdHex = rightsIdHex,
            encTitleKey = encTitleKey,
            tikKeyGenRaw = tikKeyGenRaw,
            rightsIdKeyGenRaw = rightsIdKeyGenRaw,
        )
    }

    fun resolveBodyKeyForNca(
        channel: FileChannel,
        ncaAbsOffset: Long,
        decHeader: ByteArray,
        sections: List<NcaSectionInfo>,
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

        val rightsIdHex = bytesToHex(rightsId)
        val candidates = mutableListOf<ByteArray>()
        fun addUnique(k: ByteArray?) {
            if (k != null && k.size == 16 && candidates.none { it.contentEquals(k) }) {
                candidates.add(k)
            }
        }

        addUnique(keys[rightsIdHex])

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
                val tkek = keys["titlekek_%02x".format(Locale.US, g)] ?: continue
                addUnique(aesEcbDecrypt(tik.encTitleKey, tkek))
            }
            keys.entries
                .filter { it.key.startsWith("titlekek_") && it.value.size == 16 }
                .sortedBy { it.key }
                .forEach { (_, tkek) -> addUnique(aesEcbDecrypt(tik.encTitleKey, tkek)) }
        }

        addUnique(decryptNcaBodyKey(decHeader, ncaKeyGen, keyAreaIdx, keys))

        if (candidates.isEmpty()) return null
        if (candidates.size == 1) return candidates.first()

        val hasVerifiableCtr = sections.any {
            it.cryptoType == 3 && !it.hasSparse && !it.hasCompression &&
                ((it.fsType == 1 && it.pfs0Size > 0L) || (it.fsType == 0 && it.romfsSize > 0L))
        }
        if (hasVerifiableCtr) {
            for (cand in candidates) {
                if (verifyBodyKey(channel, ncaAbsOffset, sections, cand)) {
                    return cand
                }
            }
        }
        return candidates.first()
    }

    private fun verifyBodyKey(
        channel: FileChannel,
        ncaAbsOffset: Long,
        sections: List<NcaSectionInfo>,
        candidateKey: ByteArray,
    ): Boolean {
        val keySpec = SecretKeySpec(candidateKey, "AES")
        for (sec in sections) {
            if (sec.cryptoType != 3 || sec.hasSparse || sec.hasCompression) continue
            val nczCtr = sectionCtrToNczCounter16(sec.sectionCtrRaw8)
            if (sec.fsType == 1 && sec.pfs0Size > 0L) {
                val ncaOff = sec.mediaStartOffset + sec.pfs0Offset
                val raw = readBytesAt(channel, ncaAbsOffset + ncaOff, 4) ?: continue
                aesCtrTransformInPlace(raw, 0, raw.size, keySpec, nczCtr, ncaOff)
                if (String(raw, Charsets.US_ASCII) == "PFS0") return true
            } else if (sec.fsType == 0 && sec.romfsSize > 0L) {
                val ncaOff = sec.mediaStartOffset + sec.romfsOffset
                val raw = readBytesAt(channel, ncaAbsOffset + ncaOff, 8) ?: continue
                aesCtrTransformInPlace(raw, 0, raw.size, keySpec, nczCtr, ncaOff)
                val hdrSize = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).long
                if (hdrSize == 0x50L) return true
            }
        }
        return false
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
        val kak = keys["${kakPrefix}_%02x".format(Locale.US, keyGen)] ?: return null
        val encKeyArea = decHeader.copyOfRange(0x300, 0x340)
        val decKeyArea = aesEcbDecrypt(encKeyArea, kak) ?: return null
        return decKeyArea.copyOfRange(0x20, 0x30)
    }

    fun readBytesAt(channel: FileChannel, offset: Long, length: Int): ByteArray? {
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

    fun bytesToHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(Locale.US, it) }
}
