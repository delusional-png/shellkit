package dev.shellkit.app

import dev.shellkit.app.engine.PnkBuildSpec
import dev.shellkit.app.engine.PnkPacker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class PnkPackerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun packsStrictPnkV1WithUncompressedKitTomlAtEntryZero() {
        val out = File(tempFolder.root, "0100092021C80000-v65536.pnk")
        val spec = PnkBuildSpec(
            titleId = "0100092021C80000",
            gameName = "Tomb Raider: Definitive Edition",
            gameVersion = "v65536",
            buildId = "2a4a71e176daa3566d7551d8165473c7",
            engineFamily = "tiger",
            romfsMarker = "Priority0.001.tiger",
            shaderIndexTsv = "path\tsize\tengine\n",
        )

        val packed = PnkPacker.pack(spec, out)
        assertTrue(packed.isSuccess)
        assertTrue(out.exists())

        ZipFile(out).use { zf ->
            val first = zf.entries().nextElement()
            assertEquals("kit.toml", first.name)
            assertEquals(ZipEntry.STORED, first.method)
        }

        val verified = PnkPacker.verifyPnk(out)
        assertTrue(verified.summary, verified.passed)
    }

    @Test
    fun blocksForbiddenGameDataAndKeysOnPack() {
        val out = File(tempFolder.root, "bad.pnk")
        val spec = PnkBuildSpec(
            titleId = "0100092021C80000",
            gameName = "Bad Kit",
            gameVersion = "v0",
            buildId = "abc",
            engineFamily = "unity",
            romfsMarker = null,
            shaderIndexTsv = "path\tsize\tengine\n",
            extraFiles = mapOf("profile/prod.keys" to "secret".toByteArray()),
        )
        val res = PnkPacker.pack(spec, out)
        assertTrue(res.isFailure)
    }

    @Test
    fun failsVerificationWhenModulePayloadIsTampered() {
        val out = File(tempFolder.root, "orig.pnk")
        val spec = PnkBuildSpec(
            titleId = "0100092021C80000",
            gameName = "Tamper Test",
            gameVersion = "v0",
            buildId = "abc",
            engineFamily = "ue4",
            romfsMarker = null,
            shaderIndexTsv = "path\tsize\tengine\n",
        )
        assertTrue(PnkPacker.pack(spec, out).isSuccess)

        val tampered = File(tempFolder.root, "tampered.pnk")
        ZipFile(out).use { src ->
            ZipOutputStream(FileOutputStream(tampered)).use { dst ->
                for (e in src.entries().toList()) {
                    val bytes = if (e.name == "profile/runtime.toml") {
                        "tampered\n".toByteArray()
                    } else {
                        src.getInputStream(e).readBytes()
                    }
                    val copy = ZipEntry(e.name).apply {
                        method = e.method
                        if (method == ZipEntry.STORED) {
                            size = bytes.size.toLong()
                            compressedSize = bytes.size.toLong()
                            crc = e.crc
                        }
                    }
                    dst.putNextEntry(copy)
                    dst.write(bytes)
                    dst.closeEntry()
                }
            }
        }

        val check = PnkPacker.verifyPnk(tampered)
        assertFalse(check.passed)
    }
}
