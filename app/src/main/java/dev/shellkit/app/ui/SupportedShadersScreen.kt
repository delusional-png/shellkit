package dev.shellkit.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.shellkit.app.data.GameProfileRecipe
import dev.shellkit.app.data.ToolPackInfo
import dev.shellkit.app.ui.theme.shellKitSuccessColor

private data class SupportedShaderFamily(
    val engine: String,
    val archiveMarkers: String,
    val shaderFormats: String,
    val notes: String,
)

private val BUILTIN_SHADER_FAMILIES = listOf(
    SupportedShaderFamily(
        engine = "Unreal Engine 3",
        archiveMarkers = ".xxx, GlobalShaderCache-Switch.bin (BMSG)",
        shaderFormats = "NVN shader records (uncompressed, DNBC, and LZ4-compressed)",
        notes = "Built-in fast O(N) LZ4, DNBC, and standard UE3 Switch shader cache extraction.",
    ),
    SupportedShaderFamily(
        engine = "Unreal Engine 4",
        archiveMarkers = ".pak",
        shaderFormats = ".ushaderbytecode, Switch GLSL / SPIR-V",
        notes = "In-place streaming scan for UE4 Switch shader libraries and bytecode tables.",
    ),
    SupportedShaderFamily(
        engine = "Unreal Engine 5",
        archiveMarkers = ".utoc / .ucas (IoStore)",
        shaderFormats = ".ushaderbytecode, IoStore shader chunks",
        notes = "Supports UE5 IoStore container markers and streaming shader index extraction.",
    ),
    SupportedShaderFamily(
        engine = "CryEngine (Crysis Remastered)",
        archiveMarkers = ".pak (ZIP), .fxcb (CPCK v10)",
        shaderFormats = "CPCK v10 LZSS-compressed NVN shader caches",
        notes = "Built-in CryEngine CPCK v10 .fxcb extraction with per-entry ZIP resilience for terraintexture.pak.",
    ),
    SupportedShaderFamily(
        engine = "NVN Standalone Objects (.ncso)",
        archiveMarkers = ".ncso (e.g. GRANDIA HD Collection)",
        shaderFormats = "Control-first sized NVN shader binaries",
        notes = "Extracts standalone [u32 ctl_len][NVN control][code] shader objects directly from RomFS.",
    ),
    SupportedShaderFamily(
        engine = "Crystal Dynamics Tiger",
        archiveMarkers = ".tiger (bigfile*.tiger)",
        shaderFormats = ".drm / Tiger shader streams",
        notes = "Built-in Tiger archive detection; override or extend anytime with a custom tiger_reader.py pack.",
    ),
    SupportedShaderFamily(
        engine = "Telltale Tool",
        archiveMarkers = ".ttarch2",
        shaderFormats = "Telltale shader packs & material binaries",
        notes = "Detects Telltale .ttarch2 RomFS layouts for in-place shader indexing.",
    ),
    SupportedShaderFamily(
        engine = "Unity",
        archiveMarkers = "globalgamemanagers, .assets",
        shaderFormats = "Unity Switch ShaderLab / GLSL / SPIR-V variants",
        notes = "Recognizes standard Unity Switch data layouts for shader metadata extraction.",
    ),
    SupportedShaderFamily(
        engine = "Nintendo NVN / SARC / Yaz0",
        archiveMarkers = ".szs, .sarc, .bfres, .bfsha, .zs, loose shaders",
        shaderFormats = ".bnsh, .bfsha, .shbin, .spv (Yaz0 / Zstd / SARC)",
        notes = "Native C Yaz0 decompression (libunoodle) plus SARC/BFRES/BNSH and raw SPIR-V shader extraction.",
    ),
    SupportedShaderFamily(
        engine = "Other Built-in Formats (49 Readers)",
        archiveMarkers = ".cpk, .arc, .pck, .yc, .xnb, game.win, data.win",
        shaderFormats = "CRI, Capcom, Godot, GameMaker (OpenGL ES), Yacht Club, MonoGame",
        notes = "Auto-detected via Peanuts Native's 49 built-in container readers plus OpenGL ES / Vulkan no-NVN-shader profile support.",
    ),
)

@Composable
fun SupportedShadersScreen(
    activeToolPacks: List<ToolPackInfo>,
    recipes: List<GameProfileRecipe>,
    onAddShaderSupport: () -> Unit = {},
    onToggleToolPack: (String, Boolean) -> Unit = { _, _ -> },
    onDeleteToolPack: (String) -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val successColor = shellKitSuccessColor()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = cs.surface),
                border = BorderStroke(1.dp, cs.outline.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(16.dp),
            ) {
                Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.AutoAwesome,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(24.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Supported Shaders & Engines",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSurface,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "Target: Peanuts Native dm/games/<TID> profiles (game.tsv + shader_*.tsv + shader_files.tsv). Works directly on .nsp and .xci dumps with prod.keys.",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Button(
                        onClick = onAddShaderSupport,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = cs.primary,
                            contentColor = cs.onPrimary,
                        ),
                        shape = RoundedCornerShape(10.dp),
                    ) {
                        Icon(Icons.Rounded.AddCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Add Support for New Shaders", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        if (activeToolPacks.isNotEmpty()) {
            item {
                Text(
                    text = "Installed Shader Fixes (${activeToolPacks.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = cs.primary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            items(activeToolPacks, key = { it.id }) { pack ->
                Card(
                    modifier = Modifier.animateItem(),
                    colors = CardDefaults.cardColors(containerColor = cs.surface),
                    border = BorderStroke(
                        1.dp,
                        if (pack.enabled) successColor.copy(alpha = 0.65f) else cs.outline.copy(alpha = 0.45f),
                    ),
                    shape = RoundedCornerShape(16.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = if (pack.enabled) Icons.Rounded.CheckCircle else Icons.Rounded.Extension,
                            contentDescription = null,
                            tint = if (pack.enabled) successColor else cs.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = pack.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSurface,
                            )
                            Text(
                                text = if (pack.enabled) {
                                    "Active override for archive & shader extraction"
                                } else {
                                    "Disabled — toggle on to use or delete"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = pack.enabled,
                            onCheckedChange = { onToggleToolPack(pack.id, it) },
                        )
                        IconButton(onClick = { onDeleteToolPack(pack.id) }) {
                            Icon(
                                imageVector = Icons.Rounded.Delete,
                                contentDescription = "Delete shader fix",
                                tint = cs.error,
                            )
                        }
                    }
                }
            }
        }

        items(BUILTIN_SHADER_FAMILIES, key = { it.engine }) { fam ->
            Card(
                colors = CardDefaults.cardColors(containerColor = cs.surface),
                border = BorderStroke(1.dp, cs.outline.copy(alpha = 0.45f)),
                shape = RoundedCornerShape(14.dp),
            ) {
                Column(modifier = Modifier.padding(15.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = successColor,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = fam.engine,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSurface,
                            )
                        }
                        Surface(
                            color = cs.secondaryContainer,
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Text(
                                text = "Built-in",
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "Archives: ${fam.archiveMarkers}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = cs.onSurface,
                    )
                    Text(
                        text = "Shaders: ${fam.shaderFormats}",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.primary,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = fam.notes,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
            }
        }

        val customRecipes = recipes.filter { !it.isBuiltIn }
        if (customRecipes.isNotEmpty()) {
            item {
                Text(
                    text = "Imported Game Profile Recipes (${customRecipes.size})",
                    style = MaterialTheme.typography.titleSmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            items(customRecipes, key = { it.id }) { recipe ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = cs.surface),
                    border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Tune,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = recipe.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSurface,
                            )
                            Text(
                                text = "Engine: ${recipe.engineFamily}  |  Markers: ${recipe.matchMarkers.joinToString(", ").ifBlank { recipe.titleId }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }


    }
}
