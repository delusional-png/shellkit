package dev.shellkit.app

import dev.shellkit.app.data.LiveTelemetry
import dev.shellkit.app.data.PipelineStepState
import dev.shellkit.app.data.StepId
import dev.shellkit.app.data.StepStatus
import dev.shellkit.app.data.SystemMonitor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SystemMonitorTest {

    @Test
    fun parseProcStatTicks_handlesSpacesAndParensInComm() {
        val line = "12345 (shellkit (worker) 1) R 1 2 3 4 5 6 7 8 9 10 420 80 0 0"
        assertEquals(500L, SystemMonitor.parseProcStatTicks(line))
    }

    @Test
    fun parseProcStatTicks_returnsNullOnMalformedInput() {
        assertNull(SystemMonitor.parseProcStatTicks("bad line"))
        assertNull(SystemMonitor.parseProcStatTicks("1 (app) R 1 2 3"))
    }

    @Test
    fun formatElapsed_handlesMinutesAndHours() {
        assertEquals("00:00", SystemMonitor.formatElapsed(-5))
        assertEquals("02:09", SystemMonitor.formatElapsed(129))
        assertEquals("1:05:03", SystemMonitor.formatElapsed(3903))
    }

    @Test
    fun formatTelemetrySummary_omitsCpuWhenUnavailable() {
        val t = LiveTelemetry(cpuPercent = null, ramUsedMb = 4096, ramTotalMb = 8192, appRamMb = 256, elapsedSec = 75)
        assertEquals("01:15 • RAM 4.0/8.0 GB", SystemMonitor.formatTelemetrySummary(t))
    }

    @Test
    fun computeOverallPercent_smoothlyInterpolatesRunningStep() {
        val steps = StepId.entries.mapIndexed { idx, id ->
            when {
                idx < 3 -> PipelineStepState(id, status = StepStatus.COMPLETED)
                idx == 3 -> PipelineStepState(id, status = StepStatus.RUNNING, progress = 0.5f)
                else -> PipelineStepState(id, status = StepStatus.PENDING)
            }
        }
        // 3.5 / 6 = 58.3% -> 58
        assertEquals(58, SystemMonitor.computeOverallPercent(steps))
    }
}
