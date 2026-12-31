package dev.shellkit.app.ui

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.shellkit.app.BuildConfig
import dev.shellkit.app.data.formatBytes
import dev.shellkit.app.engine.DiscoveredProfile
import dev.shellkit.app.engine.ExportedKitItem
import dev.shellkit.app.engine.KitExportOptions
import dev.shellkit.app.engine.KitFormat
import dev.shellkit.app.engine.KitFpsCapMode
import dev.shellkit.app.engine.ProfileBinTarget
import dev.shellkit.app.engine.KitVerifyReport
import dev.shellkit.app.ui.theme.shellKitErrorAccent
import dev.shellkit.app.ui.theme.shellKitSuccessColor

@Composable
fun KitsScreen(
    profiles: List<DiscoveredProfile>,
    exportedKits: List<ExportedKitItem>,
    isBusy: Boolean,
    lastResultMessage: String?,
    verifyReport: KitVerifyReport?,
    fpsCapMode: KitFpsCapMode = KitFpsCapMode.GAME_OWNED,
    onSelectFpsCapMode: (KitFpsCapMode) -> Unit = {},
    onRefresh: () -> Unit,
    onExportBuildKit: (DiscoveredProfile, KitExportOptions) -> Unit,
    onExportPnkKit: (DiscoveredProfile, KitExportOptions) -> Unit,
    onExportBoth: (DiscoveredProfile, KitExportOptions) -> Unit,
    onConvertPnkFileToBuildKit: (KitExportOptions) -> Unit = {},
    onConvertExportedPnkToBuildKit: (ExportedKitItem, KitExportOptions) -> Unit = { _, _ -> },
    onVerifyKit: (ExportedKitItem) -> Unit,
    onShareKit: (ExportedKitItem) -> Unit,
    onDeleteKit: (ExportedKitItem) -> Unit,
    onDismissVerifyReport: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val successColor = shellKitSuccessColor()
    val errorAccent = shellKitErrorAccent()
    val cardBorder = BorderStroke(1.dp, cs.outline.copy(alpha = 0.5f))

    var selectedTitleId by rememberSaveable {
        mutableStateOf(profiles.firstOrNull()?.titleId)
    }
    val selectedProfile = profiles.firstOrNull { it.titleId == selectedTitleId } ?: profiles.firstOrNull()

    val context = LocalContext.current
    val kitPrefs = remember(context) {
        context.getSharedPreferences("shellkit_kit_prefs", Context.MODE_PRIVATE)
    }

    var kitVersion by rememberSaveable { mutableStateOf("1.0.0") }
    var sourceLabel by rememberSaveable { mutableStateOf("") }
    var authorName by rememberSaveable {
        mutableStateOf(kitPrefs.getString("pnk_author_name", "") ?: "")
    }
    var engineOverride by rememberSaveable { mutableStateOf("auto") }
    var indexColumnCount by rememberSaveable { mutableIntStateOf(57) }
    var profileBinTarget by rememberSaveable { mutableStateOf(ProfileBinTarget.PEANUTS_0_2_2_1) }
    var showAdvanced by rememberSaveable { mutableStateOf(false) }
    var legacyExpanded by rememberSaveable { mutableStateOf(false) }
    var legacyIndexCols by rememberSaveable { mutableIntStateOf(54) }
    var legacyProfileTarget by rememberSaveable { mutableStateOf(ProfileBinTarget.PEANUTS_0_2_2_1) }

    val options = KitExportOptions(
        kitVersion = kitVersion.trim().ifEmpty { "1.0.0" },
        sourceLabel = sourceLabel.trim(),
        authorName = authorName.trim(),
        engineOverride = engineOverride,
        indexColumnCount = indexColumnCount,
        profileBinTarget = profileBinTarget,
        fpsCapMode = fpsCapMode,
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (BuildConfig.PNK_ONLY) "PNK Kits" else "Build Kits & PNK Kits",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurface,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = if (BuildConfig.PNK_ONLY) {
                            "Package any extracted profile into a PNK v1 kit."
                        } else {
                            "Package any extracted profile for Peanuts Native (Build Kit .zip or PNK v1)."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                }
                IconButton(onClick = onRefresh, enabled = !isBusy) {
                    Icon(
                        Icons.Rounded.Refresh,
                        contentDescription = "Refresh profiles & kits",
                        tint = cs.onSurface,
                    )
                }
            }
        }

        if (isBusy) {
            item {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }

        if (!lastResultMessage.isNullOrBlank()) {
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = cs.surface,
                    border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = lastResultMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurface,
                        modifier = Modifier.padding(12.dp),
                    )
                }
            }
        }

        if (verifyReport != null) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = cs.surface,
                    border = BorderStroke(1.dp, if (verifyReport.ok) successColor else errorAccent),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = if (verifyReport.ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = if (verifyReport.ok) successColor else errorAccent,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "${verifyReport.format.label} Verification",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cs.onSurface,
                                )
                            }
                            TextButton(onClick = onDismissVerifyReport) {
                                Text("Dismiss")
                            }
                        }
                        Text(
                            text = verifyReport.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurface,
                        )
                        verifyReport.errors.forEach { err ->
                            Text(
                                text = "• $err",
                                style = MaterialTheme.typography.bodySmall,
                                color = errorAccent,
                            )
                        }
                        verifyReport.warnings.forEach { warn ->
                            Text(
                                text = "• Note: $warn",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        // 1. Profile selector
        item {
            Surface(
                color = cs.surface,
                shape = RoundedCornerShape(16.dp),
                border = cardBorder,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Rounded.FolderOpen,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "1. Select Extracted Profile (${profiles.size} found)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                        )
                    }
                    if (profiles.isEmpty()) {
                        Text(
                            text = "No extracted profiles found yet. Run an extraction in the Extract tab (earlier extractions from History also appear here automatically).",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    } else {
                        profiles.forEach { prof ->
                            val isSelected = selectedProfile?.titleId == prof.titleId
                            Surface(
                                onClick = { selectedTitleId = prof.titleId },
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) cs.surface else cs.background,
                                border = BorderStroke(
                                    width = if (isSelected) 1.5.dp else 1.dp,
                                    color = if (isSelected) cs.primary else cs.outline.copy(alpha = 0.45f),
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                    ) {
                                        Text(
                                            text = prof.name,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = cs.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${prof.titleId} · ${prof.shaderCount} shaders · engine: ${prof.detectedEngine} · ${formatBytes(prof.totalBytes)}",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = cs.onSurfaceVariant,
                                        )
                                    }
                                    if (isSelected) {
                                        Spacer(Modifier.width(8.dp))
                                        Icon(
                                            Icons.Rounded.CheckCircle,
                                            contentDescription = "Selected",
                                            tint = cs.primary,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Export controls + Advanced options
        if (selectedProfile != null) {
            item {
                Surface(
                    color = cs.surface,
                    shape = RoundedCornerShape(16.dp),
                    border = cardBorder,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Rounded.Inventory2,
                                    contentDescription = null,
                                    tint = cs.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "2. Export Format",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cs.onSurface,
                                )
                            }
                            TextButton(onClick = { showAdvanced = !showAdvanced }) {
                                Icon(
                                    Icons.Rounded.Tune,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(if (showAdvanced) "Hide Options" else "Kit Options")
                            }
                        }

                        if (showAdvanced) {
                            OutlinedTextField(
                                value = kitVersion,
                                onValueChange = { kitVersion = it },
                                label = { Text("Kit Version (e.g. 1.0.0)") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = authorName,
                                onValueChange = {
                                    authorName = it
                                    kitPrefs.edit().putString("pnk_author_name", it.trim()).apply()
                                },
                                label = { Text("Author (GitHub handle, saved automatically)") },
                                placeholder = { Text("Leave blank to omit authors") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            OutlinedTextField(
                                value = sourceLabel,
                                onValueChange = { sourceLabel = it },
                                label = { Text("Source URL / Label (optional)") },
                                placeholder = { Text("Auto: peanuts-kits repo URL") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (!BuildConfig.PNK_ONLY) {
                                Text(
                                    text = "Build Kit index width (match your Peanuts Native build)",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.onSurfaceVariant,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(
                                        selected = indexColumnCount == 57,
                                        onClick = { indexColumnCount = 57 },
                                        label = { Text("57 cols (dev)") },
                                    )
                                    FilterChip(
                                        selected = indexColumnCount == 54,
                                        onClick = { indexColumnCount = 54 },
                                        label = { Text("54 cols (0.2.x)") },
                                    )
                                }
                                Text(
                                    text = "Embedded profile.bin schema (for new games)",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = cs.onSurfaceVariant,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ProfileBinTarget.values().forEach { tgt ->
                                        FilterChip(
                                            selected = profileBinTarget == tgt,
                                            onClick = { profileBinTarget = tgt },
                                            label = { Text(tgt.label) },
                                        )
                                    }
                                }
                            }
                            Text(
                                text = "PNK Engine Tag",
                                style = MaterialTheme.typography.labelMedium,
                                color = cs.onSurfaceVariant,
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                            ) {
                                listOf("auto", "ue4", "ue5", "unity", "nintendo", "custom").forEach { eng ->
                                    FilterChip(
                                        selected = engineOverride == eng,
                                        onClick = { engineOverride = eng },
                                        label = { Text(eng) },
                                    )
                                }
                            }
                        }

                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "Frame Rate Options",
                                style = MaterialTheme.typography.labelMedium,
                                color = cs.onSurfaceVariant,
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                            ) {
                                KitFpsCapMode.entries.forEach { mode ->
                                    FilterChip(
                                        selected = fpsCapMode == mode,
                                        onClick = { onSelectFpsCapMode(mode) },
                                        label = { Text(mode.chipLabel, maxLines = 1) },
                                    )
                                }
                            }
                            Text(
                                text = fpsCapMode.note,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }

                        if (BuildConfig.PNK_ONLY) {
                            Button(
                                onClick = { onExportPnkKit(selectedProfile, options) },
                                enabled = !isBusy,
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = cs.primary,
                                    contentColor = cs.onPrimary,
                                ),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Icon(Icons.Rounded.Inventory2, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Export PNK Kit (v1)", fontWeight = FontWeight.SemiBold)
                            }
                            Text(
                                text = "Exported PNK v1 kits are saved in Download/ShellKit_Kits/pnk-kits/ and ready to verify or share.",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Button(
                                    onClick = { onExportBuildKit(selectedProfile, options) },
                                    enabled = !isBusy,
                                    modifier = Modifier.weight(1f),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = cs.primary,
                                        contentColor = cs.onPrimary,
                                    ),
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Text(
                                        "Build Kit (.zip)",
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                OutlinedButton(
                                    onClick = { onExportPnkKit(selectedProfile, options) },
                                    enabled = !isBusy,
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Text(
                                        "PNK Kit (v1)",
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            OutlinedButton(
                                onClick = { onExportBoth(selectedProfile, options) },
                                enabled = !isBusy,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Icon(Icons.Rounded.Inventory2, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Export Both (Build Kit + PNK v1)", fontWeight = FontWeight.SemiBold)
                            }
                            Text(
                                text = "How to import Build Kit in Peanuts Native: Settings › App › Build kits › turn on Allow unsigned build kits › tap Use a kit file… and pick kit-<TID>-unsigned.zip from Download/ShellKit_Kits/build-kits/.",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }

        // 2b. Full-only: Convert any .pnk v1 file into a 0.2.2/dev Unsigned Build Kit (.zip)
        if (!BuildConfig.PNK_ONLY) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = cs.surface,
                    border = cardBorder,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Convert PNK / Completed PNK to Build Kit (.zip)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                        )
                        Text(
                            text = "Pick any PNK kit or completed PNK kit (from ShellKit, Peanuts PNK Maker fork, or 0.2.2 dev) to generate an unsigned Build Kit (.zip) for your chosen target.",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                        ) {
                            ProfileBinTarget.entries.forEach { target ->
                                FilterChip(
                                    selected = profileBinTarget == target,
                                    onClick = { profileBinTarget = target },
                                    label = { Text(target.label) },
                                )
                            }
                        }
                        Text(
                            text = "Supports profile/game.tsv, completed PNK shader sets & pipeline keys, and runtime.toml-only PNK kits (synthesizes game.tsv + profile.bin automatically).",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                        OutlinedButton(
                            onClick = { onConvertPnkFileToBuildKit(options) },
                            enabled = !isBusy,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Pick PNK File to Convert", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        // 3. Exported kits list
        val visibleKits = if (BuildConfig.PNK_ONLY) {
            exportedKits.filter { it.format == KitFormat.PNK_V1 }
        } else {
            exportedKits
        }
        item {
            Text(
                text = if (BuildConfig.PNK_ONLY) "Exported PNK Kits (${visibleKits.size})" else "Exported Kits (${visibleKits.size})",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = cs.onSurface,
            )
        }

        if (visibleKits.isEmpty()) {
            item {
                Surface(
                    color = cs.surface,
                    shape = RoundedCornerShape(16.dp),
                    border = cardBorder,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = if (BuildConfig.PNK_ONLY) {
                            "No PNK kits exported yet. Select a profile above and export a PNK Kit."
                        } else {
                            "No kits exported yet. Select a profile above and export a Build Kit (.zip) or PNK Kit."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        } else {
            items(visibleKits, key = { it.file.absolutePath }) { item ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = cs.surface,
                    border = cardBorder,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = item.file.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${item.format.label} · ${item.titleId} · ${formatBytes(item.sizeBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                            if (!item.publicPath.isNullOrBlank()) {
                                Text(
                                    text = item.publicPath,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = cs.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedButton(
                                onClick = { onVerifyKit(item) },
                                enabled = !isBusy,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Icon(Icons.Rounded.VerifiedUser, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Verify", fontWeight = FontWeight.SemiBold)
                            }
                            Button(
                                onClick = { onShareKit(item) },
                                enabled = !isBusy,
                                modifier = Modifier.weight(1f),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = cs.primary,
                                    contentColor = cs.onPrimary,
                                ),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Share", fontWeight = FontWeight.SemiBold)
                            }
                            IconButton(
                                onClick = { onDeleteKit(item) },
                                enabled = !isBusy,
                            ) {
                                Icon(
                                    Icons.Rounded.DeleteOutline,
                                    contentDescription = "Delete kit",
                                    tint = errorAccent,
                                )
                            }
                        }
                        if (!BuildConfig.PNK_ONLY && item.format == KitFormat.PNK_V1) {
                            OutlinedButton(
                                onClick = { onConvertExportedPnkToBuildKit(item, options) },
                                enabled = !isBusy,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Icon(Icons.Rounded.Inventory2, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Convert to Build Kit (.zip)", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }

        // 4. PNK-only: Collapsed Legacy Build Kits (Peanuts Native 0.2.2) section at the bottom
        if (BuildConfig.PNK_ONLY) {
            item {
                val legacyBuildKits = exportedKits.filter { it.format == KitFormat.BUILD_KIT }
                val savedPnkKits = exportedKits.filter { it.format == KitFormat.PNK_V1 }
                val legacyOptions = KitExportOptions(
                    kitVersion = kitVersion.trim().ifEmpty { "1.0.0" },
                    sourceLabel = "ShellKit legacy 0.2.2 unsigned build kit",
                    engineOverride = engineOverride,
                    indexColumnCount = legacyIndexCols,
                    profileBinTarget = legacyProfileTarget,
                    fpsCapMode = fpsCapMode,
                )
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = cs.surface,
                    border = cardBorder,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(
                                    Icons.Rounded.Inventory2,
                                    contentDescription = null,
                                    tint = cs.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Column {
                                    Text(
                                        text = "Legacy Build Kits (0.2.2)",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = cs.onSurface,
                                    )
                                    Text(
                                        text = "Only for users still on Peanuts Native 0.2.2",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = cs.onSurfaceVariant,
                                    )
                                }
                            }
                            TextButton(onClick = { legacyExpanded = !legacyExpanded }) {
                                Text(if (legacyExpanded) "Hide" else "Show")
                            }
                        }

                        if (legacyExpanded) {
                            Text(
                                text = "Build Kit target (match your Peanuts Native 0.2.2 build)",
                                style = MaterialTheme.typography.labelMedium,
                                color = cs.onSurfaceVariant,
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                            ) {
                                FilterChip(
                                    selected = legacyIndexCols == 54,
                                    onClick = { legacyIndexCols = 54 },
                                    label = { Text("54 cols (0.2.x)") },
                                )
                                FilterChip(
                                    selected = legacyIndexCols == 57,
                                    onClick = { legacyIndexCols = 57 },
                                    label = { Text("57 cols (dev)") },
                                )
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                            ) {
                                ProfileBinTarget.entries.forEach { target ->
                                    FilterChip(
                                        selected = legacyProfileTarget == target,
                                        onClick = { legacyProfileTarget = target },
                                        label = { Text(target.label) },
                                    )
                                }
                            }

                            Text(
                                text = "Frame Rate Options",
                                style = MaterialTheme.typography.labelMedium,
                                color = cs.onSurfaceVariant,
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                            ) {
                                KitFpsCapMode.entries.forEach { mode ->
                                    FilterChip(
                                        selected = fpsCapMode == mode,
                                        onClick = { onSelectFpsCapMode(mode) },
                                        label = { Text(mode.chipLabel, maxLines = 1) },
                                    )
                                }
                            }
                            Text(
                                text = fpsCapMode.note,
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )

                            if (selectedProfile != null) {
                                Button(
                                    onClick = { onExportBuildKit(selectedProfile, legacyOptions) },
                                    enabled = !isBusy,
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = cs.primary,
                                        contentColor = cs.onPrimary,
                                    ),
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Icon(Icons.Rounded.Inventory2, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        "Create Legacy Build Kit (.zip)",
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            } else {
                                Text(
                                    text = "Extract a game first to create a Legacy Build Kit from it, or convert any .pnk file below.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                            }

                            OutlinedButton(
                                onClick = { onConvertPnkFileToBuildKit(legacyOptions) },
                                enabled = !isBusy,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Pick .pnk File to Convert", fontWeight = FontWeight.SemiBold)
                            }

                            if (savedPnkKits.isNotEmpty()) {
                                Text(
                                    text = "Or convert a saved PNK kit:",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = cs.onSurfaceVariant,
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                ) {
                                    savedPnkKits.forEach { pnkItem ->
                                        OutlinedButton(
                                            onClick = { onConvertExportedPnkToBuildKit(pnkItem, legacyOptions) },
                                            enabled = !isBusy,
                                            shape = RoundedCornerShape(10.dp),
                                        ) {
                                            Text(
                                                pnkItem.file.name,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }

                            Text(
                                text = "Import in Peanuts Native 0.2.2: Settings › App › Build kits › Allow unsigned build kits › Use a kit file… (saved in Download/ShellKit_Kits/build-kits/).",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )

                            if (legacyBuildKits.isNotEmpty()) {
                                Text(
                                    text = "Exported Legacy Build Kits (${legacyBuildKits.size})",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = cs.onSurface,
                                )
                                legacyBuildKits.forEach { item ->
                                    Surface(
                                        color = cs.surfaceVariant.copy(alpha = 0.4f),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Column(
                                            modifier = Modifier.padding(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = item.file.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold,
                                                color = cs.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = "${item.titleId} · ${formatBytes(item.sizeBytes)}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = cs.onSurfaceVariant,
                                            )
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                OutlinedButton(
                                                    onClick = { onVerifyKit(item) },
                                                    enabled = !isBusy,
                                                    modifier = Modifier.weight(1f),
                                                    shape = RoundedCornerShape(10.dp),
                                                ) {
                                                    Icon(Icons.Rounded.VerifiedUser, contentDescription = null, modifier = Modifier.size(16.dp))
                                                    Spacer(Modifier.width(4.dp))
                                                    Text("Verify")
                                                }
                                                Button(
                                                    onClick = { onShareKit(item) },
                                                    enabled = !isBusy,
                                                    modifier = Modifier.weight(1f),
                                                    shape = RoundedCornerShape(10.dp),
                                                ) {
                                                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                                    Spacer(Modifier.width(4.dp))
                                                    Text("Share")
                                                }
                                                IconButton(
                                                    onClick = { onDeleteKit(item) },
                                                    enabled = !isBusy,
                                                ) {
                                                    Icon(
                                                        Icons.Rounded.DeleteOutline,
                                                        contentDescription = "Delete kit",
                                                        tint = errorAccent,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}
