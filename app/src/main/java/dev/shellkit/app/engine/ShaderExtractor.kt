package dev.shellkit.app.engine

import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream

data class ShaderExtractResult(
    val shaderEntryCount: Int,
    val indexTsv: String,
    val notes: String,
    val shaderFactsTsv: String? = null,
    val shaderPairsTsv: String? = null,
    val psoPairsTsv: String? = null,
    val shaderFilesTsv: String? = null,
    val isRealExtraction: Boolean = false,
    val noNvnShaders: Boolean = false,
    val graphicsApi: String? = null,
    val excludeModules: List<String> = emptyList(),
)

object ShaderExtractor {
    private val SHADER_MARKERS = listOf(
        ".spv", ".shbin", ".bnsh", ".ushaderbytecode", ".shader", ".glsl",
        ".pak", ".utoc", ".ucas", ".tiger", ".ttarch2", ".assets",
    )

    fun extractInPlaceFromNup(
        inputStream: InputStream,
        engineFamily: String,
        activeToolPacks: List<String>,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): ShaderExtractResult {
        val rows = mutableListOf("hash\tname")
        var scanned = 0
        var matched = 0
        ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                scanned += 1
                if (!entry.isDirectory) {
                    val lower = entry.name.lowercase(Locale.US)
                    if (SHADER_MARKERS.any { lower.endsWith(it) || lower.contains("shader") }) {
                        matched += 1
                        val h = shortHash(entry.name)
                        rows.add("$h\t${entry.name}")
                    }
                }
                if (scanned % 25 == 0) {
                    onProgress(0.5f, "Scanned $scanned entries ($matched shader matches)")
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        onProgress(1f, "Indexed $matched shader entries")
        val note = buildString {
            append("Indexed $matched shader/archive entries from $scanned .nup files ($engineFamily)")
            if (activeToolPacks.isNotEmpty()) {
                append(" with custom packs: ${activeToolPacks.joinToString(", ")}")
            }
        }
        return ShaderExtractResult(
            shaderEntryCount = matched,
            indexTsv = rows.joinToString("\n") + "\n",
            notes = note,
        )
    }

    fun buildIndexFromRomfsEntries(
        romfsEntries: List<String>,
        engineFamily: String,
        onProgress: (Float, String) -> Unit = { _, _ -> },
    ): ShaderExtractResult {
        val rows = mutableListOf("hash\tname")
        var matched = 0
        val total = romfsEntries.size.coerceAtLeast(1)
        romfsEntries.forEachIndexed { idx, name ->
            val lower = name.lowercase(Locale.US)
            if (SHADER_MARKERS.any { lower.endsWith(it) || lower.contains("shader") }) {
                matched += 1
                rows.add("${shortHash(name)}\t$name")
            }
            if (idx % 10 == 0) {
                onProgress(((idx + 1).toFloat() / total.toFloat()).coerceIn(0f, 1f), "Indexing RomFS ($matched matches)")
            }
        }
        onProgress(1f, "Indexed $matched RomFS shader/archive entries")
        val note = if (matched > 0) {
            "Indexed $matched shader/archive entries from ${romfsEntries.size} RomFS files ($engineFamily)."
        } else {
            "Scanned ${romfsEntries.size} RomFS entries for $engineFamily (0 direct shader files; base shader_map.tsv created)."
        }
        return ShaderExtractResult(
            shaderEntryCount = matched,
            indexTsv = rows.joinToString("\n") + "\n",
            notes = note,
        )
    }

    fun emptyIndex(engineFamily: String): ShaderExtractResult {
        return ShaderExtractResult(
            shaderEntryCount = 0,
            indexTsv = "hash\tname\n",
            notes = "Baseline shader_map.tsv created for $engineFamily.",
        )
    }

    private fun shortHash(text: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(text.toByteArray(Charsets.UTF_8))
            .take(8)
            .joinToString("") { "%02x".format(it) }
    }
}
