package dev.shellkit.app

import dev.shellkit.app.data.BuildHistoryEntry
import dev.shellkit.app.data.BuildHistoryStore
import dev.shellkit.app.data.KeyVault
import dev.shellkit.app.data.PipelineCheckpoint
import dev.shellkit.app.data.PipelineCheckpointStore
import dev.shellkit.app.data.ProfileRecipeManager
import dev.shellkit.app.engine.DumpInspector
import dev.shellkit.app.engine.SwitchContainerReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class HistoryAndCheckpointTest {

    @Test
    fun historyStorePersistsDeduplicatesAndDeletes() {
        val dir = Files.createTempDirectory("sk_hist_test").toFile()
        try {
            val store = BuildHistoryStore(File(dir, "build_history.tsv"))
            store.addEntry(
                BuildHistoryEntry(
                    id = "1",
                    fileName = "0100092021C80000-v0.pnk",
                    gameName = "Tomb Raider",
                    titleId = "0100092021C80000",
                    gameVersion = "v0",
                    engineFamily = "tiger",
                    sizeBytes = 4096L,
                    builtAtEpochMs = 1000L,
                    iconPath = "/tmp/icon.jpg",
                )
            )
            store.addEntry(
                BuildHistoryEntry(
                    id = "2",
                    fileName = "010038900DFE0000-v0.pnk",
                    gameName = "Edith Finch",
                    titleId = "010038900DFE0000",
                    gameVersion = "v0",
                    engineFamily = "ue4",
                    sizeBytes = 8192L,
                    builtAtEpochMs = 2000L,
                )
            )
            val list = store.listEntries()
            assertEquals(2, list.size)
            assertEquals("Edith Finch", list[0].gameName)
            assertEquals("/tmp/icon.jpg", list[1].iconPath)

            assertTrue(store.removeEntry("2"))
            assertEquals(1, store.listEntries().size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun checkpointStoreSavesLoadsAndClears() {
        val dir = Files.createTempDirectory("sk_cp_test").toFile()
        try {
            val store = PipelineCheckpointStore(File(dir, "cp.properties"))
            assertNull(store.load())

            val cp = PipelineCheckpoint(
                dumpUriString = "content://downloads/test.nup",
                dumpDisplayName = "test.nup",
                dumpSizeBytes = 123456L,
                completedStepIndex = 2,
                titleId = "0100DC20244AE000",
                gameName = "Kowloon's Gate Suzaku",
                gameVersion = "v0",
                engineFamily = "ue4",
                romfsMarker = "pakchunk0.pak",
            )
            store.save(cp)
            val loaded = store.load()
            assertNotNull(loaded)
            assertEquals(2, loaded!!.completedStepIndex)
            assertEquals("0100DC20244AE000", loaded.titleId)
            assertEquals("ue4", loaded.engineFamily)

            store.clear()
            assertNull(store.load())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun titleIdExtractsEvenWhenWrappedInUnderscores() {
        val name = "Kowloon's Gate Suzaku _0100dc20244ae000__v0_.xci"
        val tid = DumpInspector.extractTitleIdFromText(name)
        assertEquals("0100DC20244AE000", tid)

        val survey = DumpInspector.classifyEntries(name, emptyList(), emptyList())
        assertEquals("0100DC20244AE000", survey.titleId)
        assertEquals("Kowloon's Gate Suzaku", survey.gameName)
    }

    @Test
    fun recipeManagerImportsAndMatchesByTitleIdOrMarker() {
        val dir = Files.createTempDirectory("sk_recipe_test").toFile()
        try {
            val mgr = ProfileRecipeManager(dir)
            val content = """
                name = Kowloon's Gate Suzaku
                title_id = 0100DC20244AE000
                engine = custom
                markers = .cpk, data.bin
                fps_target = 30
            """.trimIndent()
            val imported = mgr.importRecipe("kowloon.skrecipe", content)
            assertTrue(imported.isSuccess)

            val byTid = mgr.findMatch("0100DC20244AE000", emptyList())
            assertNotNull(byTid)
            assertEquals("Kowloon's Gate Suzaku", byTid!!.name)

            val byMarker = mgr.findMatch("0100999999999999", listOf("romfs/movie.cpk"))
            assertNotNull(byMarker)
            assertEquals("Kowloon's Gate Suzaku", byMarker!!.name)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun keyVaultLoadsHexKeysAndNacpParsesTitleAndVersion() {
        val keys = KeyVault.parseKeyMap(
            "header_key = 00112233445566778899aabbccddeeff00112233445566778899aabbccddeeff\n" +
                "master_key_00 = 0123456789abcdef0123456789abcdef\n"
        )
        assertEquals(32, keys["header_key"]?.size)
        assertEquals(16, keys["master_key_00"]?.size)

        val nacpBuf = ByteArray(0x4000)
        "Kowloon's Gate Suzaku".toByteArray(Charsets.UTF_8).copyInto(nacpBuf, 0)
        "Jetman".toByteArray(Charsets.UTF_8).copyInto(nacpBuf, 0x200)
        "1.0.2".toByteArray(Charsets.UTF_8).copyInto(nacpBuf, 0x3060)

        val parsed = SwitchContainerReader.parseNacp(nacpBuf)
        assertNotNull(parsed)
        assertEquals("Kowloon's Gate Suzaku", parsed!!.title)
        assertEquals("Jetman", parsed.publisher)
        assertEquals("1.0.2", parsed.displayVersion)
    }
}
