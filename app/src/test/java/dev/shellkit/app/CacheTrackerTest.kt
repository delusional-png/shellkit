package dev.shellkit.app

import dev.shellkit.app.data.CacheCategory
import dev.shellkit.app.data.CacheTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CacheTrackerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun clearAllCacheRemovesTempOnlyAndPreservesExportedPnk() {
        val cacheRoot = tempFolder.newFolder("cache")
        val filesRoot = tempFolder.newFolder("files")
        val tracker = CacheTracker(cacheRoot, filesRoot)

        val tempNup = File(tracker.dirFor(CacheCategory.NUP_TEMP), "game.nup").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(4096))
        }
        val shaderTmp = File(tracker.dirFor(CacheCategory.SHADER_WORK), "s.bin").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(1024))
        }
        val exported = File(tracker.dirFor(CacheCategory.EXPORTED_PNK), "0100092021C80000.pnk").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(2048))
        }

        val before = tracker.scan()
        assertEquals(5120L, before.totalCacheBytes)
        assertEquals(2048L, before.totalExportedBytes)

        val freed = tracker.clearAllCache()
        assertEquals(5120L, freed)

        val after = tracker.scan()
        assertEquals(0L, after.totalCacheBytes)
        assertEquals(2048L, after.totalExportedBytes)
        assertTrue(exported.exists())
        assertTrue(!tempNup.exists() && !shaderTmp.exists())
    }
}
