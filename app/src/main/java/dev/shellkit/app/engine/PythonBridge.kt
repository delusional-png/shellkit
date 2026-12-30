package dev.shellkit.app.engine

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.chaquo.python.Python
import java.io.File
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
                val diagZipPath = obj.optString("diag_zip_path", "").trim()
                val diagNote = if (diagZipPath.isNotEmpty()) {
                    saveDiagZipToDownloads(context, diagZipPath)
                } else {
                    ""
                }
                val errWithDiag = if (diagNote.isNotEmpty()) "$baseErr\n\n$diagNote" else baseErr
                val fullErr = if (splitLog.isNotEmpty()) "$errWithDiag\n\n--- shader_split log ---\n$splitLog" else errWithDiag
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

    private fun saveDiagZipToDownloads(context: Context, zipPath: String): String {
        val src = File(zipPath)
        if (!src.isFile || src.length() <= 0L) return ""
        val safeName = src.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val sizeMb = String.format(java.util.Locale.US, "%.2f", src.length() / (1024.0 * 1024.0))
        val savedPath = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val relPath = "${Environment.DIRECTORY_DOWNLOADS}/ShellKit_Logs"
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = runCatching {
                resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            }.getOrNull()
            if (uri != null) {
                runCatching {
                    resolver.openOutputStream(uri, "w")?.use { out ->
                        src.inputStream().use { inp -> inp.copyTo(out) }
                        out.flush()
                    } ?: error("Cannot open Downloads stream")
                    resolver.update(uri, ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }, null, null)
                    "Downloads/ShellKit_Logs/$safeName"
                }.onFailure {
                    runCatching { resolver.delete(uri, null, null) }
                }.getOrNull()
            } else null
        } else {
            runCatching {
                val dir = File(
                    Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                    "ShellKit_Logs",
                ).apply { mkdirs() }
                val dst = File(dir, safeName)
                src.copyTo(dst, overwrite = true)
                "Downloads/ShellKit_Logs/$safeName"
            }.getOrNull()
        }
        return if (savedPath != null) {
            "[DIAG] Saved diagnostic bundle to $savedPath ($sizeMb MB) — send this zip for debugging."
        } else {
            "[DIAG] Diagnostic bundle created at ${src.name} ($sizeMb MB), but could not copy to Downloads/ShellKit_Logs."
        }
    }
}
