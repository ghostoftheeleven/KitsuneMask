package com.topjohnwu.magisk.ui.home

import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import com.topjohnwu.magisk.core.R
import com.topjohnwu.magisk.core.model.su.GrantConfirmation
import dev.kitsunemask.bridge.service.GrantView
import dev.kitsunemask.bridge.service.ServiceClient
import dev.kitsunemask.bridge.service.ServicePolicy
import dev.kitsunemask.bridge.service.ServiceUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.topjohnwu.magisk.R as AppR

internal enum class AccessFilter(val title: Int) {
    ALL(R.string.km_history_all),
    ALLOWED(R.string.km_shizuku_allowed),
    OTHER(R.string.km_shizuku_other),
}

internal data class ClientAccess(val app: ClientAppInfo, val grant: GrantView?) {
    val allowed get() = grant != null && !grant.denied

    fun matches(query: String, filter: AccessFilter): Boolean {
        if (filter != AccessFilter.ALL && allowed != (filter == AccessFilter.ALLOWED)) return false
        val term = query.trim()
        return app.label.contains(term, true) || app.pkg.contains(term, true)
    }
}

// Keep revocation available even if Android no longer lists an app as a client.
internal fun clientAccess(apps: List<ClientAppInfo>, grants: List<GrantView>): List<ClientAccess> {
    val approved = grants.associateBy { it.uid to it.pkg }
    val clients = apps.associateByTo(linkedMapOf()) { it.uid to it.pkg }
    for ((id, grant) in approved) {
        clients.putIfAbsent(id, ClientAppInfo(grant.pkg, grant.label, grant.uid))
    }
    return clients.map { (id, app) -> ClientAccess(app, approved[id]) }
        .sortedWith(compareByDescending<ClientAccess> { it.allowed }.thenBy { it.app.label.lowercase() })
}

@Composable
private fun StatusIcon(running: Boolean) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = CircleShape,
        color = if (running) colors.primaryContainer else colors.surfaceContainerHigh,
        contentColor = if (running) colors.onPrimaryContainer else colors.onSurfaceVariant,
    ) {
        Icon(ImageVector.vectorResource(AppR.drawable.ic_shizuku), null, Modifier.padding(10.dp).size(24.dp))
    }
}

@Composable
private fun statusText(state: ServiceUiState): String =
    if (state.running && state.mode != null) {
        stringResource(R.string.km_service_running, stringResource(modeLabel(state.mode)))
    } else stringResource(R.string.km_shizuku_stopped)

@Composable
internal fun ShizukuSummary(onClick: () -> Unit) {
    val state by ServiceClient.state.collectAsStateWithLifecycle()
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StatusIcon(state.running)
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.km_shizuku_tab), style = MaterialTheme.typography.titleMedium)
                Text(statusText(state), style = MaterialTheme.typography.bodyMedium)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShizukuScreen() {
    var selected by rememberSaveable { mutableIntStateOf(0) }
    Scaffold(
        topBar = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                TopAppBar(title = { Text(stringResource(R.string.km_shizuku_tab)) })
                PrimaryTabRow(selected, Modifier.widthIn(max = 840.dp).fillMaxWidth()) {
                    listOf(R.string.km_shizuku_service, R.string.km_shizuku_history).forEachIndexed { index, label ->
                        Tab(selected == index, onClick = { selected = index }, text = { Text(stringResource(label)) })
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding), contentAlignment = Alignment.TopCenter) {
            val content = Modifier.widthIn(max = 840.dp).fillMaxSize()
            if (selected == 0) ServicePanel(content) else ShizukuHistory(content)
        }
    }
}

@Composable
private fun ServicePanel(modifier: Modifier) {
    val context = LocalContext.current
    val state by ServiceClient.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var apps by remember { mutableStateOf<List<ClientAppInfo>?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(AccessFilter.ALL) }
    var busy by remember { mutableStateOf(false) }
    var pregrant by remember(state.serverPid) { mutableStateOf<ClientAppInfo?>(null) }
    var stop by remember(state.serverPid) { mutableStateOf(false) }

    LifecycleResumeEffect(context) {
        tick++
        onPauseOrDispose {}
    }
    LaunchedEffect(tick, state.serverPid) {
        apps = withContext(Dispatchers.IO) { loadClientApps(context) }
    }
    LaunchedEffect(state.prompts.isNotEmpty()) {
        if (state.prompts.isNotEmpty()) {
            stop = false
            pregrant = null
        }
    }
    val clients = remember(apps, state.grants) { clientAccess(apps.orEmpty(), state.grants) }
    val activeFilter = if (state.running) filter else AccessFilter.ALL
    val visible = remember(clients, query, activeFilter) { clients.filter { it.matches(query, activeFilter) } }

    fun perform(action: suspend () -> Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                if (!action()) Toast.makeText(context, R.string.km_shizuku_failed, Toast.LENGTH_SHORT).show()
            } finally {
                busy = false
            }
        }
    }

    val pid = state.serverPid
    val mode = state.mode
    val enabled = state.running && !busy && state.prompts.isEmpty()
    LazyColumn(
        modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("status") {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        StatusIcon(state.running)
                        Column {
                            Text(statusText(state), style = MaterialTheme.typography.titleMedium)
                            if (mode != null && state.running) {
                                Text(stringResource(R.string.km_service_uid_pid, mode.uid, pid),
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    if (!state.running) {
                        StoppedContent()
                    } else {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(
                                enabled = enabled,
                                onClick = dropUnlessResumed {
                                    perform {
                                        tick++
                                        ServiceClient.pushBinderNow()
                                    }
                                },
                            ) { Text(stringResource(R.string.km_service_refresh)) }
                            OutlinedButton(enabled = enabled, onClick = { stop = true }) {
                                Text(stringResource(R.string.km_service_stop))
                            }
                        }
                    }
                }
            }
        }
        item("filters") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.km_shizuku_apps), style = MaterialTheme.typography.titleMedium)
                if (apps == null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else if (clients.isEmpty()) {
                    Text(stringResource(R.string.km_service_apps_empty), style = MaterialTheme.typography.bodyMedium)
                } else {
                    if (state.running) {
                        Text(stringResource(R.string.km_shizuku_count, clients.count { it.allowed }, clients.size),
                            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(
                        stringResource(if (state.running) R.string.km_shizuku_session else R.string.km_shizuku_need_start),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text(stringResource(R.string.km_history_search)) },
                        leadingIcon = { Icon(Icons.Default.Search, null) },
                        trailingIcon = if (query.isEmpty()) null else ({
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Default.Close, stringResource(R.string.km_history_reset_search))
                            }
                        }),
                    )
                    if (state.running) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            AccessFilter.entries.forEach { option ->
                                FilterChip(selected = filter == option, onClick = { filter = option },
                                    label = { Text(stringResource(option.title)) })
                            }
                        }
                    }
                    if (visible.isEmpty()) Text(stringResource(R.string.km_shizuku_empty))
                }
            }
        }
        items(visible, key = { "${it.app.uid}/${it.app.pkg}" }) { entry ->
            val app = entry.app
            AccessRow(entry, state.running, enabled, { pregrant = app }) {
                perform { ServiceClient.setGrant(app.uid, app.pkg, ServicePolicy.GRANT_REVOKE, 0L, pid) }
            }
        }
    }
    if (enabled && mode != null) {
        if (stop) {
            AlertDialog(
                onDismissRequest = { stop = false },
                title = { Text(stringResource(R.string.km_shizuku_stop_title)) },
                text = { Text(stringResource(R.string.km_shizuku_stop_body)) },
                dismissButton = {
                    TextButton(onClick = { stop = false }) { Text(stringResource(android.R.string.cancel)) }
                },
                confirmButton = {
                    TextButton(onClick = {
                        stop = false
                        perform { ServiceClient.stopService() }
                    }) { Text(stringResource(R.string.km_service_stop)) }
                },
            )
        }
        pregrant?.let { app ->
            key(pid, app) {
                PreGrantDialog(app, mode, onDismiss = { pregrant = null }) { duration ->
                    pregrant = null
                    perform { ServiceClient.setGrant(app.uid, app.pkg, ServicePolicy.GRANT_ALLOW, duration, pid) }
                }
            }
        }
    }
}

@Composable
private fun AccessRow(entry: ClientAccess, running: Boolean, enabled: Boolean, allow: () -> Unit, revoke: () -> Unit) {
    val (app, grant) = entry
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(app.label, style = MaterialTheme.typography.titleMedium)
            if (app.pkg != app.label) Text(app.pkg, style = MaterialTheme.typography.bodySmall)
            if (grant != null) {
                val status = when {
                    grant.denied -> stringResource(R.string.km_service_denied_state)
                    grant.deadline == null -> stringResource(R.string.km_service_grant_session)
                    else -> {
                        var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
                        LaunchedEffect(grant.deadline) {
                            while (now < grant.deadline) {
                                delay(1000L)
                                now = SystemClock.elapsedRealtime()
                            }
                        }
                        val seconds = GrantConfirmation.secondsLeft(grant.deadline, now)
                        stringResource(R.string.km_service_remaining, seconds / 60, seconds % 60)
                    }
                }
                Text(status, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                if (grant.attachedCount > 0) {
                    Text(stringResource(R.string.km_service_attached, grant.attachedCount),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            if (running) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (grant?.denied != true) {
                    FilledTonalButton(enabled = enabled, onClick = allow) {
                        Text(stringResource(if (entry.allowed) R.string.km_shizuku_change else R.string.kitsune_grant_confirm))
                    }
                }
                if (grant != null) {
                    TextButton(enabled = enabled, onClick = revoke) {
                        Text(stringResource(if (grant.denied) R.string.km_shizuku_unblock else R.string.km_service_revoke))
                    }
                }
            }
        }
    }
}
