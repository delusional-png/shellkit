package dev.shellkit.app.engine.nsz

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Random
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.spec.SecretKeySpec

class NszCodecTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testHeaderKey = ByteArray(32) { (it * 7 + 3).toByte() }
    private val testKakApp00 = ByteArray(16) { (it * 11 + 5).toByte() }
    private val testBodyKey = ByteArray(16) { (it * 13 + 9).toByte() }
    private val testSectionCtrRaw8 = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08)

    private val testKeys: Map<String, ByteArray> = mapOf(
        "header_key" to testHeaderKey,
        "key_area_key_application_00" to testKakApp00,
    )

    @Test
    fun nspSolidRoundTripIsBitForBitIdentical() {
        val (ncaName, ncaBytes) = buildSyntheticNca(compressibleBytes = 128 * 1024, randomTailBytes = 8 * 1024)
        val cnmtBytes = "tiny metadata nca".toByteArray()
        val origNsp = buildSyntheticNsp(
            listOf(
                ncaName to ncaBytes,
                "0123456789abcdef0123456789abcdef.cnmt.nca" to cnmtBytes,
            )
        )

        val nszFile = File(tempFolder.root, "game.nsz")
        val restoredNsp = File(tempFolder.root, "game_restored.nsp")

        val logs = mutableListOf<String>()
        val compResult = RandomAccessFile(origNsp, "r").use { raf ->
            assertEquals(NszContainerType.NSP, NszCodec.detectFormat(raf.channel, origNsp.name))
            NszCodec.compressNspToNsz(
                inputChannel = raf.channel,
                outputFile = nszFile,
                keys = testKeys,
                options = NszOptions(mode = NszCompressionMode.SOLID, zstdLevel = 3, verifyOutput = true),
                onLog = { logs.add(it) },
            )
        }
        assertTrue("Compress failed: ${compResult.error}", compResult.success)
        assertTrue("Expected START/COMPRESSED/DONE log lines", logs.any { it.contains("START COMPRESS") } && logs.any { it.contains("COMPRESSED ") } && logs.any { it.contains("DONE COMPRESS") })
        assertEquals(1, compResult.compressedNcaCount)
        assertEquals(1, compResult.passthroughEntryCount)
        assertEquals(1, compResult.verifiedNcaCount)
        assertTrue("Expected NSZ (${nszFile.length()}) < NSP (${origNsp.length()})", nszFile.length() < origNsp.length())

        val decompResult = RandomAccessFile(nszFile, "r").use { raf ->
            assertEquals(NszContainerType.NSZ, NszCodec.detectFormat(raf.channel, nszFile.name))
            NszCodec.decompressNszToNsp(
                inputChannel = raf.channel,
                outputFile = restoredNsp,
                options = NszOptions(verifyOutput = true),
            )
        }
        assertTrue("Decompress failed: ${decompResult.error}", decompResult.success)
        assertEquals(1, decompResult.compressedNcaCount)
        assertEquals(1, decompResult.verifiedNcaCount)

        // Compare every entry byte-for-byte
        val origEntries = readAllPfs0Entries(origNsp)
        val restoredEntries = readAllPfs0Entries(restoredNsp)
        assertEquals(origEntries.keys, restoredEntries.keys)
        for ((name, expected) in origEntries) {
            assertArrayEquals("Mismatch on entry $name", expected, restoredEntries[name])
        }
    }

    @Test
    fun nspBlockRoundTripIsBitForBitIdentical() {
        val (ncaName, ncaBytes) = buildSyntheticNca(compressibleBytes = 96 * 1024, randomTailBytes = 32 * 1024)
        val origNsp = buildSyntheticNsp(listOf(ncaName to ncaBytes))

        val nszFile = File(tempFolder.root, "block_game.nsz")
        val restoredNsp = File(tempFolder.root, "block_game_restored.nsp")

        val compResult = RandomAccessFile(origNsp, "r").use { raf ->
            NszCodec.compressNspToNsz(
                inputChannel = raf.channel,
                outputFile = nszFile,
                keys = testKeys,
                options = NszOptions(
                    mode = NszCompressionMode.BLOCK,
                    zstdLevel = 3,
                    blockSizeExponent = 14, // 16 KiB blocks to exercise multi-block + raw fallback
                    verifyOutput = true,
                ),
            )
        }
        assertTrue("Block compress failed: ${compResult.error}", compResult.success)
        assertTrue("Expected NCZBLOCK header in NSZ", nszFile.readBytes().toString(Charsets.ISO_8859_1).contains("NCZBLOCK"))

        val decompResult = RandomAccessFile(nszFile, "r").use { raf ->
            NszCodec.decompressNszToNsp(
                inputChannel = raf.channel,
                outputFile = restoredNsp,
                options = NszOptions(verifyOutput = true),
            )
        }
        assertTrue("Block decompress failed: ${decompResult.error}", decompResult.success)
        assertEquals(1, decompResult.verifiedNcaCount)

        val origEntries = readAllPfs0Entries(origNsp)
        val restoredEntries = readAllPfs0Entries(restoredNsp)
        assertArrayEquals(origEntries[ncaName], restoredEntries[ncaName])
    }

    @Test
    fun xciToXczAndBackPreservesAllPartitionsAndHashes() {
        val (ncaName, ncaBytes) = buildSyntheticNca(compressibleBytes = 64 * 1024, randomTailBytes = 4 * 1024)
        val updateDummy = ByteArray(1024) { 0x5A }
        val normalDummy = ByteArray(1024) { 0x3C }
        val origXci = buildSyntheticXci(
            updateBytes = updateDummy,
            normalBytes = normalDummy,
            secureFiles = listOf(ncaName to ncaBytes),
        )

        for (mode in listOf(NszCompressionMode.SOLID, NszCompressionMode.BLOCK)) {
            val xczFile = File(tempFolder.root, "cart_${mode.name}.xcz")
            val restoredXci = File(tempFolder.root, "cart_${mode.name}_restored.xci")

            val comp = RandomAccessFile(origXci, "r").use { raf ->
                assertEquals(NszContainerType.XCI, NszCodec.detectFormat(raf.channel, origXci.name))
                NszCodec.compressXciToXcz(
                    inputChannel = raf.channel,
                    outputFile = xczFile,
                    keys = testKeys,
                    options = NszOptions(mode = mode, zstdLevel = 3, blockSizeExponent = 14, verifyOutput = true),
                )
            }
            assertTrue("XCI compress ($mode) failed: ${comp.error}", comp.success)
            assertEquals(1, comp.compressedNcaCount)
            assertTrue("Expected XCZ < XCI for $mode", xczFile.length() < origXci.length())

            val decomp = RandomAccessFile(xczFile, "r").use { raf ->
                assertEquals(NszContainerType.XCZ, NszCodec.detectFormat(raf.channel, xczFile.name))
                NszCodec.decompressXczToXci(
                    inputChannel = raf.channel,
                    outputFile = restoredXci,
                    options = NszOptions(verifyOutput = true),
                )
            }
            assertTrue("XCZ decompress ($mode) failed: ${decomp.error}", decomp.success)
            assertEquals(1, decomp.verifiedNcaCount)

            // Verify XCI root HFS0 hash + non-secure partitions + secure NCA bytes
            RandomAccessFile(restoredXci, "r").use { raf ->
                val xciHdr = NszCrypto.readBytesAt(raf.channel, 0L, 0x200)!!
                val bb = ByteBuffer.wrap(xciHdr).order(ByteOrder.LITTLE_ENDIAN)
                val rootOff = bb.getLong(0x130)
                val rootHdrSize = bb.getLong(0x138).toInt()
                val storedRootHash = xciHdr.copyOfRange(0x140, 0x160)
                val actualRootHdr = NszCrypto.readBytesAt(raf.channel, rootOff, rootHdrSize)!!
                assertArrayEquals(storedRootHash, MessageDigest.getInstance("SHA-256").digest(actualRootHdr))

                val rootHfs0 = NszCodec.readHfs0(raf.channel, rootOff)!!
                val upd = rootHfs0.entries.first { it.name == "update" }
                val nrm = rootHfs0.entries.first { it.name == "normal" }
                val sec = rootHfs0.entries.first { it.name == "secure" }
                assertArrayEquals(updateDummy, NszCrypto.readBytesAt(raf.channel, upd.absoluteOffset, upd.size.toInt()))
                assertArrayEquals(normalDummy, NszCrypto.readBytesAt(raf.channel, nrm.absoluteOffset, nrm.size.toInt()))

                val secHfs0 = NszCodec.readHfs0(raf.channel, sec.absoluteOffset)!!
                val restoredNcaEntry = secHfs0.entries.first { it.name == ncaName }
                val restoredNcaBytes = NszCrypto.readBytesAt(raf.channel, restoredNcaEntry.absoluteOffset, restoredNcaEntry.size.toInt())!!
                assertArrayEquals("Secure NCA mismatch in $mode", ncaBytes, restoredNcaBytes)
            }
        }
    }

    @Test
    fun cancellationCleansUpTempFileAndKeepsInputIntact() {
        val (ncaName, ncaBytes) = buildSyntheticNca(compressibleBytes = 32 * 1024, randomTailBytes = 0)
        val origNsp = buildSyntheticNsp(listOf(ncaName to ncaBytes))
        val origHash = MessageDigest.getInstance("SHA-256").digest(origNsp.readBytes())
        val outFile = File(tempFolder.root, "cancelled.nsz")
        val cancelFlag = AtomicBoolean(true)

        val res = RandomAccessFile(origNsp, "r").use { raf ->
            NszCodec.compressNspToNsz(raf.channel, outFile, testKeys, cancelFlag = cancelFlag)
        }
        assertFalse(res.success)
        assertFalse("Output file must not exist after cancel", outFile.exists())
        assertFalse("Temp file must be deleted after cancel", File(outFile.parentFile, "${outFile.name}.tmp").exists())
        assertArrayEquals("Original NSP must remain untouched", origHash, MessageDigest.getInstance("SHA-256").digest(origNsp.readBytes()))
    }

    // -------------------------------------------------------------------------
    // Synthetic Switch container fixtures
    // -------------------------------------------------------------------------

    private fun buildSyntheticNca(compressibleBytes: Int, randomTailBytes: Int): Pair<String, ByteArray> {
        val section0Start = 0x4000L
        val section0Size = compressibleBytes.toLong()
        val section1Start = section0Start + section0Size
        val section1Size = randomTailBytes.toLong()
        val totalSize = (section1Start + section1Size).toInt()

        // Plain NCA header (0x4000 bytes, first 0xC00 encrypted with AES-XTS)
        val plainHdr = ByteArray(0x4000)
        val hb = ByteBuffer.wrap(plainHdr).order(ByteOrder.LITTLE_ENDIAN)
        System.arraycopy("NCA3".toByteArray(Charsets.US_ASCII), 0, plainHdr, 0x200, 4)
        plainHdr[0x206] = 0 // cryptoType1 = 0 -> keyGen 0
        plainHdr[0x207] = 0 // keyAreaIdx = 0 (application)

        // Wrap key area (0x300..0x340): put testBodyKey at +0x20..+0x30
        val plainKeyArea = ByteArray(0x40)
        System.arraycopy(testBodyKey, 0, plainKeyArea, 0x20, 16)
        val encKeyArea = NszCrypto.aesEcbEncrypt(plainKeyArea, testKakApp00)!!
        System.arraycopy(encKeyArea, 0, plainHdr, 0x300, 0x40)

        // Section 0 table entry (0x240): CTR encrypted compressible section
        hb.putInt(0x240, (section0Start / 0x200L).toInt())
        hb.putInt(0x244, ((section0Start + section0Size) / 0x200L).toInt())
        hb.putInt(0x248, 1) // enabled
        // FS header 0 at 0x400
        plainHdr[0x400 + 2] = 0 // RomFS
        plainHdr[0x400 + 4] = 3 // AES-CTR
        System.arraycopy(testSectionCtrRaw8, 0, plainHdr, 0x400 + 0x140, 8)

        // Optional Section 1 (random tail, also CTR)
        if (section1Size > 0L) {
            hb.putInt(0x250, (section1Start / 0x200L).toInt())
            hb.putInt(0x254, ((section1Start + section1Size) / 0x200L).toInt())
            hb.putInt(0x258, 1)
            plainHdr[0x600 + 2] = 1 // PFS0
            plainHdr[0x600 + 4] = 3 // AES-CTR
            System.arraycopy(testSectionCtrRaw8, 0, plainHdr, 0x600 + 0x140, 8)
        }

        val encHdr = NszCrypto.encryptNcaHeaderXts(plainHdr.copyOfRange(0, 0xC00), testHeaderKey)!!
        val fullNca = ByteArray(totalSize)
        System.arraycopy(encHdr, 0, fullNca, 0, 0xC00)
        System.arraycopy(plainHdr, 0xC00, fullNca, 0xC00, 0x4000 - 0xC00)

        // Fill section 0 with highly compressible pattern, then AES-CTR encrypt
        val pattern = "SWITCH_GAME_SHADER_AND_ASSET_BLOCK_0123456789ABCDEF".toByteArray()
        for (i in 0 until compressibleBytes) {
            fullNca[section0Start.toInt() + i] = pattern[i % pattern.size]
        }
        val keySpec = SecretKeySpec(testBodyKey, "AES")
        val nczCtr = NszCrypto.sectionCtrToNczCounter16(testSectionCtrRaw8)
        NszCrypto.aesCtrTransformInPlace(fullNca, section0Start.toInt(), compressibleBytes, keySpec, nczCtr, section0Start)

        if (randomTailBytes > 0) {
            val rng = Random(42L)
            val tail = ByteArray(randomTailBytes).also { rng.nextBytes(it) }
            System.arraycopy(tail, 0, fullNca, section1Start.toInt(), randomTailBytes)
            NszCrypto.aesCtrTransformInPlace(fullNca, section1Start.toInt(), randomTailBytes, keySpec, nczCtr, section1Start)
        }

        val hashHex = NszCrypto.bytesToHex(MessageDigest.getInstance("SHA-256").digest(fullNca)).take(32)
        return "$hashHex.nca" to fullNca
    }

    private fun buildSyntheticNsp(entries: List<Pair<String, ByteArray>>): File {
        val f = File(tempFolder.root, "test_${System.nanoTime()}.nsp")
        val strBaos = ByteArrayOutputStream()
        val nameOffsets = IntArray(entries.size)
        for ((i, pair) in entries.withIndex()) {
            nameOffsets[i] = strBaos.size()
            strBaos.write(pair.first.toByteArray(Charsets.UTF_8))
            strBaos.write(0)
        }
        val rawHdr = 16 + entries.size * 24 + strBaos.size()
        val alignedHdr = (rawHdr + 0x1F) and 0x1F.inv()
        repeat(alignedHdr - rawHdr) { strBaos.write(0) }
        val strTable = strBaos.toByteArray()

        val hb = ByteBuffer.allocate(alignedHdr).order(ByteOrder.LITTLE_ENDIAN)
        hb.put("PFS0".toByteArray(Charsets.US_ASCII))
        hb.putInt(entries.size)
        hb.putInt(strTable.size)
        hb.putInt(0)
        var rel = 0L
        for ((i, pair) in entries.withIndex()) {
            hb.putLong(rel)
            hb.putLong(pair.second.size.toLong())
            hb.putInt(nameOffsets[i])
            hb.putInt(0)
            rel += pair.second.size
        }
        hb.put(strTable)

        f.outputStream().use { out ->
            out.write(hb.array())
            for ((_, data) in entries) out.write(data)
        }
        return f
    }

    private fun buildSyntheticXci(
        updateBytes: ByteArray,
        normalBytes: ByteArray,
        secureFiles: List<Pair<String, ByteArray>>,
    ): File {
        val f = File(tempFolder.root, "test_${System.nanoTime()}.xci")
        val securePartBytes = buildHfs0Blob(secureFiles)
        val rootPartBytes = buildHfs0Blob(
            listOf(
                "update" to updateBytes,
                "normal" to normalBytes,
                "secure" to securePartBytes,
            )
        )
        val rootOffset = 0xF000L
        val preRoot = ByteArray(rootOffset.toInt())
        System.arraycopy("HEAD".toByteArray(Charsets.US_ASCII), 0, preRoot, 0x100, 4)
        val bb = ByteBuffer.wrap(preRoot).order(ByteOrder.LITTLE_ENDIAN)
        bb.putLong(0x130, rootOffset)
        val rootHdrSize = hfs0HeaderSizeOf(rootPartBytes)
        bb.putLong(0x138, rootHdrSize.toLong())
        val rootHash = MessageDigest.getInstance("SHA-256").digest(rootPartBytes.copyOfRange(0, rootHdrSize))
        System.arraycopy(rootHash, 0, preRoot, 0x140, 32)

        f.outputStream().use { out ->
            out.write(preRoot)
            out.write(rootPartBytes)
        }
        return f
    }

    private fun buildHfs0Blob(entries: List<Pair<String, ByteArray>>): ByteArray {
        val strBaos = ByteArrayOutputStream()
        val nameOffsets = IntArray(entries.size)
        for ((i, pair) in entries.withIndex()) {
            nameOffsets[i] = strBaos.size()
            strBaos.write(pair.first.toByteArray(Charsets.UTF_8))
            strBaos.write(0)
        }
        val rawHdr = 16 + entries.size * 64 + strBaos.size()
        val alignedHdr = (rawHdr + 0x1FF) and 0x1FF.inv()
        repeat(alignedHdr - rawHdr) { strBaos.write(0) }
        val strTable = strBaos.toByteArray()

        val hb = ByteBuffer.allocate(alignedHdr).order(ByteOrder.LITTLE_ENDIAN)
        hb.put("HFS0".toByteArray(Charsets.US_ASCII))
        hb.putInt(entries.size)
        hb.putInt(strTable.size)
        hb.putInt(0)
        var rel = 0L
        for ((i, pair) in entries.withIndex()) {
            val data = pair.second
            val hLen = minOf(0x200, data.size)
            val sha = MessageDigest.getInstance("SHA-256").digest(data.copyOfRange(0, hLen))
            hb.putLong(rel)
            hb.putLong(data.size.toLong())
            hb.putInt(nameOffsets[i])
            hb.putInt(hLen)
            hb.putLong(0L)
            hb.put(sha)
            rel += data.size
        }
        hb.put(strTable)

        val out = ByteArrayOutputStream()
        out.write(hb.array())
        for ((_, data) in entries) out.write(data)
        return out.toByteArray()
    }

    private fun hfs0HeaderSizeOf(blob: ByteArray): Int {
        val bb = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN)
        val count = bb.getInt(4)
        val strSize = bb.getInt(8)
        return 16 + count * 64 + strSize
    }

    private fun readAllPfs0Entries(nsp: File): Map<String, ByteArray> {
        val map = linkedMapOf<String, ByteArray>()
        RandomAccessFile(nsp, "r").use { raf ->
            val entries = NszCodec.readPfs0Entries(raf.channel, 0L)
            for (e in entries) {
                map[e.name] = NszCrypto.readBytesAt(raf.channel, e.absoluteOffset, e.size.toInt())!!
            }
        }
        return map
    }
}
