package dev.shellkit.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.shellkit.app.BuildConfig
import dev.shellkit.app.data.CacheCategory
import dev.shellkit.app.data.CategoryUsage
import dev.shellkit.app.data.StorageSnapshot
import dev.shellkit.app.data.formatBytes
import dev.shellkit.app.ui.theme.ShellKitDimens

@Composable
internal fun StorageScreen(
    storage: StorageSnapshot,
    autoCleanCache: Boolean,
    onToggleAutoClean: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onClearCategory: (CacheCategory) -> Unit,
    onClearAllCache: () -> Unit,
    forkRepo: String = "delusional-png/peanuts-native-stray",
    onForkRepoChange: (String) -> Unit = {},
    autoBuildTestApk: Boolean = true,
    onToggleAutoBuildTestApk: (Boolean) -> Unit = {},
) {
    val cs = MaterialTheme.colorScheme
    val shellkitUsedBytes = storage.totalCacheBytes + storage.totalExportedBytes
    val availablePoolBytes = (storage.freeDeviceBytes + shellkitUsedBytes).coerceAtLeast(1L)
    val usedRatio = (shellkitUsedBytes.toFloat() / availablePoolBytes.toFloat()).coerceIn(0f, 1f)
    val animatedRatio by animateFloatAsState(
        targetValue = usedRatio,
        animationSpec = tween(durationMillis = 450),
        label = "storageRatio",
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(ShellKitDimens.ScreenPadding),
        verticalArrangement = Arrangement.spacedBy(ShellKitDimens.SectionGap),
    ) {
        if (!BuildConfig.PNK_ONLY) {
            item(key = "termux_fork_repo") {
                ShellKitCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Terminal, contentDescription = null, tint = cs.primary, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Termux Git Fork Repo",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "Used by one-click Push in Termux to push dm/games/<TID>/ to your fork without Ubuntu.",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = forkRepo,
                        onValueChange = onForkRepoChange,
                        singleLine = true,
                        label = { Text("owner/repo") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Auto-trigger Peanuts Test APK build",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = cs.onSurface,
                            )
                            Text(
                                "Runs build-test-apk.yml on apk-builder right after Termux pushes your branch.",
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = autoBuildTestApk,
                            onCheckedChange = onToggleAutoBuildTestApk,
                        )
                    }
                }
            }
        }
        item(key = "cache_summary") {
            ShellKitCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text(
                            text = "Generated Cache",
                            style = MaterialTheme.typography.labelLarge,
                            color = cs.onSurfaceVariant,
                        )
                        Text(
                            text = formatBytes(storage.totalCacheBytes),
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = cs.onSurface,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IconButton(onClick = onRefresh) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Refresh storage")
                        }
                        Button(
                            onClick = onClearAllCache,
                            enabled = storage.totalCacheBytes > 0L,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = cs.primary,
                                contentColor = cs.onPrimary,
                            ),
                            shape = RoundedCornerShape(ShellKitDimens.ControlRadius),
                        ) {
                            Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Clear Cache", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                LinearProgressIndicator(
                    progress = { animatedRatio },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp)),
                    color = cs.primary,
                    trackColor = cs.surfaceContainerHighest,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "ShellKit used: ${formatBytes(shellkitUsedBytes)}  |  Free on device: ${formatBytes(storage.freeDeviceBytes)}  |  Exported profiles: ${formatBytes(storage.totalExportedBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )

                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Auto-clean cache after profile export",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = cs.onSurface,
                        )
                        Text(
                            text = "Deletes temp .nup, survey heads, and shader scratch once verified.",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                        )
                    }
                    Switch(checked = autoCleanCache, onCheckedChange = onToggleAutoClean)
                }
            }
        }

        items(storage.categories, key = { it.category.name }) { usage ->
            CategoryRow(
                usage = usage,
                onClear = { onClearCategory(usage.category) },
                modifier = Modifier.animateItem(),
            )
        }
    }
}

@Composable
private fun CategoryRow(
    usage: CategoryUsage,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    ShellKitCard(
        modifier = modifier,
        contentPadding = 14.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = usage.category.label,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = cs.onSurface,
                )
                Text(
                    text = "${usage.fileCount} files  |  ${if (usage.category.isTemporary) "Temporary cache" else "Kept on Clear Cache"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                )
            }
            Text(
                text = formatBytes(usage.bytes),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (usage.bytes > 0L) cs.onSurface else cs.onSurfaceVariant,
            )
            Spacer(Modifier.width(8.dp))
            IconButton(
                onClick = onClear,
                enabled = usage.bytes > 0L,
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Clear ${usage.category.label}",
                    tint = if (usage.bytes > 0L) cs.error else cs.onSurfaceVariant.copy(alpha = 0.4f),
                )
            }
        }
    }
}
