package dev.shellkit.app

import dev.shellkit.app.engine.PnkBuildSpec
import dev.shellkit.app.engine.PnkPacker
import dev.shellkit.app.engine.ShaderExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class PnkPackerTest {

    @Test
    fun packsOfficialPnkV1FormatWithGameTsvAndCanonicalModuleDigests() {
        val dir = Files.createTempDirectory("sk_pnk_v9_test").toFile()
        try {
            val out = File(dir, "0100DC20244AE000-1.0.0.pnk")
            val shaderRes = ShaderExtractor.buildIndexFromRomfsEntries(
                romfsEntries = listOf("Kowloon/Content/Paks/pakchunk0-Switch.pak", "Kowloon/Content/Shaders/base.ushaderbytecode"),
                engineFamily = "ue4",
            )
            assertEquals(2, shaderRes.shaderEntryCount)

            val spec = PnkBuildSpec(
                titleId = "0100DC20244AE000",
                gameName = "Kowloon's Gate Suzaku",
                gameVersion = "v0",
                buildId = "survey-ready",
                engineFamily = "ue4",
                romfsMarker = "pakchunk0-Switch.pak",
                shaderIndexTsv = shaderRes.indexTsv,
            )
            val packed = PnkPacker.pack(spec, out)
            assertTrue(packed.isSuccess)

            val verified = PnkPacker.verifyPnk(out)
            assertTrue(verified.summary, verified.passed)

            ZipFile(out).use { zf ->
                val entries = zf.entries().toList()
                assertEquals("kit.toml", entries.first().name)
                assertEquals(ZipEntry.STORED, entries.first().method)

                val kit = zf.getInputStream(entries.first()).bufferedReader(Charsets.UTF_8).readText()
                assertTrue(kit.startsWith("format = \"pnk/1\""))
                assertTrue(kit.contains("id = \"shellkit/0100dc20244ae000\""))
                assertTrue(kit.contains("title_id = \"0100DC20244AE000\""))
                assertTrue(kit.contains("compat = { sha256 = \""))
                assertTrue(kit.contains("profile = { sha256 = \""))
                assertTrue(kit.contains("shaders = { sha256 = \""))
                assertFalse(kit.contains("\r"))

                val gameTsvEntry = zf.getEntry("profile/game.tsv")
                assertTrue(gameTsvEntry != null)
                val gameTsv = zf.getInputStream(gameTsvEntry).bufferedReader(Charsets.UTF_8).readText()
                assertTrue(gameTsv.contains("title_id\t0100DC20244AE000"))
                assertTrue(gameTsv.contains("shader_note\tKowloon's Gate Suzaku shaders (ue4)"))
                assertTrue(gameTsv.contains("romfs_marker\tpakchunk0-Switch.pak"))

                val runtimeEntry = zf.getEntry("profile/runtime.toml")
                assertTrue(runtimeEntry != null)
                val runtimeText = zf.getInputStream(runtimeEntry).bufferedReader(Charsets.UTF_8).readText()
                assertTrue(runtimeText.contains("mem_reserve = 4294967296"))
                assertTrue(runtimeText.contains("[pacing]"))
                assertTrue(runtimeText.contains("[metadata]"))

                val shaderMap = zf.getEntry("shaders/base/shader_map.tsv")
                assertTrue(shaderMap != null)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun refusesToBuildIncompleteOrEmptyPnk() {
        val dir = Files.createTempDirectory("sk_pnk_empty_test").toFile()
        try {
            val out = File(dir, "empty.pnk")
            val emptyShaders = PnkBuildSpec(
                titleId = "0100DC20244AE000",
                gameName = "Empty Game",
                gameVersion = "1.0.0",
                buildId = "A1B2C3D4E5F60718",
                engineFamily = "ue4",
                romfsMarker = "pakchunk0-Switch.pak",
                shaderIndexTsv = "hash\tname\n",
            )
            assertTrue(PnkPacker.pack(emptyShaders, out).isFailure)

            val missingMarker = PnkBuildSpec(
                titleId = "0100DC20244AE000",
                gameName = "No Marker Game",
                gameVersion = "1.0.0",
                buildId = "A1B2C3D4E5F60718",
                engineFamily = "ue4",
                romfsMarker = null,
                shaderIndexTsv = "hash\tname\nabcdef0123456789\tfoo.pak\n",
            )
            assertTrue(PnkPacker.pack(missingMarker, out).isFailure)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun zeroGameDataGuardRejectsForbiddenFiles() {
        val dir = Files.createTempDirectory("sk_pnk_guard_test").toFile()
        try {
            val out = File(dir, "bad.pnk")
            val spec = PnkBuildSpec(
                titleId = "0100DC20244AE000",
                gameName = "Test",
                gameVersion = "1.0.0",
                buildId = "A1B2C3D4E5F60718",
                engineFamily = "ue4",
                romfsMarker = "pakchunk0-Switch.pak",
                shaderIndexTsv = "hash\tname\nabcdef0123456789\tfoo.pak\n",
                extraFiles = mapOf("profile/prod.keys" to "secret".toByteArray()),
            )
            assertTrue(PnkPacker.pack(spec, out).isFailure)
        } finally {
            dir.deleteRecursively()
        }
    }
}
