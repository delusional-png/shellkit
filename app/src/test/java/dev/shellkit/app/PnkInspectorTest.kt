package dev.shellkit.app

import dev.shellkit.app.engine.PnkBuildSpec
import dev.shellkit.app.engine.PnkInspector
import dev.shellkit.app.engine.PnkPacker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class PnkInspectorTest {
    @Test
    fun inspectsValidPnkV1AndDetectsFastOozSplitReadiness() {
        val dir = Files.createTempDirectory("sk_inspect_test").toFile()
        try {
            val out = File(dir, "0100DC20244AE000-1.0.0.pnk")
            val shaderMap = """
                # kind: evidence
                package	index	stage	dm_ctl_sha16	source
                paks	0	vs	0123456789abcdef	/Content/Paks/test.pak
                paks	1	ps	fedcba9876543210	/Content/Paks/test.pak
            """.trimIndent() + "\n"
            val spec = PnkBuildSpec(
                titleId = "0100DC20244AE000",
                gameName = "Kowloon's Gate Suzaku",
                gameVersion = "1.0.0",
                buildId = "0102030405060708",
                engineFamily = "ue4",
                romfsMarker = "test.pak",
                shaderIndexTsv = shaderMap,
                exefsModules = listOf("main", "subsdk0", "sdk"),
                shaderFactsTsv = "# facts\n",
                shaderPairsTsv = "# pairs\n",
                psoPairsTsv = "# pso\n",
            )
            assertTrue(PnkPacker.pack(spec, out).isSuccess)

            val report = out.inputStream().use { PnkInspector.inspect(out.name, it) }
            assertTrue(report.kitTomlValid)
            assertTrue(report.hasProfileShaderMap)
            assertTrue(report.fastOozSplitReady)
            assertEquals("0100DC20244AE000", report.titleId)
            assertEquals(2, report.shaderRowCount)
            assertEquals(listOf("main", "subsdk0", "sdk"), report.exefsModules)
        } finally {
            dir.deleteRecursively()
        }
    }
}
