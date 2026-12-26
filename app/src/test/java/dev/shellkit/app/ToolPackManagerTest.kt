package dev.shellkit.app

import dev.shellkit.app.data.ToolPackManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ToolPackManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun buildZip(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            entries.forEach { (name, data) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    @Test
    fun importsTogglesAndResetsPythonReader() {
        var enabled = emptySet<String>()
        val manager = ToolPackManager(
            packsDir = tempFolder.newFolder("tool_packs"),
            loadEnabledIds = { enabled },
            saveEnabledIds = { enabled = it },
        )

        val imported = manager.importPack("tiger_reader.py", "def read(): pass\n".byteInputStream())
        assertTrue(imported.isSuccess)
        assertEquals(1, manager.activePacks().size)

        manager.setEnabled("tiger_reader.py", false)
        assertEquals(0, manager.activePacks().size)

        val removed = manager.resetToBuiltIn()
        assertEquals(1, removed)
        assertTrue(manager.listPacks().isEmpty())
    }

    @Test
    fun defaultsPointToCanonicalUpstreamRepo() {
        assertEquals("igawa6/peanuts-native", ToolPackManager.DEFAULT_UPSTREAM_REPO)
        assertEquals("dev", ToolPackManager.DEFAULT_UPSTREAM_BRANCH)
    }

    @Test
    fun blocksParentTraversalOnDotDotZipAndDeletePack() {
        val root = tempFolder.newFolder("app_files")
        val sentinel = File(root, "important.txt").apply { writeText("keep") }
        val packsDir = File(root, "tool_packs").apply { mkdirs() }
        val manager = ToolPackManager(packsDir = packsDir)

        val zipBytes = buildZip(mapOf("formats/ssr_test.py" to "def scan(): pass\n".toByteArray()))
        val res = manager.importPack("..zip", zipBytes.inputStream())
        assertTrue(res.isSuccess)
        assertTrue("Sibling file must survive ..zip import", sentinel.exists())
        assertEquals("custom_pack", res.getOrThrow().id)

        assertFalse(manager.deletePack(".."))
        assertFalse(manager.deletePack("../important.txt"))
        assertTrue("Sibling file must survive deletePack traversal", sentinel.exists())
    }

    @Test
    fun blocksZipSlipAndDisallowedExtensions() {
        val manager = ToolPackManager(packsDir = tempFolder.newFolder("secure_packs"))

        val slipZip = buildZip(mapOf("../escape.py" to "print(1)\n".toByteArray()))
        assertTrue(manager.importPack("slip.zip", slipZip.inputStream()).isFailure)

        val badExtZip = buildZip(mapOf("payload.so" to byteArrayOf(1, 2, 3, 4)))
        assertTrue(manager.importPack("bad.zip", badExtZip.inputStream()).isFailure)

        val keysZip = buildZip(mapOf("prod.keys" to "header_key = 00\n".toByteArray()))
        assertTrue(manager.importPack("keys.zip", keysZip.inputStream()).isFailure)
    }
}
