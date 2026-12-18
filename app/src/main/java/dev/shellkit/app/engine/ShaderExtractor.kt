package dev.shellkit.app.engine

import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipInputStream

data class ShaderExtractResult(
    val shaderEntryCount: Int,
    val indexTsv: String,
    val notes: String,
)

object ShaderExtractor {
    private val SHADER_EXTENSIONS = setOf(".shbin", ".bnsh", ".ushaderbytecode", ".shader", ".glsl", ".hlsl")

    fun extractInPlaceFromNup(
        inputStream: InputStream,
        engineFamily: String,
        activeToolPacks: List<String>,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): ShaderExtractResult {
        val rows = mutableListOf<String>()
        rows.add("path\tsize\tengine")

        var scanned = 0
        var matched = 0
        ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                scanned += 1
                if (!entry.isDirectory) {
                    val lower = entry.name.lowercase(Locale.US)
                    val isShader = SHADER_EXTENSIONS.any { lower.endsWith(it) } ||
                        (lower.contains("shader") && !lower.endsWith(".spv"))
                    if (isShader) {
                        matched += 1
                        val size = if (entry.size >= 0L) entry.size else 0L
                        rows.add("${entry.name}\t$size\t$engineFamily")
                    }
                }
                if (scanned % 200 == 0) {
                    onProgress(0.5f, "Scanned $scanned entries ($matched shader refs)")
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        onProgress(1f, "Indexed $matched shader reference(s) in place")

        val packNote = if (activeToolPacks.isEmpty()) {
            "built-in indexer"
        } else {
            "active tool packs: ${activeToolPacks.joinToString(", ")}"
        }
        return ShaderExtractResult(
            shaderEntryCount = matched,
            indexTsv = rows.joinToString("\n") + "\n",
            notes = "Scanned $scanned .nup entries ($matched shader refs, $packNote).",
        )
    }

    fun emptyIndex(engineFamily: String): ShaderExtractResult {
        return ShaderExtractResult(
            shaderEntryCount = 0,
            indexTsv = "path\tsize\tengine\n",
            notes = "Baseline shader index created for $engineFamily.",
        )
    }
}
