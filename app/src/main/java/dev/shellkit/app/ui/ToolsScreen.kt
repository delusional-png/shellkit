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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.shellkit.app.data.ToolPackInfo
import dev.shellkit.app.data.formatBytes
import dev.shellkit.app.ui.theme.ShellKitColors

@Composable
fun ToolsScreen(
    packs: List<ToolPackInfo>,
    onImportToolPack: () -> Unit,
    onTogglePack: (String, Boolean) -> Unit,
    onDeletePack: (String) -> Unit,
    onResetToBuiltIn: () -> Unit,
    onReplayTour: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = ShellKitColors.Surface),
                border = BorderStroke(1.dp, ShellKitColors.Border),
                shape = RoundedCornerShape(16.dp),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = ShellKitColors.Success,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Built-In Core Runtime (Option A)",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "Bundled inside APK (arm64-v8a). No one-time external download required.",
                                style = MaterialTheme.typography.bodySmall,
                                color = ShellKitColors.TextSecondary,
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = onImportToolPack,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ShellKitColors.Accent,
                                contentColor = Color(0xFF061319),
                            ),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Icon(Icons.Rounded.AddCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Import Reader / Pack", fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(
                            onClick = onResetToBuiltIn,
                            enabled = packs.isNotEmpty(),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Reset")
                        }
                    }
                }
            }
        }

        item {
            Text(
                text = "Custom Tool Packs & Readers (${packs.size})",
                style = MaterialTheme.typography.titleSmall,
                color = ShellKitColors.TextSecondary,
                modifier = Modifier.padding(top = 4.dp),
            )
        }

        if (packs.isEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = ShellKitColors.Surface),
                    border = BorderStroke(1.dp, ShellKitColors.Border),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Extension,
                            contentDescription = null,
                            tint = ShellKitColors.Accent,
                            modifier = Modifier.size(24.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "Drop in a .py archive reader or .sktool.zip bundle anytime to add support for new games without rebuilding the APK. Active packs load ahead of built-in scripts.",
                            style = MaterialTheme.typography.bodySmall,
                            color = ShellKitColors.TextSecondary,
                        )
                    }
                }
            }
        } else {
            items(packs, key = { it.id }) { pack ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = ShellKitColors.Surface),
                    border = BorderStroke(
                        1.dp,
                        if (pack.enabled) ShellKitColors.Accent.copy(alpha = 0.55f) else ShellKitColors.Border
                    ),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Extension,
                            contentDescription = null,
                            tint = if (pack.enabled) ShellKitColors.Accent else ShellKitColors.TextSecondary,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = pack.name,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = "${pack.kind.label}  |  ${formatBytes(pack.sizeBytes)}  |  ${pack.entryCount} file(s)",
                                style = MaterialTheme.typography.bodySmall,
                                color = ShellKitColors.TextSecondary,
                            )
                        }
                        Switch(
                            checked = pack.enabled,
                            onCheckedChange = { onTogglePack(pack.id, it) },
                        )
                        IconButton(onClick = { onDeletePack(pack.id) }) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "Remove ${pack.name}",
                                tint = ShellKitColors.Error,
                            )
                        }
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(6.dp))
            OutlinedButton(
                onClick = onReplayTour,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Rounded.HelpOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Replay First-Time Feature Tour")
            }
        }
    }
}
