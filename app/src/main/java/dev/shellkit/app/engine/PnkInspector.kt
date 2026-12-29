package dev.shellkit.app.engine

import java.io.InputStream
import java.util.zip.ZipInputStream

data class PnkInspectionReport(
    val fileName: String,
    val kitTomlValid: Boolean,
    val titleId: String,
    val gameName: String,
    val gameVersion: String,
    val engineFamily: String,
    val exefsModules: List<String>,
    val shaderRowCount: Int,
    val hasProfileShaderMap: Boolean,
    val hasShaderFacts: Boolean,
    val hasShaderPairs: Boolean,
    val hasPsoPairs: Boolean,
    val entryCount: Int,
    val fastOozSplitReady: Boolean,
    val summary: String,
)

object PnkInspector {
    private const val MAX_ENTRIES = 4096
    private const val MAX_TEXT_ENTRY_BYTES = 16 * 1024 * 1024 // 16 MiB cap per text entry

    private fun readBoundedUtf8(input: InputStream, maxBytes: Int = MAX_TEXT_ENTRY_BYTES): String {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            require(total <= maxBytes) { "PNK entry exceeded maximum inspection size (${maxBytes / (1024 * 1024)} MiB)." }
            out.write(buf, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    fun inspect(fileName: String, inputStream: InputStream): PnkInspectionReport {
        var kitToml = ""
        var gameTsv = ""
        var profileShaderMap = ""
        var legacyShaderMap = ""
        var hasProfileShaderMap = false
        var hasShaderFacts = false
        var hasShaderPairs = false
        var hasPsoPairs = false
        var entryCount = 0

        ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    entryCount += 1
                    require(entryCount <= MAX_ENTRIES) { "PNK archive exceeded maximum entry count ($MAX_ENTRIES)." }
                    val name = entry.name.replace('\\', '/').trimStart('/')
                    when (name) {
                        "kit.toml" -> kitToml = readBoundedUtf8(zis, 1024 * 1024)
                        "profile/game.tsv" -> gameTsv = readBoundedUtf8(zis, 1024 * 1024)
                        "profile/shader_map.tsv" -> {
                            hasProfileShaderMap = true
                            profileShaderMap = readBoundedUtf8(zis)
                        }
                        "shaders/base/shader_map.tsv" -> {
                            legacyShaderMap = readBoundedUtf8(zis)
                        }
                        "profile/shader_facts.tsv" -> hasShaderFacts = true
                        "profile/shader_pairs.tsv" -> hasShaderPairs = true
                        "profile/pso_pairs.tsv" -> hasPsoPairs = true
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val kv = mutableMapOf<String, String>()
        gameTsv.lines().forEach { line ->
            val t = line.trim()
            if (t.isNotEmpty() && !t.startsWith("#")) {
                val parts = t.split('\t', limit = 2)
                if (parts.size == 2) kv[parts[0].trim()] = parts[1].trim()
            }
        }

        val kitValid = kitToml.contains("format = \"pnk/1\"") || kitToml.contains("format=\"pnk/1\"")
        val titleId = kv["title_id"] ?: "Unknown"
        val gameName = kv["name"] ?: fileName.substringBeforeLast('.')
        val gameVersion = kv["version"] ?: kv["version_tag"] ?: "Unknown"
        val engine = kv["engine"] ?: "Unknown"
        val modules = kv["modules"]?.split(Regex("\\s+"))?.filter { it.isNotBlank() }.orEmpty()
        val effectiveMap = if (hasProfileShaderMap) profileShaderMap else legacyShaderMap
        val shaderRows = PnkPacker.countShaderDataRows(effectiveMap)
        val isNoNvn = kv["shader_note"]?.contains("no nvn shaders", ignoreCase = true) == true
        val fastReady = kitValid && hasProfileShaderMap && (shaderRows > 0 || isNoNvn)

        val summary = when {
            !kitValid -> "Invalid or missing kit.toml (not a valid .pnk v1 archive)."
            !hasProfileShaderMap -> "Missing profile/shader_map.tsv — Peanuts Native will fall back to slow full-scan."
            shaderRows <= 0 && isNoNvn -> "Ready for Peanuts Native (no NVN shaders — OpenGL ES / Vulkan runtime shaders)."
            shaderRows <= 0 -> "profile/shader_map.tsv has 0 shader rows — Peanuts Native cannot use targeted split."
            else -> "Ready for Peanuts Native targeted split + fast ooz Oodle decoding ($shaderRows shaders)."
        }

        return PnkInspectionReport(
            fileName = fileName,
            kitTomlValid = kitValid,
            titleId = titleId,
            gameName = gameName,
            gameVersion = gameVersion,
            engineFamily = engine,
            exefsModules = modules,
            shaderRowCount = shaderRows,
            hasProfileShaderMap = hasProfileShaderMap,
            hasShaderFacts = hasShaderFacts,
            hasShaderPairs = hasShaderPairs,
            hasPsoPairs = hasPsoPairs,
            entryCount = entryCount,
            fastOozSplitReady = fastReady,
            summary = summary,
        )
    }
}
