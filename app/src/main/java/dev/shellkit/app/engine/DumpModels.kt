package dev.shellkit.app.engine

enum class DumpFormat(val label: String) {
    NSP_PFS0("Switch NSP (PFS0)"),
    XCI_HEAD("Switch XCI (Card Image)"),
    NUP_ARCHIVE("Peanuts .nup Archive"),
    NSZ_COMPRESSED("Compressed NSZ"),
    XCZ_COMPRESSED("Compressed XCZ"),
    UNKNOWN("Unknown Format"),
}

data class NcaCheckResult(
    val name: String,
    val sizeBytes: Long,
    val expectedPrefix: String?,
    val actualSha256: String?,
    val passed: Boolean,
    val note: String,
)

data class IntegrityReport(
    val format: DumpFormat,
    val fileName: String,
    val fileSizeBytes: Long,
    val passed: Boolean,
    val summary: String,
    val ncaResults: List<NcaCheckResult> = emptyList(),
    val hasTicket: Boolean = false,
    val hasCnmt: Boolean = false,
    val detectedTitleId: String? = null,
)

data class SurveyResult(
    val titleId: String,
    val gameName: String,
    val gameVersion: String,
    val buildId: String,
    val engineFamily: String,
    val romfsMarker: String?,
    val is64Bit: Boolean,
    val supported: Boolean,
    val unsupportedReason: String? = null,
    val activeToolPacks: List<String> = emptyList(),
    val exefsModules: List<String> = emptyList(),
    val addressSpaceBits: Int? = null,
    val exefsTotalMemoryBytes: Long? = null,
)
