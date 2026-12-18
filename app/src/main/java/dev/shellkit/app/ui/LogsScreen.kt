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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.shellkit.app.data.LogEntry
import dev.shellkit.app.data.LogLevel
import dev.shellkit.app.ui.theme.ShellKitColors

@Composable
fun LogsScreen(
    entries: List<LogEntry>,
    onCopyLogs: (String) -> Unit,
    onShareLogs: (String) -> Unit,
) {
    var selectedLevel by remember { mutableStateOf<LogLevel?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    val filtered = remember(entries, selectedLevel, searchQuery) {
        val q = searchQuery.trim().lowercase()
        entries.filter { entry ->
            (selectedLevel == null || entry.level == selectedLevel) &&
                (q.isEmpty() ||
                    entry.message.lowercase().contains(q) ||
                    entry.tag.lowercase().contains(q))
        }
    }

    LaunchedEffect(filtered.size) {
        if (filtered.isNotEmpty()) {
            listState.animateScrollToItem(filtered.lastIndex)
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Terminal, contentDescription = null, tint = ShellKitColors.Accent)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Build Logs (${filtered.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Row {
                val exportText = filtered.joinToString("\n") { it.formatLine() }
                IconButton(onClick = { onCopyLogs(exportText) }, enabled = filtered.isNotEmpty()) {
                    Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy logs")
                }
                IconButton(onClick = { onShareLogs(exportText) }, enabled = filtered.isNotEmpty()) {
                    Icon(Icons.Rounded.Share, contentDescription = "Share logs")
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text("Filter logs by tag or message...") },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(),
        )

        Spacer(Modifier.height(8.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = selectedLevel == null,
                onClick = { selectedLevel = null },
                label = { Text("All") },
            )
            LogLevel.entries.forEach { level ->
                FilterChip(
                    selected = selectedLevel == level,
                    onClick = { selectedLevel = if (selectedLevel == level) null else level },
                    label = { Text(level.name) },
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        Surface(
            color = ShellKitColors.Surface,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, ShellKitColors.Border),
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            if (filtered.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Terminal,
                        contentDescription = null,
                        tint = ShellKitColors.TextSecondary,
                        modifier = Modifier.size(32.dp),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "No log lines yet. Start a build or integrity check to inspect live output.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ShellKitColors.TextSecondary,
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(filtered) { entry ->
                        val color = when (entry.level) {
                            LogLevel.INFO -> ShellKitColors.TextPrimary
                            LogLevel.WARN -> ShellKitColors.Warning
                            LogLevel.ERROR -> ShellKitColors.Error
                        }
                        Text(
                            text = entry.formatLine(),
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = color,
                        )
                    }
                }
            }
        }
    }
}
