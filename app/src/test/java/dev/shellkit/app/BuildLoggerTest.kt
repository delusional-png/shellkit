package dev.shellkit.app

import dev.shellkit.app.data.BuildLogger
import dev.shellkit.app.data.LogLevel
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BuildLoggerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun redactsKeysAndLocalPathsAndWritesLogFile() {
        val dir = tempFolder.newFolder("logs")
        val logger = BuildLogger(dir)
        val logFile = logger.startNewRun("TombRaider")

        logger.log(
            LogLevel.INFO,
            "keys",
            "Loaded header_key = 0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef from /storage/emulated/0/Download/prod.keys"
        )
        logger.log(LogLevel.ERROR, "shader", "Missing reader for TitleID 0100092021C80000")

        val text = logger.exportText()
        assertFalse(text.contains("0123456789abcdef"))
        assertFalse(text.contains("/storage/emulated/0"))
        assertTrue(text.contains("[REDACTED_KEY]"))
        assertTrue(text.contains("[LOCAL_PATH]"))
        assertTrue(text.contains("0100092021C80000"))
        assertTrue(logFile.exists() && logFile.length() > 0L)
    }
}
