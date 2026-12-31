package dev.shellkit.app.data

import java.io.File
import java.util.Locale

data class GameProfileRecipe(
    val id: String,
    val name: String,
    val titleId: String = "",
    val engineFamily: String = "custom",
    val matchMarkers: List<String> = emptyList(),
    val fpsTarget: Int = 30,
    val runtimeExtraToml: String = "",
    val notes: String = "",
    val isBuiltIn: Boolean = false,
)

/**
 * Manages importable Game Profile Recipes (.skrecipe / .toml / .txt key=value files)
 * so new games and custom engines can be supported without rebuilding the APK.
 */
class ProfileRecipeManager(private val recipesDir: File) {

    fun listRecipes(): List<GameProfileRecipe> {
        val custom = if (recipesDir.exists()) {
            recipesDir.listFiles()
                ?.filter { it.isFile && (it.name.endsWith(".skrecipe") || it.name.endsWith(".toml") || it.name.endsWith(".txt")) }
                ?.sortedBy { it.name.lowercase(Locale.US) }
                ?.mapNotNull { parseRecipe(it.nameWithoutExtension, it.readText(Charsets.UTF_8), isBuiltIn = false) }
                ?: emptyList()
        } else {
            emptyList()
        }
        return custom + BUILTIN_RECIPES
    }

    fun importRecipe(fileName: String, content: String): Result<GameProfileRecipe> {
        val id = fileName
            .substringBeforeLast('.')
            .replace(Regex("[^a-zA-Z0-9._-]"), "_")
            .ifBlank { "recipe_${System.currentTimeMillis()}" }
        val parsed = parseRecipe(id, content, isBuiltIn = false)
            ?: return Result.failure(IllegalArgumentException("Invalid recipe file. Include at least 'name =' and 'engine =' lines."))
        recipesDir.mkdirs()
        File(recipesDir, "$id.skrecipe").writeText(content, Charsets.UTF_8)
        return Result.success(parsed)
    }

    fun deleteCustomRecipe(id: String): Boolean {
        val f = File(recipesDir, "$id.skrecipe")
        return f.exists() && f.delete()
    }

    fun findMatch(titleId: String, romfsEntries: List<String>): GameProfileRecipe? {
        val tidUpper = titleId.uppercase(Locale.US)
        val lowerEntries = romfsEntries.map { it.lowercase(Locale.US) }
        val all = listRecipes()

        // 1. Exact Title ID match takes priority (custom recipes come before built-in).
        all.firstOrNull { it.titleId.isNotBlank() && it.titleId.equals(tidUpper, ignoreCase = true) }
            ?.let { return it }

        // 2. Archive / RomFS marker match.
        return all.firstOrNull { recipe ->
            recipe.matchMarkers.isNotEmpty() && recipe.matchMarkers.any { marker ->
                val m = marker.lowercase(Locale.US)
                lowerEntries.any { it.endsWith(m) || it.contains(m) }
            }
        }
    }

    companion object {
        val BUILTIN_RECIPES = listOf(
            GameProfileRecipe(
                id = "builtin_tomb_raider",
                name = "Tomb Raider: Definitive Edition (Tiger)",
                titleId = "0100092021C80000",
                engineFamily = "tiger",
                matchMarkers = listOf(".tiger"),
                fpsTarget = 30,
                notes = "Crystal Dynamics Tiger archive profile.",
                isBuiltIn = true,
            ),
            GameProfileRecipe(
                id = "builtin_edith_finch",
                name = "What Remains of Edith Finch (UE4)",
                titleId = "010038900DFE0000",
                engineFamily = "ue4",
                matchMarkers = listOf(".pak"),
                fpsTarget = 30,
                notes = "Unreal Engine 4 Switch shader profile.",
                isBuiltIn = true,
            ),
            GameProfileRecipe(
                id = "builtin_ue5_iostore",
                name = "Unreal Engine 5 Generic (IoStore)",
                engineFamily = "ue5",
                matchMarkers = listOf(".utoc", ".ucas"),
                fpsTarget = 30,
                notes = "Generic UE5 IoStore container profile.",
                isBuiltIn = true,
            ),
            GameProfileRecipe(
                id = "builtin_mk11",
                name = "Mortal Kombat 11 (UE3)",
                titleId = "0100F2200C984000",
                engineFamily = "ue3",
                matchMarkers = listOf("Startup_shaders.xxx", "GlobalShaders_shaders.xxx"),
                fpsTarget = 30,
                runtimeExtraToml = """
                    [policies.gpu]
                    pso_async = "off"

                    [env]
                    DM_NET_CLOCK = "1"
                    DM_VK_IMG_UPGRADE_HELD = "1"
                """.trimIndent(),
                notes = "Unreal Engine 3 NetherRealm Switch profile (offline network clock, held texture upgrade, pso_async=off).",
                isBuiltIn = true,
            ),
            GameProfileRecipe(
                id = "builtin_telltale",
                name = "Telltale Tool Generic (.ttarch2)",
                engineFamily = "telltale",
                matchMarkers = listOf(".ttarch2"),
                fpsTarget = 30,
                notes = "Generic Telltale archive profile.",
                isBuiltIn = true,
            ),
        )

        fun parseRecipe(id: String, raw: String, isBuiltIn: Boolean): GameProfileRecipe? {
            val kv = mutableMapOf<String, String>()
            raw.lineSequence().forEach { line ->
                val t = line.trim()
                if (t.isEmpty() || t.startsWith("#") || t.startsWith("[")) return@forEach
                val idx = t.indexOf('=')
                if (idx > 0) {
                    val k = t.substring(0, idx).trim().lowercase(Locale.US)
                    val v = t.substring(idx + 1).trim().trim('"')
                    kv[k] = v
                }
            }
            val name = kv["name"] ?: return null
            val engine = kv["engine"] ?: kv["engine_family"] ?: return null
            val markers = kv["markers"].orEmpty()
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            val fps = kv["fps_target"]?.toIntOrNull()?.coerceIn(15, 120) ?: 30
            return GameProfileRecipe(
                id = id,
                name = name,
                titleId = kv["title_id"].orEmpty().uppercase(Locale.US),
                engineFamily = engine.lowercase(Locale.US),
                matchMarkers = markers,
                fpsTarget = fps,
                runtimeExtraToml = kv["runtime_extra"].orEmpty(),
                notes = kv["notes"].orEmpty(),
                isBuiltIn = isBuiltIn,
            )
        }
    }
}
