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
        assertTrue(text.contains("App: ShellKit"))
        assertTrue(text.contains("Device:"))
        assertTrue(logFile.exists() && logFile.length() > 0L)
    }

    @Test
    fun recordCrashWritesDedicatedCrashLogAndAppendsToActiveRun() {
        val dir = tempFolder.newFolder("crash_logs")
        val logger = BuildLogger(dir)
        val runFile = logger.startNewRun("MLBTheShow26")
        logger.log(LogLevel.INFO, "shader_split", "stage: reading files")

        val crashFile = logger.recordCrash("uncaught", "OutOfMemoryError from /storage/emulated/0/test.nsp")
        assertTrue(crashFile.exists() && crashFile.name.startsWith("crash-"))
        val crashText = crashFile.readText(Charsets.UTF_8)
        assertTrue(crashText.contains("App: ShellKit"))
        assertTrue(crashText.contains("Device:"))
        assertTrue(crashText.contains("OutOfMemoryError"))
        assertTrue(crashText.contains("[LOCAL_PATH]"))
        assertTrue(crashText.contains("stage: reading files"))
        assertTrue(runFile.readText(Charsets.UTF_8).contains("OutOfMemoryError"))
        assertTrue(logger.listSavedLogs().any { it.fileName == crashFile.name })
    }
}
