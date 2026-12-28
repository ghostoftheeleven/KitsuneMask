package com.topjohnwu.magisk.ui.module

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import com.topjohnwu.magisk.R
import com.topjohnwu.magisk.core.Info
import com.topjohnwu.magisk.core.di.ServiceLocator
import com.topjohnwu.magisk.core.download.DownloadEngine
import com.topjohnwu.magisk.core.model.module.OnlineModule
import com.topjohnwu.magisk.ui.MainActivity
import com.topjohnwu.magisk.ui.component.MagiskDialog
import com.topjohnwu.magisk.ui.component.MarkdownTextAsync
import com.topjohnwu.magisk.ui.component.onlyHorizontal
import com.topjohnwu.magisk.ui.component.verticalScrollbar
import com.topjohnwu.magisk.utils.textHolder
import com.topjohnwu.magisk.core.R as CoreR

private object LocalModuleZip : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModuleScreen(
    viewModel: ModuleViewModel,
    isFabAtBottom: Boolean,
    modifier: Modifier = Modifier,
    onRegisterFab: (((() -> Unit)?) -> Unit)? = null,
    contentFocusRequester: FocusRequester? = null,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val context = LocalContext.current
    var history by rememberSaveable { mutableStateOf(false) }
    var preview by rememberSaveable { mutableStateOf<Uri?>(null) }
    var disableSelection by remember { mutableStateOf<List<ModuleItem>?>(null) }
    var pendingOnlineModule by remember { mutableStateOf<OnlineModule?>(null) }
    var showOnlineDialog by rememberSaveable { mutableStateOf(false) }
    val filePicker = rememberLauncherForActivityResult(LocalModuleZip) { uri ->
        if (uri != null) preview = uri
    }
    val pick = dropUnlessResumed {
        try {
            filePicker.launch(arrayOf("application/zip", "application/x-zip-compressed"))
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(context, CoreR.string.kitsune_check_unreadable, Toast.LENGTH_SHORT).show()
        }
    }
    val showFab = !history && uiState.modules.isNotEmpty()
    DisposableEffect(onRegisterFab, showFab, filePicker) {
        onRegisterFab?.invoke(if (showFab) pick else null)
        onDispose {
            onRegisterFab?.invoke(null)
        }
    }

    preview?.let { uri ->
        ModulePreviewDialog(
            uri,
            onDismiss = { preview = null },
            onInstall = {
                preview = null
                viewModel.confirmLocalInstall(it)
            },
        )
    }
    disableSelection?.let { selection ->
        AlertDialog(
            onDismissRequest = { disableSelection = null },
            title = { Text(stringResource(CoreR.string.km_modules_disable_title, selection.size)) },
            text = { Text(stringResource(CoreR.string.km_modules_disable_note)) },
            dismissButton = {
                TextButton(onClick = { disableSelection = null }) { Text(stringResource(android.R.string.cancel)) }
            },
            confirmButton = {
                TextButton(onClick = dropUnlessResumed {
                    disableSelection = null
                    viewModel.disableAll(selection)
                }) { Text(stringResource(CoreR.string.km_modules_disable)) }
            },
        )
    }

    if (showOnlineDialog && pendingOnlineModule != null) {
        OnlineModuleDialog(
            item = pendingOnlineModule!!,
            onDownload = { install ->
                showOnlineDialog = false
                (context as? MainActivity)?.let { activity ->
                    DownloadEngine.startWithActivity(
                        activity,
                        OnlineModuleSubject(pendingOnlineModule!!, install)
                    )
                }
                pendingOnlineModule = null
            },
            onDismiss = {
                showOnlineDialog = false
                pendingOnlineModule = null
            }
        )
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                TopAppBar(
                    title = { Text(stringResource(CoreR.string.modules)) },
                    scrollBehavior = scrollBehavior,
                    actions = {
                        if (!history && uiState.modules.any { it.isEnabled }) {
                            TextButton(
                                enabled = !uiState.changing,
                                onClick = { disableSelection = uiState.modules.filter { it.isEnabled } },
                            ) { Text(stringResource(CoreR.string.km_modules_disable)) }
                        }
                    },
                )
                PrimaryTabRow(
                    selectedTabIndex = if (history) 1 else 0,
                    modifier = Modifier.widthIn(max = 840.dp).fillMaxWidth(),
                ) {
                    val first = if (uiState.available) CoreR.string.km_modules_installed else CoreR.string.km_modules_analyze
                    Tab(selected = !history, onClick = { history = false }, text = { Text(stringResource(first)) })
                    Tab(selected = history, onClick = { history = true },
                        text = { Text(stringResource(CoreR.string.km_modules_history)) })
                }
            }
        },
        floatingActionButton = {
            if (onRegisterFab == null && showFab) {
                FloatingActionButton(
                    onClick = pick,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    content = {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = stringResource(CoreR.string.module_action_install_external),
                            modifier = Modifier.size(28.dp),
                        )
                    },
                )
            }
        }
    ) { padding ->
        if (history) {
            ModuleHistoryList(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding))
            return@Scaffold
        }
        if (uiState.loading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }

        if (uiState.modules.isEmpty()) {
            EmptyModules(
                available = uiState.available,
                onPick = pick,
                modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
            )
            return@Scaffold
        }

        val listBottomPadding = padding.calculateBottomPadding() + if (isFabAtBottom) 92.dp else 12.dp
        val scrollbarBottomPadding = padding.calculateBottomPadding() + if (isFabAtBottom) 80.dp else 12.dp

        val gridState = rememberLazyStaggeredGridState()
        // Staggered, as cards expand; 360dp leaves room for the action buttons row
        LazyVerticalStaggeredGrid(
            columns = StaggeredGridCells.Adaptive(360.dp),
            state = gridState,
            modifier = Modifier
                .fillMaxSize()
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .consumeWindowInsets(padding)
                .padding(padding.onlyHorizontal())
                .verticalScrollbar(
                    gridState,
                    contentPadding = PaddingValues(
                        top = padding.calculateTopPadding() + 4.dp,
                        bottom = scrollbarBottomPadding,
                    ),
                ),
            contentPadding = PaddingValues(
                start = 12.dp,
                top = padding.calculateTopPadding() + 16.dp,
                end = 12.dp,
                bottom = listBottomPadding,
            ),
            verticalItemSpacing = 8.dp,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(
                items = uiState.modules,
                // Module ids come from module.prop and can be duplicated, directory names can't
                key = { it.module.base.name },
                contentType = { "ModuleCard" }
            ) { item ->
                val isLast = item == uiState.modules.lastOrNull()
                ModuleCard(
                    item = item,
                    viewModel = viewModel,
                    changing = uiState.changing,
                    modifier = if (isLast && contentFocusRequester != null) {
                        Modifier.focusRequester(contentFocusRequester)
                    } else Modifier,
                    onUpdateClick = { onlineModule ->
                        if (onlineModule != null && Info.isConnected.value == true) {
                            pendingOnlineModule = onlineModule
                            showOnlineDialog = true
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun EmptyModules(available: Boolean, onPick: () -> Unit, modifier: Modifier) {
    Box(modifier.verticalScroll(rememberScrollState()).padding(16.dp), contentAlignment = Alignment.TopCenter) {
        Card(
            modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(painterResource(R.drawable.ic_module), null, Modifier.size(32.dp),
                        tint = MaterialTheme.colorScheme.primary)
                    Text(
                        stringResource(if (available) CoreR.string.module_empty else CoreR.string.km_modules_empty_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                Text(
                    stringResource(CoreR.string.km_modules_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!available) {
                    Text(stringResource(CoreR.string.km_modules_unavailable), style = MaterialTheme.typography.bodySmall)
                }
                FilledTonalButton(onClick = onPick) { Text(stringResource(CoreR.string.km_modules_pick_zip)) }
            }
        }
    }
}

@Composable
private fun ModuleCard(
    item: ModuleItem,
    viewModel: ModuleViewModel,
    changing: Boolean,
    onUpdateClick: (OnlineModule?) -> Unit,
    modifier: Modifier = Modifier
) {
    val infoAlpha = if (!item.isRemoved && item.isEnabled && !item.showNotice) 1f else 0.5f
    val strikeThrough = if (item.isRemoved) TextDecoration.LineThrough else TextDecoration.None
    val colorScheme = MaterialTheme.colorScheme
    var expanded by rememberSaveable(item.module.base.name) { mutableStateOf(false) }
    val hasDescription = item.module.description.isNotBlank()

    Card(
        onClick = { expanded = !expanded },
        enabled = hasDescription,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = colorScheme.surfaceContainerLow)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Column(modifier = Modifier.alpha(infoAlpha)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 4.dp)
                    ) {
                        Text(
                            text = item.module.name,
                            style = MaterialTheme.typography.titleMedium,
                            textDecoration = strikeThrough,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = stringResource(
                                CoreR.string.module_version_author,
                                item.module.version,
                                item.module.author
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colorScheme.onSurfaceVariant,
                            textDecoration = strikeThrough,
                        )
                    }
                    Switch(
                        checked = item.isEnabled,
                        enabled = !changing,
                        onCheckedChange = { viewModel.toggleEnabled(item) },
                        // The switch is its own node, so name the module it enables
                        modifier = Modifier.semantics { contentDescription = item.module.name },
                    )
                }

                if (hasDescription) {
                    Box(
                        modifier = Modifier
                            .padding(top = 6.dp)
                            .animateContentSize(
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioLowBouncy,
                                    stiffness = Spring.StiffnessMedium
                                )
                            )
                    ) {
                        Text(
                            text = item.module.description,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colorScheme.onSurfaceVariant,
                            textDecoration = strikeThrough,
                            overflow = if (expanded) TextOverflow.Clip else TextOverflow.Ellipsis,
                            maxLines = if (expanded) Int.MAX_VALUE else 3,
                        )
                    }
                }

                if (item.showNotice) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = textHolder(item.noticeText),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = colorScheme.primary,
                    )
                }
            }

            HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                AnimatedVisibility(
                    visible = item.isEnabled && !item.isRemoved && item.showAction,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    FilledTonalButton(
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        // Drop taps while a screen transition runs, so a quick
                        // second tap can't open another screen
                        onClick = dropUnlessResumed {
                            viewModel.runAction(item.module.base.name, item.module.name)
                        },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                modifier = Modifier.size(18.dp),
                                imageVector = Icons.Default.PlayArrow,
                                contentDescription = null
                            )
                            Text(
                                text = stringResource(CoreR.string.module_action),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }

                AnimatedVisibility(
                    visible = item.showUpdate && item.updateReady,
                    enter = fadeIn(),
                    exit = fadeOut()
                ) {
                    FilledTonalButton(
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = colorScheme.tertiaryContainer,
                            contentColor = colorScheme.onTertiaryContainer
                        ),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                        onClick = { onUpdateClick(item.module.updateInfo) },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                modifier = Modifier.size(18.dp),
                                imageVector = Icons.Default.CloudUpload,
                                contentDescription = null,
                            )
                            Text(
                                text = stringResource(CoreR.string.update),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }

                FilledTonalButton(
                    colors = if (item.isRemoved) {
                        ButtonDefaults.filledTonalButtonColors()
                    } else {
                        ButtonDefaults.filledTonalButtonColors(
                            containerColor = colorScheme.errorContainer,
                            contentColor = colorScheme.onErrorContainer
                        )
                    },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                    onClick = { viewModel.toggleRemove(item) },
                    enabled = !changing && !item.isUpdated
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            modifier = Modifier.size(18.dp),
                            imageVector = if (item.isRemoved) Icons.AutoMirrored.Filled.Undo else Icons.Default.Delete,
                            contentDescription = null
                        )
                        Text(
                            text = stringResource(
                                if (item.isRemoved) CoreR.string.module_state_restore
                                else CoreR.string.module_state_remove
                            ),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OnlineModuleDialog(
    item: OnlineModule,
    onDownload: (install: Boolean) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val svc = ServiceLocator.networkService
    val title = stringResource(
        CoreR.string.repo_install_title,
        item.name, item.version, item.versionCode
    )

    MagiskDialog(
        modifier = modifier,
        onDismissRequest = onDismiss,
        title = title,
        confirmText = stringResource(CoreR.string.km_modules_download_preview),
        onConfirm = { onDownload(true) },
        dismissText = stringResource(android.R.string.cancel),
        onDismiss = onDismiss,
        neutralText = stringResource(CoreR.string.download),
        onNeutral = { onDownload(false) },
        scrollable = true,
    ) {
        MarkdownTextAsync {
            val str = svc.fetchString(item.changelog)
            if (str.length > 1000) str.substring(0, 1000) else str
        }
    }
}
