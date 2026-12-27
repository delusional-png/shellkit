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

    @Test
    fun redactsAdditionalAndroidPathsContentUrisAndKeyContextHex() {
        val raw = "Reading /data/user/0/dev.shellkit.app/files/vault, /sdcard/Games/a.nsp, " +
            "/mnt/media_rw/1234-5678/dump.xci, content://com.android.externalstorage.documents/tree/primary%3AGames " +
            "master_key 0123456789abcdef0123456789abcdef for TitleID 0100F6C00641C000"
        val clean = BuildLogger.redactSensitive(raw)
        assertFalse(clean.contains("/data/user/0"))
        assertFalse(clean.contains("/sdcard/"))
        assertFalse(clean.contains("/mnt/media_rw/"))
        assertFalse(clean.contains("content://"))
        assertFalse(clean.contains("0123456789abcdef0123456789abcdef"))
        assertTrue(clean.contains("[LOCAL_PATH]"))
        assertTrue(clean.contains("[CONTENT_URI]"))
        assertTrue(clean.contains("[REDACTED]"))
        assertTrue("16-char Switch Title ID should remain intact", clean.contains("0100F6C00641C000"))
    }

    @Test
    fun redactsExternalDumpFilenamesWhilePreservingInternalEntries() {
        val dir = tempFolder.newFolder("dump_redact_logs")
        val logger = BuildLogger(dir)
        val runFile = logger.startNewRun("Outlast 2 [0100DE70085E8000] [v0] EXAMPLE.COM.nsp")
        logger.log(
            LogLevel.INFO,
            "crypto",
            "Update inspected: Outlast 2 Update [0100DE70085E8000] [v65536].nsp | internal: 0c8283ded86abcab7ea72a2964076cec.nca, /Content/Paks/pakchunk0-Switch.pak, game.tsv"
        )
        logger.log(LogLevel.INFO, "cart", "Source: My Dump [0100000000010000].xci -> LINKDATA_A.BIN")

        val text = logger.exportText()
        assertFalse("External NSP filename must not appear in log file name", runFile.name.contains("EXAMPLE", ignoreCase = true))
        assertFalse("External base NSP filename must be redacted", text.contains("EXAMPLE.COM"))
        assertFalse("External update NSP filename must be redacted", text.contains("Outlast 2 Update"))
        assertFalse("External XCI filename must be redacted", text.contains("My Dump"))
        assertTrue(text.contains("[REDACTED_DUMP].nsp"))
        assertTrue(text.contains("[REDACTED_DUMP].xci"))
        assertTrue("Internal NCA name must be preserved", text.contains("0c8283ded86abcab7ea72a2964076cec.nca"))
        assertTrue("Internal RomFS path must be preserved", text.contains("/Content/Paks/pakchunk0-Switch.pak"))
        assertTrue("Internal file name must be preserved", text.contains("LINKDATA_A.BIN"))
        assertTrue("Internal TSV name must be preserved", text.contains("game.tsv"))
    }
}
