package com.myapps.adblocker.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.rounded.Clear
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.myapps.adblocker.data.DnsLogEntry
import com.myapps.adblocker.data.DomainMatcher
import com.myapps.adblocker.ui.MainViewModel
import com.myapps.adblocker.ui.theme.ShieldAmber
import com.myapps.adblocker.ui.theme.ShieldEmerald
import com.myapps.adblocker.ui.theme.ShieldRed
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class LogFilter(val label: String) {
    ALL("All"),
    BLOCKED("Blocked"),
    ALLOWED("Allowed")
}

@Composable
fun LogScreen(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val logs by viewModel.logs.collectAsStateWithLifecycle()
    val stats by viewModel.stats.collectAsStateWithLifecycle()

    var filter by rememberSaveable { mutableStateOf(LogFilter.ALL) }
    var search by rememberSaveable { mutableStateOf("") }

    val filtered = remember(logs, filter, search) {
        val q = search.trim().lowercase(Locale.ROOT)
        logs.filter { entry ->
            val okFilter = when (filter) {
                LogFilter.ALL -> true
                LogFilter.BLOCKED -> entry.decision == DomainMatcher.Decision.BLOCKED
                LogFilter.ALLOWED -> entry.decision != DomainMatcher.Decision.BLOCKED
            }
            if (!okFilter) return@filter false
            if (q.isEmpty()) return@filter true
            entry.domain.contains(q) ||
                (entry.appLabel?.lowercase(Locale.ROOT)?.contains(q) == true) ||
                (entry.packageName?.lowercase(Locale.ROOT)?.contains(q) == true)
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Today: ${stats.blockedToday} blocked • ${stats.allowedToday} allowed",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Tap Allow on a domain to unbreak an app, or copy logs to share.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { viewModel.clearLogs() }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Clear log")
                        }
                    }

                    if (logs.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            AssistChip(
                                onClick = {
                                    val text = formatLogsForExport(filtered)
                                    copyToClipboard(context, "DNS Activity Log", text)
                                    viewModel.notify("Copied ${filtered.size} log entries")
                                },
                                label = { Text("Copy log") },
                                leadingIcon = {
                                    Icon(Icons.Rounded.ContentCopy, null, Modifier.size(16.dp))
                                }
                            )
                            AssistChip(
                                onClick = {
                                    val uniqueAllowed = logs
                                        .filter { it.decision != DomainMatcher.Decision.BLOCKED }
                                        .map { it.domain }
                                        .distinct()
                                        .sorted()
                                        .joinToString("\n")
                                    if (uniqueAllowed.isEmpty()) {
                                        viewModel.notify("No allowed domains yet")
                                    } else {
                                        copyToClipboard(context, "Allowed Domains", uniqueAllowed)
                                        viewModel.notify("Copied unique allowed domains")
                                    }
                                },
                                label = { Text("Copy allowed") },
                                leadingIcon = {
                                    Icon(Icons.Rounded.ContentCopy, null, Modifier.size(16.dp))
                                }
                            )
                            AssistChip(
                                onClick = {
                                    val report = formatLogsForExport(logs)
                                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                        type = "text/plain"
                                        putExtra(Intent.EXTRA_SUBJECT, "My Ad Blocker DNS Log")
                                        putExtra(Intent.EXTRA_TEXT, report)
                                    }
                                    runCatching {
                                        context.startActivity(Intent.createChooser(shareIntent, "Share DNS Log"))
                                    }
                                },
                                label = { Text("Share") },
                                leadingIcon = {
                                    Icon(Icons.Rounded.Share, null, Modifier.size(16.dp))
                                }
                            )
                        }
                    }
                }
            }
        }

        item {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("Search domain or app...") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (search.isNotEmpty()) {
                        IconButton(onClick = { search = "" }) {
                            Icon(Icons.Rounded.Clear, contentDescription = "Clear")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LogFilter.entries.forEach { option ->
                    FilterChip(
                        selected = filter == option,
                        onClick = { filter = option },
                        label = { Text(option.label) }
                    )
                }
            }
        }

        if (filtered.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 42.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (logs.isEmpty()) {
                            "No DNS activity recorded yet.\nTurn on Ad Shield and open a protected app."
                        } else {
                            "No matching queries."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            items(filtered, key = { it.id }) { entry ->
                LogEntryCard(
                    entry = entry,
                    onAllow = { viewModel.allowDomain(entry.domain) },
                    onBlock = { viewModel.blockDomain(entry.domain) }
                )
            }
        }

        item { Spacer(Modifier.height(8.dp)) }
    }
}

@Composable
private fun LogEntryCard(
    entry: DnsLogEntry,
    onAllow: () -> Unit,
    onBlock: () -> Unit
) {
    val timeFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    val timeText = remember(entry.timestampMs) { timeFormat.format(Date(entry.timestampMs)) }

    val (badgeLabel, badgeColor) = when (entry.decision) {
        DomainMatcher.Decision.BLOCKED -> "BLOCKED" to ShieldRed
        DomainMatcher.Decision.USER_ALLOWED -> "USER ALLOW" to ShieldAmber
        DomainMatcher.Decision.SAFE_ALLOWED -> "SAFE ALLOW" to ShieldEmerald
        DomainMatcher.Decision.ALLOWED -> "ALLOWED" to Color(0xFF0EA5E9)
    }

    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.domain,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = badgeColor.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = badgeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = badgeColor,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Text(
                        text = buildString {
                            append(entry.queryType)
                            append(" • ")
                            append(timeText)
                            if (!entry.appLabel.isNullOrBlank()) {
                                append(" • ")
                                append(entry.appLabel)
                            }
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(Modifier.width(8.dp))

            if (entry.decision == DomainMatcher.Decision.BLOCKED) {
                OutlinedButton(
                    onClick = onAllow,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    Text("Allow", style = MaterialTheme.typography.labelMedium)
                }
            } else {
                TextButton(
                    onClick = onBlock,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text("Block", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

private fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
}

private fun formatLogsForExport(entries: List<DnsLogEntry>): String {
    if (entries.isEmpty()) return ""
    val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    val seen = LinkedHashSet<String>()
    val sb = StringBuilder()
    entries.forEach { entry ->
        val status = entry.decision.name
        val app = entry.appLabel ?: entry.packageName ?: "unknown"
        val key = "$status|${entry.domain}|$app"
        if (seen.add(key)) {
            sb.append(fmt.format(Date(entry.timestampMs)))
                .append(" | ")
                .append(status)
                .append(" | ")
                .append(entry.queryType)
                .append(" | ")
                .append(app)
                .append(" | ")
                .append(entry.domain)
                .append('\n')
        }
    }
    return sb.toString().trimEnd()
}
