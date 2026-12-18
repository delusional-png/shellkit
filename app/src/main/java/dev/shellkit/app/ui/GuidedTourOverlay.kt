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
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Storage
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
import dev.shellkit.app.ui.theme.ShellKitColors

private data class TourSlide(
    val icon: ImageVector,
    val title: String,
    val body: String,
)

private val TOUR_SLIDES = listOf(
    TourSlide(
        icon = Icons.Rounded.Key,
        title = "1. Private Key Vault",
        body = "Import your Switch prod.keys once. It stays locked inside private app storage and is never copied into .pnk kits, logs, or reports.",
    ),
    TourSlide(
        icon = Icons.Rounded.VerifiedUser,
        title = "2. Dump Integrity Check",
        body = "Pick a Base .nsp, .xci, or .nup (plus an optional Update). ShellKit verifies dump integrity in place before building so corrupt files are caught immediately.",
    ),
    TourSlide(
        icon = Icons.Rounded.Memory,
        title = "3. Automatic Low-Storage Build",
        body = "Survey, shader extraction, and .pnk v1 packing run automatically in the background with live step animations, audio cues, and a completion notification.",
    ),
    TourSlide(
        icon = Icons.Rounded.Storage,
        title = "4. Cache Tracker & Auto-Clean",
        body = "See exactly how much temporary cache is generated and wipe it in one tap (or automatically after export) without ever touching your finished .pnk kits.",
    ),
    TourSlide(
        icon = Icons.Rounded.Extension,
        title = "5. Tool Packs & Support Reports",
        body = "Drop in custom .py readers or .sktool.zip packs anytime to add new game support. If a title is unsupported, generate a clean, key-free support request in one tap.",
    ),
)

@Composable
fun GuidedTourOverlay(
    onFinish: () -> Unit,
) {
    var index by remember { mutableIntStateOf(0) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.72f))
            .padding(20.dp),
        contentAlignment = Alignment.Center,
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = ShellKitColors.SurfaceElevated),
            border = BorderStroke(1.dp, ShellKitColors.Accent.copy(alpha = 0.55f)),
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
                        color = ShellKitColors.Accent,
                    )
                    TextButton(onClick = onFinish) {
                        Text("Skip", color = ShellKitColors.TextSecondary)
                    }
                }

                Spacer(Modifier.height(8.dp))

                AnimatedContent(targetState = TOUR_SLIDES[index], label = "tourSlide") { slide ->
                    Column {
                        Icon(
                            imageVector = slide.icon,
                            contentDescription = null,
                            tint = ShellKitColors.Accent,
                            modifier = Modifier.size(38.dp),
                        )
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = slide.title,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = ShellKitColors.TextPrimary,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = slide.body,
                            style = MaterialTheme.typography.bodyMedium,
                            color = ShellKitColors.TextSecondary,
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
                                        if (i == index) ShellKitColors.Accent
                                        else ShellKitColors.Border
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
                                containerColor = ShellKitColors.Accent,
                                contentColor = Color(0xFF061319),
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
