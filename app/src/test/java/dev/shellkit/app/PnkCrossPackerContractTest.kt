package dev.shellkit.app

import dev.shellkit.app.engine.KitExporter
import dev.shellkit.app.engine.PnkBuildSpec
import dev.shellkit.app.engine.PnkInspector
import dev.shellkit.app.engine.PnkPacker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

/**
 * Anti-regression contract tests ensuring PnkPacker, KitExporter.verifyPnkV1Kit,
 * and PnkInspector stay 100% compatible on canonical .pnk v1 archives.
 */
class PnkCrossPackerContractTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sampleShaderMap(): String = """
        # kind: evidence
        package	index	stage	dm_ctl_sha16	source
        paks	0	vs	0123456789abcdef	/Content/Paks/test.pak
        paks	1	ps	fedcba9876543210	/Content/Paks/test.pak
    """.trimIndent() + "\n"

    @Test
    fun pnkPackerArchivePassesAllThreeVerifiers() {
        val out = File(tempFolder.root, "0100F6C00641C000-1.0.14.pnk")
        val spec = PnkBuildSpec(
            titleId = "0100F6C00641C000",
            gameName = "A.O.T. 2",
            gameVersion = "1.0.14",
            buildId = "0102030405060708",
            engineFamily = "koei",
            romfsMarker = "LINKDATA_A.BIN",
            shaderIndexTsv = sampleShaderMap(),
            exefsModules = listOf("main", "sdk"),
            shaderFactsTsv = "# facts\n",
            shaderPairsTsv = "# pairs\n",
            psoPairsTsv = "# pso\n",
            exefsTotalMemoryBytes = 66L * 1024L * 1024L,
        )

        val packRes = PnkPacker.pack(spec, out)
        assertTrue("Pack should succeed: ${packRes.exceptionOrNull()}", packRes.isSuccess)

        val verify1 = PnkPacker.verifyPnk(out)
        assertTrue("PnkPacker.verifyPnk failed: ${verify1.summary}", verify1.passed)

        val verify2 = KitExporter.verifyPnkV1Kit(out)
        assertTrue("KitExporter.verifyPnkV1Kit failed: ${verify2.errors}", verify2.ok)

        val report = out.inputStream().use { PnkInspector.inspect(out.name, it) }
        assertTrue(report.kitTomlValid)
        assertTrue(report.fastOozSplitReady)
        assertEquals("0100F6C00641C000", report.titleId)
        assertEquals(2, report.shaderRowCount)

        // Verify auto-sized mem_used is written for >64 MiB games (66 MiB + 8 MiB cushion = 74 MiB = 0x4A00000)
        ZipFile(out).use { zf ->
            val gameTsv = zf.getInputStream(zf.getEntry("profile/game.tsv")).bufferedReader().readText()
            assertTrue("Expected mem_used override in game.tsv", gameTsv.contains("mem_used\t0x4A00000"))
        }
    }

    @Test
    fun normalFootprintGameOmitsMemUsedOverride() {
        val out = File(tempFolder.root, "0100DC20244AE000-1.0.0.pnk")
        val spec = PnkBuildSpec(
            titleId = "0100DC20244AE000",
            gameName = "Small Game",
            gameVersion = "1.0.0",
            buildId = "1122334455667788",
            engineFamily = "ue4",
            romfsMarker = "test.pak",
            shaderIndexTsv = sampleShaderMap(),
            exefsModules = listOf("main", "sdk"),
            exefsTotalMemoryBytes = 32L * 1024L * 1024L,
        )

        assertTrue(PnkPacker.pack(spec, out).isSuccess)
        ZipFile(out).use { zf ->
            val gameTsv = zf.getInputStream(zf.getEntry("profile/game.tsv")).bufferedReader().readText()
            assertFalse("Small games should not emit mem_used override", gameTsv.contains("mem_used\t"))
        }
    }

    @Test
    fun verifiersRejectCorruptAndNonZipArchivesGracefully() {
        val corrupt = File(tempFolder.root, "corrupt.pnk")
        corrupt.writeBytes("not a zip archive at all".repeat(4).toByteArray())

        val v1 = PnkPacker.verifyPnk(corrupt)
        assertFalse("verifyPnk should reject corrupt archive without throwing", v1.passed)

        val v2 = KitExporter.verifyPnkV1Kit(corrupt)
        assertFalse("verifyPnkV1Kit should reject corrupt archive without throwing", v2.ok)
    }

    @Test
    fun verifiersRejectZipBombExpandingPast64MiB() {
        val bomb = File(tempFolder.root, "bomb.pnk")
        val kitToml = "format = \"pnk/1\"\n".toByteArray(Charsets.UTF_8)
        java.util.zip.ZipOutputStream(bomb.outputStream()).use { zos ->
            val kitEntry = java.util.zip.ZipEntry("kit.toml").apply {
                method = java.util.zip.ZipEntry.STORED
                size = kitToml.size.toLong()
                compressedSize = kitToml.size.toLong()
                crc = java.util.zip.CRC32().apply { update(kitToml) }.value
            }
            zos.putNextEntry(kitEntry)
            zos.write(kitToml)
            zos.closeEntry()

            // Write 65 MiB of zeros (compresses to ~65 KiB on disk, expands past 64 MiB limit)
            zos.putNextEntry(java.util.zip.ZipEntry("profile/game.tsv"))
            val chunk = ByteArray(1024 * 1024)
            repeat(65) { zos.write(chunk) }
            zos.closeEntry()
        }
        assertTrue("Compressed zip bomb should be tiny on disk", bomb.length() < 1024 * 1024)

        val v1 = PnkPacker.verifyPnk(bomb)
        assertFalse("verifyPnk must reject >64 MiB uncompressed payload", v1.passed)

        val v2 = KitExporter.verifyPnkV1Kit(bomb)
        assertFalse("verifyPnkV1Kit must reject >64 MiB uncompressed payload", v2.ok)
    }
}
