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

        // Verify auto-sized mem_used is written for >64 MiB games
        ZipFile(out).use { zf ->
            val gameTsv = zf.getInputStream(zf.getEntry("profile/game.tsv")).bufferedReader().readText()
            assertTrue("Expected mem_used override in game.tsv", gameTsv.contains("mem_used\t0x4400000"))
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
}
