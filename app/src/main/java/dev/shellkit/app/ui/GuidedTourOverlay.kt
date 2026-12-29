package dev.shellkit.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private data class TourSlide(
    val icon: ImageVector,
    val title: String,
    val body: String,
)

private val TOUR_SLIDES = if (dev.shellkit.app.BuildConfig.PNK_ONLY) {
    listOf(
        TourSlide(
            icon = Icons.Rounded.Key,
            title = "1. Private Key Vault",
            body = "Import your Switch prod.keys once. It stays locked inside private app storage and is never copied into exported .pnk kits or logs.",
        ),
        TourSlide(
            icon = Icons.Rounded.Memory,
            title = "2. Fast Zero-Copy Shader Extraction",
            body = "Pick a Base .nsp or .xci (plus an optional Update) and choose Safe (J=1), Balanced (J=2), or Fast (J=4). ShellKit extracts shaders directly without unpacking the ROM.",
        ),
        TourSlide(
            icon = Icons.Rounded.VerifiedUser,
            title = "3. Export .pnk v1 Kits",
            body = "Open the PNK tab to package any extracted profile into a verified .pnk v1 kit, saved in Download/ShellKit_Kits/pnk-kits/.",
        ),
        TourSlide(
            icon = Icons.Rounded.Compress,
            title = "4. Compress & Decompress Games",
            body = "Use the Compress tab to shrink .nsp or .xci games into .nsz/.xcz (Solid or Block) or decompress them back. Original files are never modified, outputs are SHA-256 verified, and full run logs are saved in History. Decompressing works even without prod.keys.",
        ),
        TourSlide(
            icon = Icons.Rounded.Extension,
            title = "5. Shaders & Drop-In Fixes",
            body = "If a game uses an unsupported shader container, import a drop-in Shader Fix in the Shaders tab without rebuilding ShellKit.",
        ),
    )
} else {
    listOf(
        TourSlide(
            icon = Icons.Rounded.Key,
            title = "1. Private Key Vault",
            body = "Import your Switch prod.keys once. It stays locked inside private app storage and is never copied into exported profiles, logs, or reports.",
        ),
        TourSlide(
            icon = Icons.Rounded.Memory,
            title = "2. Fast Zero-Copy Profile Extraction",
            body = "Pick a Base .nsp or .xci (plus an optional Update) and choose Safe (J=1), Balanced (J=2), or Fast (J=4). ShellKit verifies integrity and extracts dm/games/<TID>/ shaders directly without unpacking the ROM.",
        ),
        TourSlide(
            icon = Icons.Rounded.VerifiedUser,
            title = "3. Push in Termux or Share .zip",
            body = "When extraction finishes, tap Push in Termux to push dm/games/<TID>/ straight to your Peanuts Native fork (no Ubuntu needed) for CI APK builds or PRs, or share the .zip to a PC.",
        ),
        TourSlide(
            icon = Icons.Rounded.History,
            title = "4. Upstream Search & Playtest Tools",
            body = "Use the Tools tab to search igawa6/peanuts-native profiles and PRs, load an existing game.tsv to update a game, analyze playtest .log files, zip .keys, or inspect profile zips.",
        ),
        TourSlide(
            icon = Icons.Rounded.Compress,
            title = "5. Compress & Decompress Games",
            body = "Use the Compress tab to shrink .nsp or .xci games into .nsz/.xcz (Solid or Block) or decompress them back with SHA-256 verification and full saved logs in History.",
        ),
        TourSlide(
            icon = Icons.Rounded.Extension,
            title = "6. Custom Shader Packs",
            body = "You can import custom shader support packs in the Shaders tab to add extra archive readers without rebuilding ShellKit.",
        ),
    )
}

@Composable
fun GuidedTourOverlay(
    onFinish: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    var index by remember { mutableIntStateOf(0) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f))
            .padding(20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = cs.surface),
            border = BorderStroke(1.dp, cs.primary.copy(alpha = 0.55f)),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        ) {
            Column(modifier = Modifier.padding(20.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Quick Tour",
                        style = MaterialTheme.typography.labelLarge,
                        color = cs.primary,
                    )
                    TextButton(onClick = onFinish) {
                        Text("Skip", color = cs.onSurfaceVariant)
                    }
                }

                Spacer(Modifier.height(8.dp))

                AnimatedContent(targetState = TOUR_SLIDES[index], label = "tourSlide") { slide ->
                    Column {
                        Icon(
                            imageVector = slide.icon,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(38.dp),
                        )
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = slide.title,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSurface,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = slide.body,
                            style = MaterialTheme.typography.bodyMedium,
                            color = cs.onSurfaceVariant,
                        )
                    }
                }

                Spacer(Modifier.height(22.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        TOUR_SLIDES.indices.forEach { i ->
                            Box(
                                modifier = Modifier
                                    .size(if (i == index) 10.dp else 7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (i == index) cs.primary
                                        else cs.outline
                                    )
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (index > 0) {
                            TextButton(onClick = { index -= 1 }) {
                                Text("Back")
                            }
                        }
                        Button(
                            onClick = {
                                if (index < TOUR_SLIDES.lastIndex) index += 1 else onFinish()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = cs.primary,
                                contentColor = cs.onPrimary,
                            ),
                            shape = RoundedCornerShape(10.dp),
                        ) {
                            Text(
                                text = if (index < TOUR_SLIDES.lastIndex) "Next" else "Get Started",
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}
