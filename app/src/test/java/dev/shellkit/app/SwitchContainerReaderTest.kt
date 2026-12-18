package dev.shellkit.app

import dev.shellkit.app.engine.DumpFormat
import dev.shellkit.app.engine.SwitchContainerReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

class SwitchContainerReaderTest {

    private fun encryptNcaHeaderXts(plain: ByteArray, headerKey32: ByteArray): ByteArray {
        val dataKey = headerKey32.copyOfRange(0, 16)
        val tweakKey = headerKey32.copyOfRange(16, 32)
        val tweakCipher = Cipher.getInstance("AES/ECB/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(tweakKey, "AES"))
        }
        val aesCipher = Cipher.getInstance("AES/ECB/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(dataKey, "AES"))
        }
        val out = ByteArray(plain.size)
        val sectorCount = plain.size / 0x200
        for (sector in 0 until sectorCount) {
            val tweakInput = ByteArray(16)
            var s = sector.toLong()
            for (i in 15 downTo 8) {
                tweakInput[i] = (s and 0xFFL).toByte()
                s = s ushr 8
            }
            val tweak = tweakCipher.doFinal(tweakInput)
            val secBase = sector * 0x200
            for (blk in 0 until 0x200 step 16) {
                val xored = ByteArray(16)
                for (j in 0 until 16) xored[j] = (plain[secBase + blk + j].toInt() xor tweak[j].toInt()).toByte()
                val enc = aesCipher.doFinal(xored)
                for (j in 0 until 16) out[secBase + blk + j] = (enc[j].toInt() xor tweak[j].toInt()).toByte()
                // GF(2^128) mul alpha
                var carry = 0
                for (j in 0 until 16) {
                    val v = tweak[j].toInt() and 0xFF
                    val nextCarry = (v ushr 7) and 1
                    tweak[j] = (((v shl 1) or carry) and 0xFF).toByte()
                    carry = nextCarry
                }
                if (carry != 0) tweak[0] = (tweak[0].toInt() xor 0x87).toByte()
            }
        }
        return out
    }

    private fun buildPfs0(entries: List<Pair<String, ByteArray>>): ByteArray {
        val strBuf = ByteArrayOutputStream()
        val nameOffsets = mutableListOf<Int>()
        for ((name, _) in entries) {
            nameOffsets.add(strBuf.size())
            strBuf.write(name.toByteArray(Charsets.UTF_8))
            strBuf.write(0)
        }
        val strBytes = strBuf.toByteArray()
        val hdr = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        hdr.put("PFS0".toByteArray(Charsets.US_ASCII))
        hdr.putInt(entries.size)
        hdr.putInt(strBytes.size)
        hdr.putInt(0)

        val tbl = ByteBuffer.allocate(entries.size * 24).order(ByteOrder.LITTLE_ENDIAN)
        var off = 0L
        for (i in entries.indices) {
            tbl.putLong(off)
            tbl.putLong(entries[i].second.size.toLong())
            tbl.putInt(nameOffsets[i])
            tbl.putInt(0)
            off += entries[i].second.size.toLong()
        }
        val out = ByteArrayOutputStream()
        out.write(hdr.array())
        out.write(tbl.array())
        out.write(strBytes)
        for ((_, data) in entries) out.write(data)
        return out.toByteArray()
    }

    private fun buildSimpleRomfs(dirName: String, fileName: String, content: ByteArray): ByteArray {
        // Root dir (offset 0, size 24) -> child subDir (offset 24) -> file (offset 0)
        val dirNameBytes = dirName.toByteArray(Charsets.UTF_8)
        val dirPad = (dirNameBytes.size + 3) and 3.inv()
        val dirTable = ByteBuffer.allocate(24 + 24 + dirPad).order(ByteOrder.LITTLE_ENDIAN)
        // Root dir at 0
        dirTable.putInt(0)   // parent
        dirTable.putInt(-1)  // sibling
        dirTable.putInt(24)  // child
        dirTable.putInt(-1)  // firstFile
        dirTable.putInt(-1)  // hash
        dirTable.putInt(0)   // nameLen
        // Subdir at 24
        dirTable.putInt(0)   // parent
        dirTable.putInt(-1)  // sibling
        dirTable.putInt(-1)  // child
        dirTable.putInt(0)   // firstFile
        dirTable.putInt(-1)  // hash
        dirTable.putInt(dirNameBytes.size)
        dirTable.put(dirNameBytes)

        val fileNameBytes = fileName.toByteArray(Charsets.UTF_8)
        val filePad = (fileNameBytes.size + 3) and 3.inv()
        val fileTable = ByteBuffer.allocate(32 + filePad).order(ByteOrder.LITTLE_ENDIAN)
        fileTable.putInt(24) // parent dir
        fileTable.putInt(-1) // sibling
        fileTable.putLong(0L) // data offset
        fileTable.putLong(content.size.toLong())
        fileTable.putInt(-1) // hash
        fileTable.putInt(fileNameBytes.size)
        fileTable.put(fileNameBytes)

        val dirOff = 0x50L
        val dirSize = dirTable.capacity().toLong()
        val fileOff = dirOff + dirSize
        val fileSize = fileTable.capacity().toLong()
        val dataOff = fileOff + fileSize

        val hdr = ByteBuffer.allocate(0x50).order(ByteOrder.LITTLE_ENDIAN)
        hdr.putLong(0x50L)
        hdr.putLong(0L); hdr.putLong(0L)
        hdr.putLong(dirOff); hdr.putLong(dirSize)
        hdr.putLong(0L); hdr.putLong(0L)
        hdr.putLong(fileOff); hdr.putLong(fileSize)
        hdr.putLong(dataOff)

        val out = ByteArrayOutputStream()
        out.write(hdr.array())
        out.write(dirTable.array())
        out.write(fileTable.array())
        out.write(content)
        return out.toByteArray()
    }

    @Test
    fun inspectsNca3WithStandardPfs0AndIvfcOffsets() {
        val headerKey = ByteArray(32) { (it + 1).toByte() }
        val kak00 = ByteArray(16) { (it + 0x10).toByte() }
        val bodyKey = ByteArray(16) { (it + 0x20).toByte() }

        // Plaintext ExeFS PFS0 containing fake `main` NSO with build ID
        val fakeMain = ByteArray(0x100)
        "NSO0".toByteArray(Charsets.US_ASCII).copyInto(fakeMain, 0)
        for (i in 0 until 20) fakeMain[0x40 + i] = (i + 1).toByte()
        val exefs = buildPfs0(listOf("main" to fakeMain, "rtld" to ByteArray(16)))
        val romfs = buildSimpleRomfs("Paks", "game-Switch.pak", "PACKDATA".toByteArray())

        val logoPfs0 = buildPfs0(listOf("NintendoLogo.png" to ByteArray(32)))

        // Build NCA3 with section 0 = ExeFS, section 1 = RomFS, section 2 = Logo PFS0 (no `main`)
        val sec0StartBlk = 6 // 0xC00
        val sec0SizeAligned = ((exefs.size + 0x1FF) / 0x200) * 0x200
        val sec0EndBlk = sec0StartBlk + sec0SizeAligned / 0x200
        val sec1StartBlk = sec0EndBlk
        val sec1SizeAligned = ((romfs.size + 0x1FF) / 0x200) * 0x200
        val sec1EndBlk = sec1StartBlk + sec1SizeAligned / 0x200
        val sec2StartBlk = sec1EndBlk
        val sec2SizeAligned = ((logoPfs0.size + 0x1FF) / 0x200) * 0x200
        val sec2EndBlk = sec2StartBlk + sec2SizeAligned / 0x200

        val ncaPlainHeader = ByteArray(0xC00)
        val hb = ByteBuffer.wrap(ncaPlainHeader).order(ByteOrder.LITTLE_ENDIAN)
        "NCA3".toByteArray(Charsets.US_ASCII).copyInto(ncaPlainHeader, 0x200)
        ncaPlainHeader[0x205] = 0 // Program NCA
        hb.putLong(0x210, 0x0100DC20244AE000L)
        // Encrypt key area with kak00 so decryptNcaBodyKey succeeds
        val plainKeyArea = ByteArray(0x40)
        bodyKey.copyInto(plainKeyArea, 0x20)
        val encKeyArea = Cipher.getInstance("AES/ECB/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(kak00, "AES"))
        }.doFinal(plainKeyArea)
        encKeyArea.copyInto(ncaPlainHeader, 0x300)

        // Section table
        hb.putInt(0x240, sec0StartBlk); hb.putInt(0x244, sec0EndBlk)
        hb.putInt(0x250, sec1StartBlk); hb.putInt(0x254, sec1EndBlk)
        hb.putInt(0x260, sec2StartBlk); hb.putInt(0x264, sec2EndBlk)

        // FS header 0 (ExeFS PFS0 at +0x40)
        val fs0 = 0x400
        ncaPlainHeader[fs0 + 2] = 1 // PFS0
        ncaPlainHeader[fs0 + 3] = 2 // HierarchicalSha256
        ncaPlainHeader[fs0 + 4] = 1 // None (plaintext)
        hb.putLong(fs0 + 0x40, 0L)
        hb.putLong(fs0 + 0x48, exefs.size.toLong())

        // FS header 1 (RomFS IVFC at +0x18 + 24*(levels-1), maxLayers=7 -> levels=6)
        val fs1 = 0x600
        ncaPlainHeader[fs1 + 2] = 0 // RomFS
        ncaPlainHeader[fs1 + 3] = 3 // IVFC
        ncaPlainHeader[fs1 + 4] = 1 // None (plaintext)
        "IVFC".toByteArray(Charsets.US_ASCII).copyInto(ncaPlainHeader, fs1 + 0x08)
        hb.putInt(fs1 + 0x14, 7) // max_layers = 7 => levels = 6 => last level index = 5
        hb.putLong(fs1 + 0x18 + 5 * 0x18, 0L)
        hb.putLong(fs1 + 0x18 + 5 * 0x18 + 8, romfs.size.toLong())

        // FS header 2 (Logo PFS0 — must NOT clobber ExeFS main!)
        val fs2 = 0x800
        ncaPlainHeader[fs2 + 2] = 1 // PFS0
        ncaPlainHeader[fs2 + 3] = 2 // HierarchicalSha256
        ncaPlainHeader[fs2 + 4] = 1 // None (plaintext)
        hb.putLong(fs2 + 0x40, 0L)
        hb.putLong(fs2 + 0x48, logoPfs0.size.toLong())

        val ncaOut = ByteArrayOutputStream()
        ncaOut.write(encryptNcaHeaderXts(ncaPlainHeader, headerKey))
        ncaOut.write(exefs)
        ncaOut.write(ByteArray(sec0SizeAligned - exefs.size))
        ncaOut.write(romfs)
        ncaOut.write(ByteArray(sec1SizeAligned - romfs.size))
        ncaOut.write(logoPfs0)
        ncaOut.write(ByteArray(sec2SizeAligned - logoPfs0.size))

        val nspBytes = buildPfs0(listOf("program.nca" to ncaOut.toByteArray()))
        val tmpDir = Files.createTempDirectory("sk_nca_test").toFile()
        try {
            val nspFile = File(tmpDir, "test.nsp").apply { writeBytes(nspBytes) }
            val keys = mapOf(
                "header_key" to headerKey,
                "key_area_key_application_00" to kak00,
            )
            RandomAccessFile(nspFile, "r").use { raf ->
                val survey = SwitchContainerReader.inspectContainer(raf.channel, DumpFormat.NSP_PFS0, keys)
                assertEquals("0100DC20244AE000", survey.titleId)
                assertTrue("Expected Paks/game-Switch.pak, got ${survey.romfsEntries}", survey.romfsEntries.contains("Paks/game-Switch.pak"))
                assertTrue("Expected ExeFS modules to include main, got ${survey.exefsModules}", survey.exefsModules.contains("main"))
                assertNotNull(survey.mainBuildId)

                val mainOut = File(tmpDir, "main")
                val session = SwitchContainerReader.openProgramRomfsSession(raf.channel, DumpFormat.NSP_PFS0, keys, mainOut)
                assertNotNull(session)
                assertEquals(8L, session!!.fileSize("Paks/game-Switch.pak"))
                assertEquals("PACKDATA", String(session.readRange("Paks/game-Switch.pak", 0L, 8)!!))
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
