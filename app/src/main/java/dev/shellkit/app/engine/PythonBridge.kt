package dev.shellkit.app.engine

import android.content.Context
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import org.json.JSONArray
import org.json.JSONObject

interface ShaderSplitProgressListener {
    fun onProgress(pct: Float, message: String)
}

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

    fun requestShaderSplitCancel(context: Context) {
        if (!Python.isStarted()) return
        runCatching {
            Python.getInstance()
                .getModule("shellkit_py.runner")
                .callAttr("request_cancel")
        }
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
        progressListener: ShaderSplitProgressListener? = null,
        workerCount: Int = 1,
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
                    progressListener,
                    workerCount,
                )
                .toString()
            val obj = JSONObject(raw)
            val splitLog = obj.optString("split_log", "").trim()
            val isRuntimeGlslc = splitLog.contains("glslcCompile", ignoreCase = true) ||
                splitLog.contains("no captured GLSLC outputs", ignoreCase = true)
            if (!obj.optBoolean("ok", false)) {
                val rawErr = obj.optString("error", "Shader extraction failed.")
                val baseErr = if (isRuntimeGlslc && rawErr.contains("0 shaders", ignoreCase = true)) {
                    "0 precompiled shaders were found: this game compiles GLSL shaders at runtime via glslcCompile (no offline binaries in RomFS). For unsupported games, check out Peanuts Native Stray (github.com/delusional-png/peanuts-native-stray) or wait for runtime GLSL capture support."
                } else {
                    rawErr
                }
                val fullErr = if (splitLog.isNotEmpty()) "$baseErr\n\n--- shader_split log ---\n$splitLog" else baseErr
                throw IllegalStateException(fullErr)
            }
            val count = obj.optInt("shader_count", 0)
            val noNvnShaders = obj.optBoolean("no_nvn_shaders", false)
            val graphicsApi = obj.optString("graphics_api", "").ifBlank { null }
            val excludeModules = mutableListOf<String>()
            obj.optJSONArray("exclude_modules")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val m = arr.optString(i, "").trim()
                    if (m.isNotEmpty()) excludeModules.add(m)
                }
            }
            if (count <= 0 && !noNvnShaders) {
                val baseErr = if (isRuntimeGlslc) {
                    "0 precompiled shaders were found: this game compiles GLSL shaders at runtime via glslcCompile (no offline binaries in RomFS). For unsupported games, check out Peanuts Native Stray (github.com/delusional-png/peanuts-native-stray) or wait for runtime GLSL capture support."
                } else {
                    "0 shaders were extracted; refusing to export an empty profile."
                }
                val fullErr = if (splitLog.isNotEmpty()) "$baseErr\n\n--- shader_split log ---\n$splitLog" else baseErr
                throw IllegalStateException(fullErr)
            }
            ShaderExtractResult(
                shaderEntryCount = count,
                indexTsv = obj.optString("shader_map_tsv", ""),
                notes = "[${obj.optString("used_reader", "shader_split")}] ${obj.optString("notes", "")}",
                shaderFactsTsv = obj.optString("shader_facts_tsv", "").ifBlank { null },
                shaderPairsTsv = obj.optString("shader_pairs_tsv", "").ifBlank { null },
                psoPairsTsv = obj.optString("pso_pairs_tsv", "").ifBlank { null },
                shaderFilesTsv = obj.optString("shader_files_tsv", "").ifBlank { null },
                isRealExtraction = true,
                noNvnShaders = noNvnShaders,
                graphicsApi = graphicsApi,
                excludeModules = excludeModules,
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
