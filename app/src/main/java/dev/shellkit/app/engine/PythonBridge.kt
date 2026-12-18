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
