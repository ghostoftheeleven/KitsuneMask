package com.topjohnwu.magisk.ui.home

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.text.format.DateUtils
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import com.topjohnwu.magisk.core.BuildConfig
import com.topjohnwu.magisk.core.Info
import com.topjohnwu.magisk.core.R
import com.topjohnwu.magisk.core.model.su.GrantConfirmation
import com.topjohnwu.magisk.ui.component.AppIcon
import com.topjohnwu.magisk.ui.navigation.LocalNavigator
import com.topjohnwu.magisk.ui.navigation.Route
import com.topjohnwu.magisk.ui.superuser.SuperuserViewModel
import com.topjohnwu.magisk.ui.superuser.soleOwner
import dev.kitsunemask.bridge.service.GrantView
import dev.kitsunemask.bridge.service.PermissionEvent
import dev.kitsunemask.bridge.service.ServiceClient
import dev.kitsunemask.bridge.service.ServiceMode
import dev.kitsunemask.bridge.service.ServicePolicy
import dev.kitsunemask.bridge.service.ServiceUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.topjohnwu.magisk.R as AppR

internal enum class AccessFilter(val title: Int) {
    ALL(R.string.km_history_all),
    ALLOWED(R.string.km_shizuku_allowed),
    OTHER(R.string.km_shizuku_other),
}

internal enum class ClientSort(val title: Int) {
    NAME(R.string.km6_shz_sort_name),
    ACCESS(R.string.km6_shz_sort_access),
    RECENT(R.string.km6_shz_sort_recent),
}

internal data class ClientAccess(val app: ClientAppInfo, val grant: GrantView?, val activity: Long = 0L) {
    val allowed get() = grant != null && !grant.denied

    fun matches(query: String, filter: AccessFilter): Boolean {
        if (filter != AccessFilter.ALL && allowed != (filter == AccessFilter.ALLOWED)) return false
        val term = query.trim()
        return app.label.contains(term, true) || app.pkg.contains(term, true)
    }
}

// Keep revocation available even if Android no longer lists an app as a client.
internal fun clientAccess(
    apps: List<ClientAppInfo>,
    grants: List<GrantView>,
    order: ClientSort = ClientSort.ACCESS,
    events: List<PermissionEvent> = emptyList(),
): List<ClientAccess> {
    val approved = grants.associateBy { it.uid to it.pkg }
    val clients = apps.associateByTo(linkedMapOf()) { it.uid to it.pkg }
    for ((id, grant) in approved) {
        clients.putIfAbsent(id, ClientAppInfo(grant.pkg, grant.label, grant.uid))
    }
    val recent = events.groupBy { it.pkg }.mapValues { (_, rows) -> rows.maxOf { it.time } }
    val byName = compareBy<ClientAccess> { it.app.label.lowercase() }.thenBy { it.app.pkg }
    val comparator = when (order) {
        ClientSort.NAME -> byName
        ClientSort.ACCESS -> compareByDescending<ClientAccess> { it.allowed }.then(byName)
        ClientSort.RECENT -> compareByDescending<ClientAccess> { it.activity }.then(byName)
    }
    return clients.map { (id, app) ->
        val grant = approved[id]
        val lastEvent = recent[app.pkg]?.takeIf { app.installedAt > 0L && it >= app.installedAt }
        ClientAccess(app, grant, maxOf(grant?.lastActiveAt ?: 0L, lastEvent ?: 0L))
    }.sortedWith(comparator)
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
internal fun ShizukuScreen(superuser: SuperuserViewModel? = null) {
    var selected by rememberSaveable { mutableIntStateOf(0) }
    var diagnostics by remember { mutableStateOf(false) }
    var client by remember { mutableStateOf<ClientAppInfo?>(null) }
    var openedFromTile by remember { mutableLongStateOf(0L) }
    val context = LocalContext.current
    val state by ServiceClient.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val tile by ShizukuTileService.clicks.collectAsStateWithLifecycle(minActiveState = Lifecycle.State.RESUMED)
    LaunchedEffect(tile, lifecycle) {
        val request = tile ?: return@LaunchedEffect
        lifecycle.currentStateFlow.first { it == Lifecycle.State.RESUMED }
        if (!ShizukuTileService.take(request)) return@LaunchedEffect
        diagnostics = false
        selected = 0
        openedFromTile = request.time
        if (Build.VERSION.SDK_INT >= 30 && !ManagerUpdateMonitor.showServiceUpdate(context) && request.shouldStart(
                SystemClock.elapsedRealtime(), ServiceClient.state.value.running, context.canReconnect()
            )
        ) {
            context.reconnectSaved()
        }
    }
    if (diagnostics && state.prompts.isEmpty()) ShizukuDiagnosticsDialog { diagnostics = false }

    Scaffold(
        topBar = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                TopAppBar(
                    title = { Text(stringResource(R.string.km_shizuku_tab)) },
                    actions = {
                        IconButton(onClick = { diagnostics = true }) {
                            Icon(Icons.Default.Info, stringResource(R.string.km6_shz_diagnostics))
                        }
                    },
                )
                PrimaryTabRow(selected, Modifier.widthIn(max = 840.dp).fillMaxWidth()) {
                    listOf(R.string.km_shizuku_service, R.string.km_shizuku_history).forEachIndexed { index, label ->
                        Tab(selected == index, onClick = { client = null; selected = index }, text = { Text(stringResource(label)) })
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding), contentAlignment = Alignment.TopCenter) {
            val content = Modifier.widthIn(max = 840.dp).fillMaxSize()
            if (selected == 0) {
                ServicePanel(content, openedFromTile, superuser) { client = it; selected = 1 }
            } else ShizukuHistory(content, client) { client = null }
        }
    }
}

private enum class ConfirmAction { STOP, RESTART }

internal fun restartAvailable(mode: ServiceMode?, rootActive: Boolean, canReconnect: Boolean) = when (mode) {
    ServiceMode.ROOT -> rootActive
    ServiceMode.ADB -> canReconnect
    null -> false
}

private fun Context.canRestart(mode: ServiceMode) =
    restartAvailable(mode, Info.env.isActive, mode == ServiceMode.ADB && canReconnect())

private suspend fun Context.restartService(mode: ServiceMode, pid: Int, resumed: () -> Boolean): Boolean {
    if (!canRestart(mode) || !ServiceClient.stopService(pid)) return false
    // The stop transaction only acknowledges the request. Wait for disconnection
    // and never replace a newer instance or switch to a different privilege mode.
    val stopped = withTimeoutOrNull(5_000L) {
        ServiceClient.state.first { !it.running || it.serverPid != pid }
    } ?: return false
    if (stopped.running || !resumed() || !canRestart(mode)) return false
    return when (mode) {
        ServiceMode.ADB -> Build.VERSION.SDK_INT >= 30 && reconnectSaved()
        ServiceMode.ROOT -> {
            if (!startRootService(this)) return false
            val current = withTimeoutOrNull(20_000L) { ServiceClient.state.first { it.running } }
            current?.mode == mode && !current.needsRestart(BuildConfig.MANAGER_VERSION_CODE)
        }
    }
}

@Composable
private fun ServicePanel(modifier: Modifier, openedFromTile: Long, superuser: SuperuserViewModel?,
                         openHistory: (ClientAppInfo) -> Unit) {
    val context = LocalContext.current
    val state by ServiceClient.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val history by ServiceClient.historyState.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    var order by rememberSaveable { mutableStateOf(ClientSort.ACCESS) }
    var tick by remember { mutableIntStateOf(0) }
    var apps by remember { mutableStateOf<List<ClientAppInfo>?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(AccessFilter.ALL) }
    var busy by remember { mutableStateOf(false) }
    var pregrant by remember(state.serverPid) { mutableStateOf<ClientAppInfo?>(null) }
    var confirmation by remember(state.serverPid) { mutableStateOf<ConfirmAction?>(null) }
    var detail by remember { mutableStateOf<ClientAppInfo?>(null) }
    var updated by remember(state.running) { mutableStateOf(ManagerUpdateMonitor.showServiceUpdate(context)) }
    val previous = remember(updated, state.running) { if (updated) ManagerUpdateMonitor.previousMode(context) else null }

    LaunchedEffect(openedFromTile) {
        if (openedFromTile > 0L) list.scrollToItem(0)
    }
    LifecycleResumeEffect(context) {
        tick++
        onPauseOrDispose {}
    }
    LaunchedEffect(tick, state.serverPid) {
        val installed = withContext(Dispatchers.IO) { loadClientApps(context) }
        if (pregrant !in installed) pregrant = null
        if (detail?.installedAt != 0L && detail !in installed) detail = null
        apps = installed
    }
    LaunchedEffect(state.prompts.isNotEmpty()) {
        if (state.prompts.isNotEmpty()) {
            detail = null
            confirmation = null
            pregrant = null
        }
    }
    val clients = remember(apps, state.grants, order, history.events) {
        clientAccess(apps.orEmpty(), state.grants, order, history.events)
    }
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
    val wireless = if (Build.VERSION.SDK_INT >= 30 && !state.running) {
        ShizukuWirelessPair.progress.collectAsStateWithLifecycle().value
    } else null
    val shortWindow = LocalWindowInfo.current.containerDpSize.height < 500.dp
    LaunchedEffect(wireless?.submitCode) {
        if (wireless?.submitCode != null) list.scrollToItem(0)
    }
    LazyColumn(
        modifier.imePadding(),
        state = list,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("status") {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            ) {
                Column(Modifier.padding(if (shortWindow) 12.dp else 16.dp),
                    verticalArrangement = Arrangement.spacedBy(if (shortWindow) 8.dp else 12.dp)) {
                    if (!shortWindow || state.running || wireless == null) Row(
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        StatusIcon(state.running)
                        Column(Modifier.weight(1f)) {
                            Text(
                                if (wireless?.inApp == true) stringResource(R.string.km_pairing_channel) else statusText(state),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            if (mode != null && state.running) {
                                Text(stringResource(R.string.km_service_uid_pid, mode.uid, pid),
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        if (state.running) {
                            IconButton(enabled = enabled, onClick = dropUnlessResumed {
                                perform {
                                    tick++
                                    ServiceClient.pushBinderNow()
                                }
                            }) { Icon(Icons.Default.Refresh, stringResource(R.string.km_service_refresh)) }
                        }
                    }
                    if (busy) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else if (!state.running) {
                        if (updated && wireless == null) {
                            Text(stringResource(R.string.km7_updated), style = MaterialTheme.typography.bodyMedium)
                            if (previous != null && context.canRestart(previous)) {
                                FilledTonalButton(onClick = { confirmation = ConfirmAction.RESTART }) {
                                    Text(stringResource(R.string.km7_resume_mode, stringResource(modeLabel(previous))))
                                }
                            }
                            TextButton(onClick = { ManagerUpdateMonitor.dismissServiceUpdate(context); updated = false }) {
                                Text(stringResource(R.string.km7_dismiss))
                            }
                        }
                        StoppedContent(wireless)
                    } else {
                        if (state.needsRestart(BuildConfig.MANAGER_VERSION_CODE)) {
                            Text(stringResource(R.string.km6_shz_version_mismatch),
                                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton(enabled = enabled, onClick = { confirmation = ConfirmAction.RESTART }) {
                                Text(stringResource(R.string.km6_shz_restart))
                            }
                            OutlinedButton(enabled = enabled, onClick = { confirmation = ConfirmAction.STOP }) {
                                Text(stringResource(R.string.km_service_stop))
                            }
                        }
                    }
                }
            }
        }
        item("filters") {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.km_shizuku_apps), Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium)
                    if (clients.size > 1) SortMenu(order) { order = it }
                }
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
            AccessRow(entry, state.running, enabled, order == ClientSort.RECENT, { detail = app }, { pregrant = app }) {
                perform { ServiceClient.setGrant(app.uid, app.pkg, ServicePolicy.GRANT_REVOKE, 0L, pid) }
            }
        }
    }
    if (!state.running && previous != null && confirmation == ConfirmAction.RESTART) {
        AlertDialog(onDismissRequest = { confirmation = null },
            title = { Text(stringResource(R.string.km7_resume_mode, stringResource(modeLabel(previous)))) },
            text = { Text(stringResource(R.string.km7_no_grants)) },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text(stringResource(android.R.string.cancel)) } },
            confirmButton = {
                TextButton(onClick = dropUnlessResumed {
                    confirmation = null
                    perform {
                        if (!context.canRestart(previous) || ServiceClient.state.value.running) false
                        else when (previous) {
                            ServiceMode.ROOT -> startRootService(context)
                            ServiceMode.ADB -> Build.VERSION.SDK_INT >= 30 && context.reconnectSaved()
                        }
                    }
                }) { Text(stringResource(android.R.string.ok)) }
            })
    }
    val current = clients.firstOrNull { it.app == detail }
    if (current != null && state.prompts.isEmpty()) {
        ClientDialog(current, state, history.events, superuser, enabled,
            dismiss = { detail = null },
            history = { detail = null; openHistory(current.app) },
            revoke = {
                perform { ServiceClient.setGrant(current.app.uid, current.app.pkg, ServicePolicy.GRANT_REVOKE, 0L, pid) }
            })
    }
    if (enabled && mode != null) {
        confirmation?.let { action ->
            val restart = action == ConfirmAction.RESTART
            val available = !restart || context.canRestart(mode)
            val text = when {
                !restart -> R.string.km_shizuku_stop_body
                !available && mode == ServiceMode.ROOT -> R.string.km6_shz_root_missing
                !available -> R.string.km6_shz_pair_missing
                mode == ServiceMode.ROOT -> R.string.km6_shz_restart_root
                else -> R.string.km6_shz_restart_wireless
            }
            val title = if (restart) R.string.km6_shz_restart_title else R.string.km_shizuku_stop_title
            AlertDialog(
                onDismissRequest = { confirmation = null },
                title = { Text(stringResource(title)) },
                text = { Text(stringResource(text)) },
                dismissButton = {
                    if (available) {
                        TextButton(onClick = { confirmation = null }) { Text(stringResource(android.R.string.cancel)) }
                    }
                },
                confirmButton = {
                    val label = when {
                        !available -> android.R.string.ok
                        restart -> R.string.km6_shz_restart
                        else -> R.string.km_service_stop
                    }
                    TextButton(onClick = dropUnlessResumed {
                        confirmation = null
                        if (available) perform {
                            if (restart) {
                                context.restartService(mode, pid) { lifecycle.currentState == Lifecycle.State.RESUMED }
                            } else ServiceClient.stopService(pid).also {
                                if (it) ManagerUpdateMonitor.observedMode(context, null, 0)
                            }
                        }
                    }) { Text(stringResource(label)) }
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
private fun SortMenu(order: ClientSort, change: (ClientSort) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(Icons.AutoMirrored.Filled.Sort,
                stringResource(R.string.km6_shz_sort, stringResource(order.title)))
        }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            ClientSort.entries.forEach { option ->
                DropdownMenuItem(
                    text = { Text(stringResource(option.title)) },
                    trailingIcon = { if (option == order) Icon(Icons.Default.Check, null) },
                    onClick = {
                        change(option)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun AccessRow(
    entry: ClientAccess,
    running: Boolean,
    enabled: Boolean,
    recent: Boolean,
    details: () -> Unit,
    allow: () -> Unit,
    revoke: () -> Unit,
) {
    val (app, grant) = entry
    Surface(onClick = details, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AppIcon(app.pkg, Modifier.size(40.dp))
                Column(Modifier.weight(1f)) {
                    Text(app.label, style = MaterialTheme.typography.titleMedium)
                    if (app.pkg != app.label) Text(app.pkg, style = MaterialTheme.typography.bodySmall)
                }
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.kitsune_app_details))
            }
            if (recent && entry.activity > 0L) {
                val time = DateUtils.formatDateTime(LocalContext.current, entry.activity,
                    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
                Text(stringResource(R.string.km6_shz_activity, time), style = MaterialTheme.typography.bodySmall)
            }
            if (grant != null) {
                Text(grantText(grant), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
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

internal fun ClientAppInfo.includes(event: PermissionEvent) =
    installedAt > 0 && uid in 10000..19999 && event.pkg == pkg && event.time >= installedAt

@Composable
private fun grantText(grant: GrantView): String {
    if (grant.denied) return stringResource(R.string.km_service_denied_state)
    val until = grant.deadline ?: return stringResource(R.string.km_service_grant_session)
    var now by remember(until) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(until) {
        while (now < until) {
            delay(1000L)
            now = SystemClock.elapsedRealtime()
        }
    }
    if (now >= until) return stringResource(R.string.km_history_expired)
    val seconds = GrantConfirmation.secondsLeft(until, now)
    return stringResource(R.string.km_service_remaining, seconds / 60, seconds % 60)
}

@Composable
private fun ClientDialog(entry: ClientAccess, state: ServiceUiState, events: List<PermissionEvent>,
                         superuser: SuperuserViewModel?, enabled: Boolean, dismiss: () -> Unit,
                         history: () -> Unit, revoke: () -> Unit) {
    val app = entry.app
    val pm = LocalContext.current.packageManager
    val navigator = LocalNavigator.current
    val recent = remember(app, events) { events.filter(app::includes).sortedByDescending { it.time }.take(3) }
    val grant = entry.grant
    val hasRule = if (superuser != null && Info.showSuperUser && app.installedAt > 0) {
        LaunchedEffect(app) { superuser.startLoading() }
        val rules by superuser.uiState.collectAsStateWithLifecycle()
        rules.policies.singleOrNull { it.uid == app.uid }?.let { !it.isSharedUid && it.packageName == app.pkg } == true
    } else false
    AlertDialog(onDismissRequest = dismiss, title = { Text(app.label) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(app.pkg, style = MaterialTheme.typography.bodySmall)
            Text(statusText(state))
            Text(when {
                !state.running -> stringResource(R.string.km7_ended)
                grant == null -> stringResource(R.string.km7_no_access)
                else -> grantText(grant)
            }, color = MaterialTheme.colorScheme.primary)
            if (grant != null && state.running) FilledTonalButton(enabled = enabled, onClick = revoke) {
                Text(stringResource(if (grant.denied) R.string.km_shizuku_unblock else R.string.km_service_revoke))
            }
            recent.forEach { event ->
                val time = DateUtils.formatDateTime(LocalContext.current, event.time,
                    DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
                Text("$time · ${eventTitle(event)}", style = MaterialTheme.typography.bodySmall)
            }
            if (app.installedAt > 0) TextButton(onClick = history) {
                Text(stringResource(R.string.km_shizuku_history))
            }
            if (hasRule) TextButton(onClick = dropUnlessResumed {
                val current = runCatching { pm.getPackageInfo(app.pkg, 0) }.getOrNull()
                if (current?.firstInstallTime == app.installedAt && pm.soleOwner(app.uid, app.pkg)) {
                    dismiss()
                    navigator.push(Route.SuperuserDetail(app.uid))
                } else dismiss()
            }) { Text(stringResource(R.string.km7_superuser)) }
        }
    }, confirmButton = { TextButton(onClick = dismiss) { Text(stringResource(android.R.string.ok)) } })
}
