package com.topjohnwu.magisk.ui.home

import android.content.pm.PackageManager
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.topjohnwu.magisk.core.R
import com.topjohnwu.magisk.ui.component.AppIcon
import dev.kitsunemask.bridge.service.AccessAction
import dev.kitsunemask.bridge.service.HISTORY_LIMIT
import dev.kitsunemask.bridge.service.PermissionEvent
import dev.kitsunemask.bridge.service.ServiceClient
import dev.kitsunemask.bridge.service.ServiceMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ShizukuHistory(modifier: Modifier = Modifier, client: ClientAppInfo? = null, clearClient: () -> Unit = {}) {
    val context = LocalContext.current
    LaunchedEffect(context) { ServiceClient.start(context) }
    val history by ServiceClient.historyState.collectAsStateWithLifecycle()
    val packages = remember(history.events) { history.events.map { it.pkg }.toSet() }
    // Resolve current local labels for display only. Uninstalled apps still have a package ID.
    val labels by produceState(emptyMap<String, String>(), context, packages) {
        value = withContext(Dispatchers.IO) {
            packages.associateWith { context.packageManager.historyLabel(it) }
        }
    }
    var query by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf<ServiceMode?>(null) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val events = remember(history.events, labels, query, mode, client) {
        val term = query.trim()
        history.events.filter {
            (client == null || client.includes(it)) && (mode == null || it.mode == mode) &&
                (it.pkg.contains(term, true) || labels[it.pkg].orEmpty().contains(term, true))
        }
    }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (history.events.isNotEmpty() || history.failed) {
                    if (client != null) TextButton(onClick = clearClient) {
                        Text(client.pkg, Modifier.weight(1f))
                        Icon(Icons.Default.Close, stringResource(R.string.km_history_reset_search))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            modifier = Modifier.weight(1f),
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            label = { Text(stringResource(R.string.km_history_search), maxLines = 1) },
                            leadingIcon = { Icon(Icons.Default.Search, null) },
                            trailingIcon = if (query.isEmpty()) null else {
                                {
                                    IconButton(onClick = { query = "" }) {
                                        Icon(Icons.Default.Close, stringResource(R.string.km_history_reset_search))
                                    }
                                }
                            },
                        )
                        IconButton(onClick = { confirmClear = true }) {
                            Icon(Icons.Default.Delete, stringResource(R.string.km_history_clear))
                        }
                    }
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (choice in listOf(null, ServiceMode.ADB, ServiceMode.ROOT)) {
                            FilterChip(
                                selected = choice == mode,
                                onClick = { mode = choice },
                                label = { Text(modeName(choice)) },
                            )
                        }
                    }
                }
                Text(
                    stringResource(R.string.km_history_local, HISTORY_LIMIT),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (history.failed) {
                    Text(stringResource(R.string.km_history_failed), color = MaterialTheme.colorScheme.error)
                }
            }
        }
        if (events.isEmpty() && !history.failed) {
            item {
                val empty = if (history.events.isEmpty()) R.string.km_history_empty else R.string.km_history_no_matches
                Text(stringResource(empty), modifier = Modifier.padding(vertical = 12.dp))
            }
        }
        items(events) { event -> HistoryEntry(event, labels[event.pkg] ?: event.pkg) }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.km_history_clear_title)) },
            text = { Text(stringResource(R.string.km_history_clear_message)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    query = ""
                    mode = null
                    clearClient()
                    scope.launch { ServiceClient.clearHistory() }
                }) { Text(stringResource(R.string.km_history_clear), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

@Suppress("DEPRECATION")
private fun PackageManager.historyLabel(pkg: String): String = try {
    getApplicationLabel(getApplicationInfo(pkg, 0)).toString().lineSequence().first().take(80)
        .filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }.trim().ifBlank { pkg }
} catch (_: PackageManager.NameNotFoundException) {
    pkg
} catch (_: SecurityException) {
    pkg
}

@Composable
private fun HistoryEntry(event: PermissionEvent, label: String) {
    val time = DateUtils.formatDateTime(
        LocalContext.current, event.time,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_SHOW_TIME or
            DateUtils.FORMAT_ABBREV_MONTH,
    )
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AppIcon(event.pkg, Modifier.size(36.dp))
                Column(Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (label != event.pkg) {
                        Text(event.pkg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Text(eventTitle(event), style = MaterialTheme.typography.bodyMedium)
            Text(
                "${modeName(event.mode)} · $time",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun modeName(mode: ServiceMode?) = stringResource(
    when (mode) {
        ServiceMode.ADB -> R.string.km_history_adb
        ServiceMode.ROOT -> R.string.km_history_root
        null -> R.string.km_history_all
    }
)

@Composable
internal fun eventTitle(event: PermissionEvent): String = when (event.action) {
    AccessAction.GRANTED -> {
        val duration = when (event.durationMs) {
            300_000L -> R.string.km_service_grant_5m
            900_000L -> R.string.km_service_grant_15m
            3_600_000L -> R.string.km_service_grant_60m
            else -> R.string.km_history_session
        }
        stringResource(R.string.km_history_granted, stringResource(duration))
    }
    AccessAction.REQUESTED -> stringResource(R.string.km_history_requested)
    AccessAction.DECLINED -> stringResource(R.string.km_history_declined)
    AccessAction.BLOCKED -> stringResource(R.string.km_history_blocked)
    AccessAction.UNBLOCKED -> stringResource(R.string.km_history_unblocked)
    AccessAction.REVOKED -> stringResource(R.string.km_history_revoked)
    AccessAction.EXPIRED -> stringResource(R.string.km_history_expired)
    AccessAction.TIMED_OUT -> stringResource(R.string.km_history_timeout)
    AccessAction.INVALIDATED -> stringResource(R.string.km_history_invalidated)
    AccessAction.NOT_GRANTED -> stringResource(R.string.km_history_not_granted)
}
