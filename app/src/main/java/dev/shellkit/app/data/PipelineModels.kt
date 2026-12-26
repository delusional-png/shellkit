package dev.shellkit.app.data

import dev.shellkit.app.BuildConfig

enum class StepId(val title: String, val subtitle: String) {
    VERIFY_INTEGRITY("Verify Dump Integrity", "Zero-write container & NCA header verification"),
    PREPARE_NUP("Prepare Zero-Copy RomFS", "Stream .nsp/.xci directly without unpacking RomFS"),
    SURVEY_HEADS("Survey ExeFS & Build IDs", "Read NACP, build IDs, modules, and upstream profile"),
    SHADER_SPLIT("Extract Shaders In Place", "Native arm64 shader_split + Oodle/LZ4 extraction"),
    PACK_PNK("Validate Game Profile", "Verify dm/games/<TID> TSVs & zero-game-data guard"),
    FINALIZE(
        if (BuildConfig.PNK_ONLY) "Finalize Profile" else "Export Profile & .zip",
        if (BuildConfig.PNK_ONLY) "Save extracted profile for .pnk export & clean temp cache" else "Save dm/games/<TID> folder + PR-ready .zip archive",
    ),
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
    val startedAtMs: Long = 0L,
)

data class PipelineRunState(
    val isRunning: Boolean = false,
    val isPreviewMode: Boolean = true,
    val targetLabel: String = "",
    val steps: List<PipelineStepState> = StepId.entries.map { PipelineStepState(it) },
    val unsupportedReport: UnsupportedReportInput? = null,
    val completedPnkName: String? = null,
    val completedTitleId: String? = null,
    val completedExportDir: String? = null,
    val errorSummary: String? = null,
    val runtimeWarning: String? = null,
)
