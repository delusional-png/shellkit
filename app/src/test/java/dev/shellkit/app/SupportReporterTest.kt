package dev.shellkit.app

import dev.shellkit.app.data.SupportReporter
import dev.shellkit.app.data.UnsupportedReportInput
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SupportReporterTest {

    @Test
    fun blocksSupportRequestWhenIntegrityFailed() {
        val corrupt = UnsupportedReportInput(
            gameName = "Broken Dump",
            titleId = "0100092021C80000",
            gameVersion = "v65536",
            buildId = "abc",
            detectedEngine = "unknown",
            reason = "NCA SHA-256 mismatch",
            integrityPassed = false,
            activeToolPacks = emptyList(),
            logExcerpt = "hash failed",
        )
        assertFalse(SupportReporter.canRequestSupport(corrupt))
    }

    @Test
    fun producesSanitizedSupportReport() {
        val valid = UnsupportedReportInput(
            gameName = "Tomb Raider",
            titleId = "0100092021C80000",
            gameVersion = "v65536",
            buildId = "2a4a71e1",
            detectedEngine = "tiger",
            reason = "Missing reader for Priority0.001.tiger",
            integrityPassed = true,
            activeToolPacks = listOf("tiger_reader.py"),
            logExcerpt = "header_key = deadbeefdeadbeefdeadbeefdeadbeef",
        )
        assertTrue(SupportReporter.canRequestSupport(valid))
        val body = SupportReporter.buildSanitizedBody(valid)
        assertTrue(body.contains("0100092021C80000"))
        assertTrue(body.contains("tiger_reader.py"))
        assertFalse(body.contains("deadbeefdeadbeef"))
    }
}
