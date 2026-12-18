package dev.shellkit.app.engine

import android.content.Context
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import org.json.JSONArray
import org.json.JSONObject

object PythonBridge {
    @Volatile
    private var started: Boolean = false

    fun ensureStarted(context: Context): Boolean {
        if (started && Python.isStarted()) return true
        return runCatching {
            if (!Python.isStarted()) {
                Python.start(AndroidPlatform(context.applicationContext))
            }
            started = true
            true
        }.getOrDefault(false)
    }

    fun runtimeLabel(): String {
        if (!Python.isStarted()) return "not-started"
        return runCatching {
            Python.getInstance()
                .getModule("shellkit_py.runner")
                .callAttr("runtime_info")
                .toString()
        }.getOrDefault("python-unavailable")
    }

    fun unoodleLabel(context: Context): String {
        if (!Python.isStarted()) return "unoodle-not-started"
        val nativeDir = context.applicationInfo.nativeLibraryDir ?: ""
        return runCatching {
            Python.getInstance()
                .getModule("shellkit_py.runner")
                .callAttr("unoodle_info", nativeDir)
                .toString()
        }.getOrDefault("unoodle-unavailable")
    }

    fun runRealShaderSplit(
        context: Context,
        romfsSession: RomfsSession,
        mainNsoPath: String,
        workDir: String,
        titleId: String,
        gameTsvContent: String,
        toolPacksDir: String,
        activeToolPacks: List<String>,
    ): Result<ShaderExtractResult> {
        if (!ensureStarted(context)) {
            return Result.failure(IllegalStateException("Built-in Python runtime could not be started."))
        }
        val nativeDir = context.applicationInfo.nativeLibraryDir ?: ""
        return runCatching {
            val activeJson = JSONArray(activeToolPacks).toString()
            val raw = Python.getInstance()
                .getModule("shellkit_py.runner")
                .callAttr(
                    "run_real_shader_split",
                    romfsSession,
                    mainNsoPath,
                    workDir,
                    titleId,
                    gameTsvContent,
                    nativeDir,
                    toolPacksDir,
                    activeJson,
                )
                .toString()
            val obj = JSONObject(raw)
            if (!obj.optBoolean("ok", false)) {
                val err = obj.optString("error", "Real shader extraction failed.")
                throw IllegalStateException(err)
            }
            val count = obj.optInt("shader_count", 0)
            if (count <= 0) {
                throw IllegalStateException("0 real shaders extracted; refusing to build an incomplete .pnk.")
            }
            ShaderExtractResult(
                shaderEntryCount = count,
                indexTsv = obj.optString("shader_map_tsv", ""),
                notes = "[${obj.optString("used_reader", "shader_split")}] ${obj.optString("notes", "")}",
                shaderFactsTsv = obj.optString("shader_facts_tsv", "").ifBlank { null },
                shaderPairsTsv = obj.optString("shader_pairs_tsv", "").ifBlank { null },
                psoPairsTsv = obj.optString("pso_pairs_tsv", "").ifBlank { null },
                isRealExtraction = true,
            )
        }
    }

    fun runShaderSplit(
        nupFilePath: String,
        engineFamily: String,
        toolPacksDir: String,
        activeToolPacks: List<String>,
    ): ShaderExtractResult? {
        if (!Python.isStarted()) return null
        return runCatching {
            val activeJson = JSONArray(activeToolPacks).toString()
            val raw = Python.getInstance()
                .getModule("shellkit_py.runner")
                .callAttr("run_shader_split", nupFilePath, engineFamily, toolPacksDir, activeJson)
                .toString()
            val obj = JSONObject(raw)
            if (!obj.optBoolean("ok", false)) return null
            ShaderExtractResult(
                shaderEntryCount = obj.optInt("shader_count", 0),
                indexTsv = obj.optString("index_tsv", "path\tsize\tengine\n"),
                notes = "[${obj.optString("used_reader", "python")}] ${obj.optString("notes", "")}",
            )
        }.getOrNull()
    }
}
