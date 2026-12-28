package com.topjohnwu.magisk.ui.log

import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.compose.rememberNavigationEventDispatcherOwner
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.accompanist.drawablepainter.rememberDrawablePainter
import com.topjohnwu.magisk.core.ktx.timeDateFormat
import com.topjohnwu.magisk.core.ktx.toTime
import com.topjohnwu.magisk.core.model.su.SuLog
import com.topjohnwu.magisk.core.repository.LogSource
import com.topjohnwu.magisk.ui.component.onlyHorizontal
import com.topjohnwu.magisk.ui.component.rememberExternalStoragePermissionLauncher
import com.topjohnwu.magisk.ui.component.verticalScrollbar
import kotlinx.coroutines.launch
import com.topjohnwu.magisk.core.R as CoreR

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LogScreen(
    viewModel: LogViewModel,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val hasRoot = uiState.hasRoot
    val source = uiState.source
    val tabTitles = listOf(
        stringResource(CoreR.string.superuser),
        stringResource(if (source == LogSource.MAGISK_BUFFER) CoreR.string.km_logs_buffer else CoreR.string.magisk)
    )
    val pagerState = rememberPagerState(pageCount = { tabTitles.size })
    val isMagiskLogPage = !hasRoot || pagerState.currentPage == 1
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    var searching by remember(isMagiskLogPage, source) { mutableStateOf(false) }
    var query by remember(isMagiskLogPage, source) { mutableStateOf("") }
    val compact = isMagiskLogPage &&
        LocalWindowInfo.current.containerDpSize.width < 240.dp + 160.dp * LocalDensity.current.fontScale
    var menu by remember(compact, searching) { mutableStateOf(false) }
    NavigationBackHandler(
        state = rememberNavigationEventState(currentInfo = NavigationEventInfo.None),
        isBackEnabled = searching,
        onBackCompleted = { searching = false; query = "" },
    )
    val filter = query.trim()
    var level by remember(source) { mutableStateOf(LogLevel.ALL) }
    var period by remember(source) { mutableStateOf(LogPeriod.ALL) }
    var filters by remember(isMagiskLogPage) { mutableStateOf(false) }
    var export by remember { mutableStateOf<Pair<LogSource, List<MagiskLogEntry>>?>(null) }
    var confirmExport by remember { mutableStateOf(false) }
    val filtered = level != LogLevel.ALL || period != LogPeriod.ALL
    val entries = remember(uiState.magiskLogEntries, filter, level, period, uiState.loading) {
        val now = System.currentTimeMillis()
        uiState.magiskLogEntries.filter { it.matches(filter) && level.accepts(it) && period.accepts(it, now) }
    }
    val suLogs = remember(uiState.suLogs, filter) {
        if (filter.isEmpty()) uiState.suLogs.orEmpty()
        else uiState.suLogs.orEmpty().filter {
            it.appName.contains(filter, ignoreCase = true) ||
                it.packageName.contains(filter, ignoreCase = true) ||
                it.command.contains(filter, ignoreCase = true) ||
                it.fromUid.toString().contains(filter)
        }
    }
    val hasEntries = if (isMagiskLogPage) entries.isNotEmpty() else suLogs.isNotEmpty()
    val saveLog = rememberExternalStoragePermissionLauncher {
        export?.let { (origin, rows) -> viewModel.saveLog(origin, rows) }
        export = null
    }
    if (confirmExport) export?.let { (_, rows) ->
        AlertDialog(
            onDismissRequest = { export = null; confirmExport = false },
            title = { Text(stringResource(CoreR.string.km7_export_logs, rows.size)) },
            text = { Text(stringResource(CoreR.string.km7_private)) },
            confirmButton = { TextButton(onClick = { confirmExport = false; saveLog() }) {
                Text(stringResource(CoreR.string.menuSaveLog))
            } },
            dismissButton = { TextButton(onClick = { export = null; confirmExport = false }) {
                Text(stringResource(android.R.string.cancel))
            } },
        )
    }
    if (filters) {
        AlertDialog(onDismissRequest = { filters = false },
            title = { Text(stringResource(CoreR.string.km7_log_filter)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(CoreR.string.km7_log_level))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        LogLevel.entries.forEach { option ->
                            val label = when (option) {
                                LogLevel.ALL -> CoreR.string.km7_all
                                LogLevel.ERROR -> CoreR.string.km7_errors
                                LogLevel.WARNING -> CoreR.string.km7_warn
                                LogLevel.INFO -> CoreR.string.km7_info
                                LogLevel.DEBUG -> CoreR.string.km7_debug
                                LogLevel.UNKNOWN -> CoreR.string.km7_unparsed
                            }
                            FilterChip(level == option, onClick = { level = option }, label = { Text(stringResource(label)) })
                        }
                    }
                    Text(stringResource(CoreR.string.km7_log_time))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        LogPeriod.entries.forEach { option ->
                            val label = when (option) {
                                LogPeriod.ALL -> CoreR.string.km7_all
                                LogPeriod.QUARTER -> CoreR.string.km7_last15
                                LogPeriod.HOUR -> CoreR.string.km7_last60
                                LogPeriod.DAY -> CoreR.string.km7_lastday
                                LogPeriod.UNKNOWN -> CoreR.string.km7_unparsed
                            }
                            FilterChip(period == option, onClick = { period = option }, label = { Text(stringResource(label)) })
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { filters = false }) {
                Text("${stringResource(android.R.string.ok)} · ${entries.size}")
            } },
            dismissButton = { TextButton(onClick = {
                level = LogLevel.ALL
                period = LogPeriod.ALL
                query = ""
                filters = false
            }) { Text(stringResource(CoreR.string.km7_reset)) } },
        )
    }
    val textEmptyMessage = when {
        source == null -> CoreR.string.km_logs_read_failed
        filtered || filter.isNotEmpty() -> CoreR.string.km_logs_no_matches
        source == LogSource.MANAGER -> CoreR.string.km_logs_manager_empty
        else -> CoreR.string.km_logs_empty
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            val colorTransitionFraction = scrollBehavior.state.overlappedFraction
            val fraction = FastOutLinearInEasing.transform(colorTransitionFraction)
            val headerContainerColor = lerp(
                MaterialTheme.colorScheme.surface,
                MaterialTheme.colorScheme.surfaceContainer,
                fraction
            )

            Column(
                modifier = Modifier.background(headerContainerColor)
            ) {
                TopAppBar(
                    title = {
                        if (searching) {
                            val requester = remember { FocusRequester() }
                            TextField(
                                value = query,
                                onValueChange = { query = it },
                                placeholder = { Text(stringResource(CoreR.string.hide_search)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().focusRequester(requester),
                            )
                            LaunchedEffect(requester) { requester.requestFocus() }
                        } else {
                            Text(
                                stringResource(if (hasRoot || compact) CoreR.string.logs else CoreR.string.km_logs_manager),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    actions = {
                        if (!searching) {
                            if (!compact) IconButton(onClick = viewModel::startLoading, enabled = !uiState.loading) {
                                Icon(Icons.Default.Refresh, stringResource(CoreR.string.km_logs_refresh))
                            }
                            IconButton(onClick = { searching = true }, enabled = hasEntries) {
                                Icon(Icons.Default.Search, stringResource(CoreR.string.hide_search))
                            }
                        }
                        if (isMagiskLogPage) {
                            IconButton(onClick = { filters = true }, enabled = source != null) {
                                Icon(Icons.Default.FilterList, stringResource(CoreR.string.km7_log_filter),
                                    tint = if (filtered) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = {
                                if (source != null) {
                                    export = source to entries
                                    confirmExport = true
                                }
                            }, enabled = entries.isNotEmpty()) {
                                Icon(
                                    imageVector = Icons.Default.Download,
                                    contentDescription = stringResource(CoreR.string.menuSaveLog),
                                )
                            }
                        }
                        if (searching) {
                            IconButton(onClick = { searching = false; query = "" }) {
                                Icon(Icons.Default.Close, stringResource(CoreR.string.close))
                            }
                        } else {
                            val clearLabel = if (isMagiskLogPage && source?.cutoffKey != null) {
                                CoreR.string.km_logs_clear_local
                            } else {
                                CoreR.string.menuClearLog
                            }
                            val canClear = hasEntries && (!isMagiskLogPage || !filtered)
                            val clear: () -> Unit = {
                                menu = false
                                if (!isMagiskLogPage) viewModel.clearSuLog()
                                else if (source != null) viewModel.clearTextLog(source)
                            }
                            if (compact) Box {
                                IconButton(onClick = { menu = true }) {
                                    Icon(Icons.Default.MoreVert, stringResource(CoreR.string.km_wifi_more))
                                }
                                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(CoreR.string.km_logs_refresh)) },
                                        enabled = !uiState.loading,
                                        onClick = { menu = false; viewModel.startLoading() },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(clearLabel)) },
                                        enabled = canClear,
                                        onClick = clear,
                                    )
                                }
                            } else IconButton(enabled = canClear, onClick = clear) {
                                Icon(Icons.Default.Delete, stringResource(clearLabel))
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = Color.Transparent,
                        scrolledContainerColor = Color.Transparent,
                    ),
                    scrollBehavior = scrollBehavior
                )
                if (hasRoot) {
                    PrimaryTabRow(
                        selectedTabIndex = pagerState.currentPage,
                        containerColor = Color.Transparent,
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .widthIn(max = 960.dp)
                            .fillMaxWidth()
                    ) {
                        tabTitles.forEachIndexed { index, title ->
                            Tab(
                                selected = pagerState.currentPage == index,
                                onClick = { scope.launch { pagerState.animateScrollToPage(index) } },
                                text = { Text(title) }
                            )
                        }
                    }
                }
            }
        }
    ) { padding ->
        if (uiState.loading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator()
            }
        } else if (!hasRoot) {
            MagiskLogTab(
                entries = entries,
                emptyMessage = textEmptyMessage,
                nestedScrollConnection = scrollBehavior.nestedScrollConnection,
                contentPadding = padding,
                modifier = Modifier
                    .fillMaxSize()
                    .consumeWindowInsets(padding),
            )
        } else {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxSize()
                    .consumeWindowInsets(padding),
                beyondViewportPageCount = 0,
            ) { page ->
                val isCurrentLogPage = pagerState.currentPage == page
                val childOwner = rememberNavigationEventDispatcherOwner(enabled = isCurrentLogPage)
                CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides childOwner) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .focusProperties {
                                onEnter = {
                                    if (!isCurrentLogPage) {
                                        cancelFocusChange()
                                    }
                                }
                                onExit = {
                                    if (requestedFocusDirection == FocusDirection.Left ||
                                        requestedFocusDirection == FocusDirection.Right
                                    ) {
                                        cancelFocusChange()
                                    }
                                }
                            }
                            .focusGroup()
                    ) {
                        when (page) {
                            0 -> SuLogTab(
                                logs = suLogs,
                                emptyMessage = when {
                                    uiState.suLogs == null -> CoreR.string.km_logs_read_failed
                                    filter.isNotEmpty() -> CoreR.string.km_logs_no_matches
                                    else -> CoreR.string.km_logs_empty
                                },
                                nestedScrollConnection = scrollBehavior.nestedScrollConnection,
                                contentPadding = padding,
                            )
                            1 -> MagiskLogTab(
                                entries = entries,
                                emptyMessage = textEmptyMessage,
                                nestedScrollConnection = scrollBehavior.nestedScrollConnection,
                                contentPadding = padding,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SuLogTab(
    logs: List<SuLog>,
    emptyMessage: Int,
    nestedScrollConnection: NestedScrollConnection,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    Column(modifier = modifier.fillMaxSize()) {
        if (logs.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(contentPadding)
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(emptyMessage),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            val gridState = rememberLazyGridState()
            LazyVerticalGrid(
                columns = GridCells.Adaptive(320.dp),
                state = gridState,
                modifier = Modifier
                    .weight(1f)
                    .nestedScroll(nestedScrollConnection)
                    .padding(contentPadding.onlyHorizontal())
                    .verticalScrollbar(
                        gridState,
                        contentPadding = PaddingValues(
                            top = contentPadding.calculateTopPadding() + 12.dp,
                            bottom = contentPadding.calculateBottomPadding() + 12.dp,
                        ),
                    ),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    top = contentPadding.calculateTopPadding() + 12.dp,
                    end = 16.dp,
                    bottom = contentPadding.calculateBottomPadding() + 12.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(
                    items = logs,
                    key = { it.id },
                    contentType = { "SuLogCard" }
                ) { log ->
                    SuLogCard(log = log)
                }
            }
        }
    }
}

@Composable
private fun SuLogCard(
    log: SuLog,
    modifier: Modifier = Modifier
) {
    val res = LocalResources.current
    val pm = LocalContext.current.packageManager
    val icon = remember(log.packageName) {
        runCatching {
            pm.getApplicationInfo(log.packageName, 0).loadIcon(pm)
        }.getOrDefault(pm.defaultActivityIcon)
    }
    val allowed = log.action >= 2

    val uidPidText = buildString {
        append("UID: ${log.toUid}  PID: ${log.fromPid}")
        if (log.target != -1) {
            val target = if (log.target == 0) "magiskd" else log.target.toString()
            append("  → $target")
        }
    }

    val details = buildString {
        if (log.context.isNotEmpty()) {
            append(res.getString(CoreR.string.selinux_context, log.context))
        }
        if (log.gids.isNotEmpty()) {
            if (isNotEmpty()) append("\n")
            append(res.getString(CoreR.string.supp_group, log.gids))
        }
        if (log.command.isNotEmpty()) {
            if (isNotEmpty()) append("\n")
            append(log.command)
        }
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Image(
                painter = rememberDrawablePainter(icon),
                contentDescription = null,
                modifier = Modifier.size(40.dp)
            )
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = log.appName,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(Modifier.width(8.dp))
                    SuActionBadge(allowed = allowed)
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = uidPidText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = log.time.toTime(timeDateFormat),
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (details.isNotEmpty()) {
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )
            Text(
                text = details,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
            )
        }
    }
}

@Composable
private fun SuActionBadge(
    allowed: Boolean,
    modifier: Modifier = Modifier
) {
    val bg = if (allowed) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.errorContainer
    val fg = if (allowed) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onErrorContainer
    val text = if (allowed) stringResource(CoreR.string.granted) else stringResource(CoreR.string.denied)
    Badge(
        modifier = modifier,
        containerColor = bg,
        contentColor = fg,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 2.dp)
        )
    }
}

@Composable
private fun MagiskLogTab(
    entries: List<MagiskLogEntry>,
    emptyMessage: Int,
    nestedScrollConnection: NestedScrollConnection,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
) {
    Column(modifier = modifier.fillMaxSize()) {
        if (entries.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(contentPadding)
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = stringResource(emptyMessage),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        } else {
            val listState = rememberLazyListState(initialFirstVisibleItemIndex = entries.size - 1)
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .nestedScroll(nestedScrollConnection)
                    .padding(contentPadding.onlyHorizontal())
                    .verticalScrollbar(
                        listState,
                        contentPadding = PaddingValues(
                            top = contentPadding.calculateTopPadding() + 12.dp,
                            bottom = contentPadding.calculateBottomPadding() + 12.dp,
                        ),
                    ),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    top = contentPadding.calculateTopPadding() + 12.dp,
                    end = 16.dp,
                    bottom = contentPadding.calculateBottomPadding() + 12.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                // A log reads top to bottom, so keep one column but cap its width
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                items(
                    items = entries,
                    contentType = { "MagiskLogCard" }
                ) { entry ->
                    MagiskLogCard(entry = entry, modifier = Modifier.widthIn(max = 960.dp))
                }
            }
        }
    }
}

@Composable
private fun MagiskLogCard(
    entry: MagiskLogEntry,
    modifier: Modifier = Modifier
) {
    var expanded by remember(entry) { mutableStateOf(false) }

    Card(
        onClick = { expanded = !expanded },
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            if (entry.isParsed) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        LogLevelBadge(level = entry.level)
                        if (entry.pid != 0) {
                            val pidTidText = if (entry.tid != 0 && entry.tid != entry.pid) {
                                "PID: ${entry.pid}  TID: ${entry.tid}"
                            } else {
                                "PID: ${entry.pid}"
                            }
                            Text(
                                text = pidTidText,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                    Text(
                        text = entry.timestamp,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                Spacer(Modifier.height(8.dp))
            }

            Text(
                text = entry.message,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (expanded) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun LogLevelBadge(
    level: Char,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val (bg, fg) = when (level) {
        'V' -> colorScheme.surfaceVariant to colorScheme.onSurfaceVariant
        'D' -> colorScheme.secondaryContainer to colorScheme.onSecondaryContainer
        'I' -> colorScheme.primaryContainer to colorScheme.onPrimaryContainer
        'W' -> colorScheme.tertiaryContainer to colorScheme.onTertiaryContainer
        'E', 'F' -> colorScheme.errorContainer to colorScheme.onErrorContainer
        else -> colorScheme.surfaceVariant to colorScheme.onSurfaceVariant
    }
    Badge(
        modifier = modifier,
        containerColor = bg,
        contentColor = fg,
    ) {
        Text(
            text = level.toString(),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 2.dp)
        )
    }
}
