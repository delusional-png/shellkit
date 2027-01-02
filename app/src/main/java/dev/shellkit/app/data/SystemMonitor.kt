package dev.shellkit.app.data

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.util.Locale

data class LiveTelemetry(
    val cpuPercent: Int?,
    val ramUsedMb: Long,
    val ramTotalMb: Long,
    val appRamMb: Long,
    val elapsedSec: Long,
)

class SystemMonitor(private val context: Context) {
    private var prevCpuTicks: Long? = null
    private var prevWallMs: Long = 0L

    private val clockTicksPerSec: Long by lazy {
        runCatching { Os.sysconf(OsConstants._SC_CLK_TCK) }
            .getOrDefault(100L)
            .coerceAtLeast(1L)
    }

    private val cpuCores: Int by lazy {
        Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    }

    @Synchronized
    fun reset() {
        prevCpuTicks = readSelfCpuTicks()
        prevWallMs = SystemClock.elapsedRealtime()
    }

    @Synchronized
    fun sample(startedAtMs: Long): LiveTelemetry {
        val nowWall = SystemClock.elapsedRealtime()
        val elapsedSec = if (startedAtMs > 0L) {
            ((System.currentTimeMillis() - startedAtMs).coerceAtLeast(0L)) / 1000L
        } else {
            0L
        }

        val cpuPct = sampleCpuPercent(nowWall)

        val memInfo = ActivityManager.MemoryInfo()
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        am?.getMemoryInfo(memInfo)
        val totalMb = (memInfo.totalMem / (1024L * 1024L)).coerceAtLeast(0L)
        val availMb = (memInfo.availMem / (1024L * 1024L)).coerceAtLeast(0L)
        val usedMb = (totalMb - availMb).coerceAtLeast(0L)

        val rt = Runtime.getRuntime()
        val jvmUsed = (rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L)
        val nativeUsed = Debug.getNativeHeapAllocatedSize().coerceAtLeast(0L)
        val appRamMb = (jvmUsed + nativeUsed) / (1024L * 1024L)

        return LiveTelemetry(
            cpuPercent = cpuPct,
            ramUsedMb = usedMb,
            ramTotalMb = totalMb,
            appRamMb = appRamMb,
            elapsedSec = elapsedSec,
        )
    }

    private fun sampleCpuPercent(nowWallMs: Long): Int? {
        val curTicks = readSelfCpuTicks() ?: return null
        val oldTicks = prevCpuTicks
        val oldWall = prevWallMs
        prevCpuTicks = curTicks
        prevWallMs = nowWallMs
        if (oldTicks == null || oldWall <= 0L) return null
        val dtWallMs = nowWallMs - oldWall
        val dtTicks = curTicks - oldTicks
        if (dtWallMs < 100L || dtTicks < 0L) return null
        val cpuSec = dtTicks.toDouble() / clockTicksPerSec.toDouble()
        val wallSec = dtWallMs.toDouble() / 1000.0
        val pct = (cpuSec / (wallSec * cpuCores.toDouble())) * 100.0
        return pct.toInt().coerceIn(0, 100)
    }

    private fun readSelfCpuTicks(): Long? {
        return runCatching {
            val line = File("/proc/self/stat").readText()
            parseProcStatTicks(line)
        }.getOrNull()
    }

    companion object {
        /**
         * Parses utime + stime (fields 14 and 15, 1-indexed) from /proc/self/stat.
         * Safely handles process names containing spaces or parentheses by splitting
         * after the last ')'.
         */
        fun parseProcStatTicks(statLine: String): Long? {
            val closeIdx = statLine.lastIndexOf(')')
            if (closeIdx < 0 || closeIdx + 2 >= statLine.length) return null
            val fields = statLine.substring(closeIdx + 2).trim().split(Regex("\\s+"))
            // After ')': index 0 is state (field 3), so utime (field 14) is index 11, stime (field 15) is index 12.
            if (fields.size <= 12) return null
            val utime = fields[11].toLongOrNull() ?: return null
            val stime = fields[12].toLongOrNull() ?: return null
            if (utime < 0L || stime < 0L) return null
            return utime + stime
        }

        fun formatElapsed(seconds: Long): String {
            val s = seconds.coerceAtLeast(0L)
            val hrs = s / 3600L
            val mins = (s % 3600L) / 60L
            val secs = s % 60L
            return if (hrs > 0L) {
                String.format(Locale.US, "%d:%02d:%02d", hrs, mins, secs)
            } else {
                String.format(Locale.US, "%02d:%02d", mins, secs)
            }
        }

        fun formatRamGb(usedMb: Long, totalMb: Long): String {
            if (totalMb <= 0L) return "${usedMb.coerceAtLeast(0L)} MB"
            val usedGb = usedMb.coerceAtLeast(0L) / 1024.0
            val totalGb = totalMb / 1024.0
            return String.format(Locale.US, "%.1f/%.1f GB", usedGb, totalGb)
        }

        fun formatTelemetrySummary(t: LiveTelemetry): String {
            val parts = mutableListOf(formatElapsed(t.elapsedSec))
            t.cpuPercent?.let { parts.add("CPU $it%") }
            if (t.ramTotalMb > 0L) {
                parts.add("RAM ${formatRamGb(t.ramUsedMb, t.ramTotalMb)}")
            } else if (t.appRamMb > 0L) {
                parts.add("App ${t.appRamMb} MB")
            }
            return parts.joinToString(" • ")
        }

        fun computeOverallPercent(steps: List<PipelineStepState>): Int {
            if (steps.isEmpty()) return 0
            val total = steps.size.toDouble()
            var units = 0.0
            for (step in steps) {
                units += when (step.status) {
                    StepStatus.COMPLETED -> 1.0
                    StepStatus.RUNNING -> (step.progress?.coerceIn(0f, 1f) ?: 0.2f).toDouble()
                    else -> 0.0
                }
            }
            return ((units / total) * 100.0).toInt().coerceIn(0, 100)
        }
    }
}
