package dev.shellkit.app.data

enum class StepId(val title: String, val subtitle: String) {
    VERIFY_INTEGRITY("Verify Dump Integrity", "Streaming container & NCA SHA-256 check"),
    PREPARE_NUP("Prepare .nup Source", "Reuse existing .nup or stream without unpacking RomFS"),
    SURVEY_HEADS("Survey ExeFS & --heads", "Read NACP, build IDs, main.npdm, and engine support"),
    SHADER_SPLIT("Extract Shaders In Place", "Low-storage streaming shader split"),
    PACK_PNK("Pack & Validate .pnk v1", "Zero-game-data guard & SHA-256 module digests"),
    FINALIZE("Export & Cache Cleanup", "Save verified .pnk and optionally clear temp files"),
}

enum class StepStatus {
    PENDING,
    RUNNING,
    COMPLETED,
    FAILED,
    UNSUPPORTED,
}

data class PipelineStepState(
    val id: StepId,
    val status: StepStatus = StepStatus.PENDING,
    val detail: String = id.subtitle,
    val progress: Float? = null,
    val durationMs: Long? = null,
)

data class PipelineRunState(
    val isRunning: Boolean = false,
    val isPreviewMode: Boolean = true,
    val targetLabel: String = "",
    val steps: List<PipelineStepState> = StepId.entries.map { PipelineStepState(it) },
    val unsupportedReport: UnsupportedReportInput? = null,
    val completedPnkName: String? = null,
    val errorSummary: String? = null,
)
