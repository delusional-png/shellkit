package dev.shellkit.app.data

import dev.shellkit.app.BuildConfig

enum class StepId(val title: String, val subtitle: String) {
    VERIFY_INTEGRITY("Verify Dump Integrity", "Zero-write container & NCA header verification"),
    PREPARE_NUP("Prepare Zero-Copy RomFS", "Stream .nsp/.xci directly without unpacking RomFS"),
    SURVEY_HEADS("Survey ExeFS & Build IDs", "Read NACP, build IDs, modules, and upstream profile"),
    SHADER_SPLIT("Extract Shaders In Place", "Native arm64 shader_split + Oodle/LZ4 extraction"),
    PACK_PNK(
        if (BuildConfig.PNK_ONLY) "Validate PNK Kit" else "Validate Game Profile",
        if (BuildConfig.PNK_ONLY) "Verify kit tables & zero-game-data guard" else "Verify dm/games/<TID> TSVs & zero-game-data guard",
    ),
    FINALIZE(
        if (BuildConfig.PNK_ONLY) "Build & Save PNK Kit" else "Export Profile & .zip",
        if (BuildConfig.PNK_ONLY) "Package ready-to-import PNK kit & clean temp cache" else "Save dm/games/<TID> folder + PR-ready .zip archive",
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
    val completedGameName: String? = null,
    val completedExportDir: String? = null,
    val errorSummary: String? = null,
    val runtimeWarning: String? = null,
    val liveLogLines: List<String> = emptyList(),
    val telemetry: LiveTelemetry? = null,
    val startedAtMs: Long = 0L,
)
