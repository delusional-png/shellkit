package dev.shellkit.app

import dev.shellkit.app.data.ToolPackManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ToolPackManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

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
}
