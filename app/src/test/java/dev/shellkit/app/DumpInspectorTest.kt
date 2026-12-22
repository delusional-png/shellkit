package dev.shellkit.app

import dev.shellkit.app.engine.DumpFormat
import dev.shellkit.app.engine.DumpInspector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DumpInspectorTest {

    private fun buildSyntheticPfs0(entries: List<Pair<String, ByteArray>>): ByteArray {
        val strBuf = ByteArrayOutputStream()
        val nameOffsets = mutableListOf<Int>()
        for ((name, _) in entries) {
            nameOffsets.add(strBuf.size())
            strBuf.write(name.toByteArray(Charsets.UTF_8))
            strBuf.write(0)
        }
        val strBytes = strBuf.toByteArray()

        val header = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        header.put("PFS0".toByteArray(Charsets.US_ASCII))
        header.putInt(entries.size)
        header.putInt(strBytes.size)
        header.putInt(0)

        val table = ByteBuffer.allocate(entries.size * 24).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 0L
        for (i in entries.indices) {
            val data = entries[i].second
            table.putLong(offset)
            table.putLong(data.size.toLong())
            table.putInt(nameOffsets[i])
            table.putInt(0)
            offset += data.size.toLong()
        }

        val out = ByteArrayOutputStream()
        out.write(header.array())
        out.write(table.array())
        out.write(strBytes)
        for ((_, data) in entries) out.write(data)
        return out.toByteArray()
    }

    private fun sha256Prefix32(bytes: ByteArray): String {
        val d = MessageDigest.getInstance("SHA-256").digest(bytes)
        return d.joinToString("") { "%02x".format(it) }.take(32)
    }

    @Test
    fun verifiesValidPfs0NcaSha256() {
        val payload = "valid-switch-nca-payload".toByteArray()
        val ncaName = "${sha256Prefix32(payload)}.nca"
        val nsp = buildSyntheticPfs0(listOf(ncaName to payload))

        val report = DumpInspector.verifyIntegrity(
            fileName = "TombRaider [0100092021C80000].nsp",
            fileSizeBytes = nsp.size.toLong(),
            inputStream = ByteArrayInputStream(nsp),
        )
        assertEquals(DumpFormat.NSP_PFS0, report.format)
        assertTrue(report.passed)
        assertEquals("0100092021C80000", report.detectedTitleId)
        assertEquals(1, report.ncaResults.size)
        assertTrue(report.ncaResults[0].passed)
    }

    @Test
    fun detectsCorruptNcaByteFlip() {
        val payload = "valid-switch-nca-payload".toByteArray()
        val ncaName = "${sha256Prefix32(payload)}.nca"
        val corrupted = payload.copyOf().also { it[0] = (it[0].toInt() xor 0xFF).toByte() }
        val nsp = buildSyntheticPfs0(listOf(ncaName to corrupted))

        val report = DumpInspector.verifyIntegrity(
            fileName = "Broken.nsp",
            fileSizeBytes = nsp.size.toLong(),
            inputStream = ByteArrayInputStream(nsp),
        )
        assertFalse(report.passed)
        assertEquals(1, report.ncaResults.size)
        assertFalse(report.ncaResults[0].passed)
    }

    @Test
    fun flagsNszCompressedPayload() {
        val nsp = buildSyntheticPfs0(listOf("abcdef0123456789abcdef0123456789.ncz" to ByteArray(16)))
        val report = DumpInspector.verifyIntegrity("Game.nsp", nsp.size.toLong(), ByteArrayInputStream(nsp))
        assertEquals(DumpFormat.NSZ_COMPRESSED, report.format)
        assertFalse(report.passed)
    }

    @Test
    fun surveysNupAndAppliesCustomToolPackGate() {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("base/exefs/main"))
            zos.write(ByteArray(8))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("update/65536/romfs/Priority0.001.tiger"))
            zos.write(ByteArray(8))
            zos.closeEntry()
        }
        val tigerSurvey = DumpInspector.surveyNupArchive(
            "TombRaider [0100092021C80000].nup",
            ByteArrayInputStream(baos.toByteArray()),
            emptyList(),
        )
        assertEquals("tiger", tigerSurvey.engineFamily)
        assertEquals("v65536", tigerSurvey.gameVersion)
        assertTrue(tigerSurvey.supported)

        val unsupported = DumpInspector.classifyEntries(
            "MysteryGame [0100111122220000].nup",
            listOf("base/romfs/data.mysterypack"),
            emptyList(),
        )
        assertFalse(unsupported.supported)

        val unlockedByPack = DumpInspector.classifyEntries(
            "MysteryGame [0100111122220000].nup",
            listOf("base/romfs/data.mysterypack"),
            listOf("mystery_reader.py"),
        )
        assertTrue(unlockedByPack.supported)
        assertEquals("data.mysterypack", unlockedByPack.romfsMarker)

        val nintendoSzs = DumpInspector.classifyEntries(
            "Miitopia [01003DA010E8A000].xci",
            listOf("cmn/eft/battle.ptcl.szs", "cmn/evfl/evfl_mimic_common.sarc"),
            listOf("uepak-v12-lz4-fix-v2"),
        )
        assertTrue(nintendoSzs.supported)
        assertEquals("nintendo", nintendoSzs.engineFamily)
        assertEquals("cmn/eft/battle.ptcl.szs", nintendoSzs.romfsMarker)

        val customDecryptedWithPack = DumpInspector.classifyEntries(
            "CustomGame [0100222233334444].xci",
            listOf("data/archive_00.bin"),
            listOf("uepak-v12-lz4-fix-v2"),
        )
        assertTrue(customDecryptedWithPack.supported)
        assertEquals("data/archive_00.bin", customDecryptedWithPack.romfsMarker)
    }
}
