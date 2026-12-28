package com.topjohnwu.magisk.ui.settings

import android.webkit.URLUtil
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.TextField
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.topjohnwu.magisk.ui.component.SettingSearch
import com.topjohnwu.magisk.ui.component.LocalSettingSearch
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import com.topjohnwu.magisk.core.KitsuneRelease
import com.topjohnwu.magisk.core.model.SuAuthMode
import com.topjohnwu.magisk.core.model.su.GrantConfirmation
import com.topjohnwu.magisk.core.utils.LocaleSetting
import com.topjohnwu.magisk.core.utils.MediaStoreUtils
import com.topjohnwu.magisk.ui.component.AdaptiveColumns
import com.topjohnwu.magisk.ui.component.MagiskDialog
import com.topjohnwu.magisk.ui.component.SettingsArrow
import com.topjohnwu.magisk.ui.component.SettingsDropdown
import com.topjohnwu.magisk.ui.component.SettingsSwitch
import com.topjohnwu.magisk.ui.component.SmallTitle
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import com.topjohnwu.magisk.ui.component.rememberBiometricAuth
import com.topjohnwu.magisk.ui.component.rememberNotificationPermissionLauncher
import com.topjohnwu.magisk.ui.component.verticalScrollbar
import com.topjohnwu.magisk.core.R as CoreR

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val requireAuth = rememberBiometricAuth()
    val enableCheckUpdate = rememberNotificationPermissionLauncher { viewModel.setCheckUpdate(true) }
    val enableReview = rememberNotificationPermissionLauncher {
        requireAuth { viewModel.setReviewDenials(true) }
    }

    LifecycleResumeEffect(viewModel) {
        viewModel.refreshEnvironment()
        onPauseOrDispose {}
    }

    SettingsContent(
        uiState = uiState,
        onOpenSystemLocale = {
            context.startActivity(LocaleSetting.localeSettingsIntent)
        },
        onLanguageSelected = viewModel::setLanguage,
        onColorModeSelected = viewModel::setColorMode,
        onUpdateChannelSelected = viewModel::setUpdateChannel,
        onOpenCustomUrlDialog = viewModel::openCustomChannelUrlDialog,
        onSaveCustomUrl = viewModel::saveCustomChannelUrl,
        onToggleDoh = viewModel::setDoh,
        // Update notifications need the notification permission
        onToggleCheckUpdate = { enabled ->
            if (enabled) enableCheckUpdate() else viewModel.setCheckUpdate(false)
        },
        onOpenDownloadPathDialog = viewModel::openDownloadPathDialog,
        onSaveDownloadPath = viewModel::saveDownloadPath,
        onToggleRandomPackageName = viewModel::setRandomPackageName,
        onCreateHosts = viewModel::createHosts,
        onToggleZygisk = viewModel::toggleZygisk,
        onToggleDenyList = viewModel::toggleDenyList,
        // Drop taps while a screen transition runs, so a quick second tap can't push again
        onNavigateToDenyList = dropUnlessResumed { viewModel.navigateToDenyList() },
        onAuthModeSelected = { mode ->
            requireAuth.changeMode(mode) { viewModel.setSuAuthMode(mode) }
        },
        onMultiuserModeSelected = viewModel::setMultiuserMode,
        onNamespaceModeSelected = viewModel::setNamespaceMode,
        onNotificationModeSelected = viewModel::setNotificationMode,
        onTimeoutSelected = viewModel::setConfirmationTimeout,
        onToggleReauth = { enabled -> requireAuth { viewModel.setReauthOnUpdate(enabled) } },
        onToggleReview = { enabled ->
            if (enabled) enableReview() else requireAuth { viewModel.setReviewDenials(false) }
        },
        onToggleSuRestrict = viewModel::setSuRestrict,
        onDismissDialog = viewModel::dismissDialog,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsContent(
    uiState: SettingsUiState,
    onOpenSystemLocale: () -> Unit,
    onLanguageSelected: (Int) -> Unit,
    onColorModeSelected: (Int) -> Unit,
    onUpdateChannelSelected: (Int) -> Unit,
    onOpenCustomUrlDialog: () -> Unit,
    onSaveCustomUrl: (String) -> Unit,
    onToggleDoh: (Boolean) -> Unit,
    onToggleCheckUpdate: (Boolean) -> Unit,
    onOpenDownloadPathDialog: () -> Unit,
    onSaveDownloadPath: (String) -> Unit,
    onToggleRandomPackageName: (Boolean) -> Unit,
    onCreateHosts: () -> Unit,
    onToggleZygisk: (Boolean) -> Unit,
    onToggleDenyList: (Boolean) -> Unit,
    onNavigateToDenyList: () -> Unit,
    onAuthModeSelected: (SuAuthMode) -> Unit,
    onMultiuserModeSelected: (Int) -> Unit,
    onNamespaceModeSelected: (Int) -> Unit,
    onNotificationModeSelected: (Int) -> Unit,
    onTimeoutSelected: (Int) -> Unit,
    onToggleReauth: (Boolean) -> Unit,
    onToggleReview: (Boolean) -> Unit,
    onToggleSuRestrict: (Boolean) -> Unit,
    onDismissDialog: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val scrollState = rememberScrollState()
    val search = remember { SettingSearch() }
    var searching by rememberSaveable { mutableStateOf(false) }
    var jumped by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val results = rememberLazyListState()
    val focus = remember { FocusRequester() }
    NavigationBackHandler(
        state = rememberNavigationEventState(currentInfo = NavigationEventInfo.None),
        isBackEnabled = searching || jumped,
        onBackCompleted = {
            searching = jumped
            jumped = false
        },
    )

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    if (searching) {
                        TextField(
                            value = query,
                            onValueChange = {
                                query = it
                                results.requestScrollToItem(0)
                            },
                            singleLine = true,
                            placeholder = { Text(stringResource(CoreR.string.hide_search)) },
                            modifier = Modifier.fillMaxWidth().focusRequester(focus),
                        )
                        LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }
                    } else Text(stringResource(CoreR.string.settings))
                },
                actions = {
                    IconButton(onClick = {
                        if (searching) {
                            query = ""
                            results.requestScrollToItem(0)
                        }
                        jumped = false
                        searching = !searching
                    }) {
                        if (searching) Icon(Icons.Default.Close, stringResource(CoreR.string.close))
                        else Icon(Icons.Default.Search, stringResource(CoreR.string.km7_search_settings))
                    }
                },
                scrollBehavior = scrollBehavior
            )
        }
    ) { padding ->
        // Without root, the Magisk and Superuser sections are hidden, so move the
        // App section to the second column to avoid leaving it empty.
        val appSection: @Composable () -> Unit = {
            Column {
                AppSettingsSection(
                    uiState = uiState,
                    onUpdateChannelSelected = onUpdateChannelSelected,
                    onOpenCustomUrlDialog = onOpenCustomUrlDialog,
                    onToggleDoh = onToggleDoh,
                    onToggleCheckUpdate = onToggleCheckUpdate,
                    onOpenDownloadPathDialog = onOpenDownloadPathDialog,
                    onToggleRandomPackageName = onToggleRandomPackageName,
                )
            }
        }
        AdaptiveColumns(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding).consumeWindowInsets(padding)
                .focusProperties { onEnter = { if (searching) cancelFocusChange() } }
                .then(if (searching) Modifier.clearAndSetSemantics {} else Modifier)
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .verticalScrollbar(
                    scrollState,
                    contentPadding = PaddingValues(vertical = 12.dp),
                )
                .verticalScroll(scrollState)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            spacing = 16.dp,
            first = {
                CompositionLocalProvider(LocalSettingSearch provides search) {
                    Column {
                        CustomizationSection(
                            uiState = uiState,
                            onOpenSystemLocale = onOpenSystemLocale,
                            onLanguageSelected = onLanguageSelected,
                            onColorModeSelected = onColorModeSelected,
                        )
                    }
                    Column { ManagerTools() }
                    Column { com.topjohnwu.magisk.ui.home.ManagerUpdateSettings() }
                    if (uiState.hasRootSections) appSection()
                }
            },
            second = {
                CompositionLocalProvider(LocalSettingSearch provides search) {
                    if (!uiState.hasRootSections) appSection()
                    if (uiState.isMagiskInstalled) {
                        Column {
                            MagiskSection(
                                uiState = uiState,
                                onCreateHosts = onCreateHosts,
                                onToggleZygisk = onToggleZygisk,
                                onToggleDenyList = onToggleDenyList,
                                onNavigateToDenyList = onNavigateToDenyList,
                            )
                        }
                    }
                    if (uiState.isSuperUserAvailable) {
                        Column {
                            SuperuserSection(
                                uiState = uiState,
                                onAuthModeSelected = onAuthModeSelected,
                                onMultiuserModeSelected = onMultiuserModeSelected,
                                onNamespaceModeSelected = onNamespaceModeSelected,
                                onNotificationModeSelected = onNotificationModeSelected,
                                onTimeoutSelected = onTimeoutSelected,
                                onToggleReauth = onToggleReauth,
                                onToggleReview = onToggleReview,
                                onToggleSuRestrict = onToggleSuRestrict,
                            )
                        }
                    }
                }
                Column {
                    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
                    val context = LocalContext.current
                    com.topjohnwu.magisk.ui.home.ProjectCard { url ->
                        runCatching { uriHandler.openUri(url) }.onFailure {
                            android.widget.Toast.makeText(context, CoreR.string.not_available, android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            },
        )
        if (searching) {
            val backup = stringResource(CoreR.string.km6_backup)
            val terms = stringResource(CoreR.string.km7_backup_terms)
            val text = query.trim()
            val matches = search.rows.filter {
                it.title.contains(text, true) || it.description.contains(text, true) ||
                    (it.title == backup && terms.contains(text, true))
            }
            Surface(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                if (search.rows.isEmpty()) return@Surface
                LazyColumn(state = results, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
                    if (matches.isEmpty()) item { Text(stringResource(CoreR.string.km7_nothing)) }
                    items(matches) { row ->
                        SettingsArrow(row.title, summary = row.description.ifBlank { null }) {
                            if (row.open != null) row.open.invoke()
                            else {
                                searching = false
                                jumped = true
                                search.highlighted = row
                            }
                        }
                    }
                }
            }
        }
    }

    when (val dialog = uiState.activeDialog) {
        is SettingsDialog.CustomChannelUrl -> {
            UpdateChannelUrlDialog(
                initialUrl = dialog.initialUrl,
                onConfirm = onSaveCustomUrl,
                onDismiss = onDismissDialog,
            )
        }
        is SettingsDialog.DownloadPath -> {
            DownloadPathDialog(
                initialPath = dialog.initialPath,
                onConfirm = onSaveDownloadPath,
                onDismiss = onDismissDialog,
            )
        }
        null -> Unit
    }
}

// --- Customization ---

@Composable
private fun CustomizationSection(
    uiState: SettingsUiState,
    onOpenSystemLocale: () -> Unit,
    onLanguageSelected: (Int) -> Unit,
    onColorModeSelected: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    SmallTitle(text = stringResource(CoreR.string.settings_customization))
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        if (uiState.useLocaleManager) {
            val appLocale = LocaleSetting.instance.appLocale
            SettingsArrow(
                title = stringResource(CoreR.string.language),
                summary = appLocale?.getDisplayName(appLocale)
                    ?: stringResource(CoreR.string.system_default),
                onClick = onOpenSystemLocale
            )
        } else {
            SettingsDropdown(
                title = stringResource(CoreR.string.language),
                items = uiState.availableLanguages,
                selectedIndex = uiState.selectedLanguageIndex,
                onSelectedIndexChange = onLanguageSelected
            )
        }

        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 16.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )

        // Color Mode
        val colorModes = stringArrayResource(CoreR.array.color_mode).asList()
        SettingsDropdown(
            title = stringResource(CoreR.string.settings_color_mode),
            items = if (uiState.isDynamicColorSupported) colorModes else colorModes.drop(3),
            selectedIndex = uiState.selectedColorModeIndex,
            onSelectedIndexChange = onColorModeSelected
        )
    }
}

// --- App Settings ---

@Composable
private fun AppSettingsSection(
    uiState: SettingsUiState,
    onUpdateChannelSelected: (Int) -> Unit,
    onOpenCustomUrlDialog: () -> Unit,
    onToggleDoh: (Boolean) -> Unit,
    onToggleCheckUpdate: (Boolean) -> Unit,
    onOpenDownloadPathDialog: () -> Unit,
    onToggleRandomPackageName: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    SmallTitle(text = stringResource(CoreR.string.home_app_title))
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        if (KitsuneRelease.hasFeed) {
            // Update Channel
            SettingsDropdown(
                title = stringResource(CoreR.string.settings_update_channel_title),
                items = stringArrayResource(CoreR.array.update_channel).asList(),
                selectedIndex = uiState.selectedUpdateChannelIndex,
                onSelectedIndexChange = onUpdateChannelSelected
            )

            // Update Channel URL (for custom channel)
            if (uiState.isCustomChannel) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                )
                SettingsArrow(
                    title = stringResource(CoreR.string.settings_update_custom),
                    summary = uiState.customChannelUrl.ifBlank { null },
                    onClick = onOpenCustomUrlDialog
                )
            }

            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )
        }

        // DoH Toggle
        SettingsSwitch(
            title = stringResource(CoreR.string.settings_doh_title),
            summary = stringResource(CoreR.string.settings_doh_description),
            checked = uiState.dohEnabled,
            onCheckedChange = onToggleDoh
        )

        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 16.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )

        if (KitsuneRelease.hasFeed) {
            // Update Checker
            SettingsSwitch(
                title = stringResource(CoreR.string.settings_check_update_title),
                summary = stringResource(CoreR.string.settings_check_update_summary),
                checked = uiState.checkUpdateEnabled,
                onCheckedChange = onToggleCheckUpdate
            )

            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )
        }

        // Download Path
        SettingsArrow(
            title = stringResource(CoreR.string.settings_download_path_title),
            summary = uiState.downloadPathDisplay,
            onClick = onOpenDownloadPathDialog
        )

        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 16.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )

        // Random Package Name
        SettingsSwitch(
            title = stringResource(CoreR.string.settings_random_name_title),
            summary = stringResource(CoreR.string.settings_random_name_description),
            checked = uiState.randomPackageNameEnabled,
            onCheckedChange = onToggleRandomPackageName
        )
    }
}

// --- Magisk ---

@Composable
private fun MagiskSection(
    uiState: SettingsUiState,
    onCreateHosts: () -> Unit,
    onToggleZygisk: (Boolean) -> Unit,
    onToggleDenyList: (Boolean) -> Unit,
    onNavigateToDenyList: () -> Unit,
    modifier: Modifier = Modifier
) {
    SmallTitle(text = stringResource(CoreR.string.magisk))
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        // Systemless Hosts
        SettingsArrow(
            title = stringResource(CoreR.string.settings_hosts_title),
            summary = stringResource(CoreR.string.settings_hosts_summary),
            onClick = onCreateHosts
        )

        if (uiState.isZygiskSupported) {
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )

            // Zygisk
            SettingsSwitch(
                title = stringResource(CoreR.string.zygisk),
                summary = stringResource(
                    if (uiState.isZygiskPendingReboot) CoreR.string.reboot_apply_change
                    else CoreR.string.settings_zygisk_summary
                ),
                checked = uiState.zygiskEnabled,
                onCheckedChange = onToggleZygisk
            )

            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )

            // DenyList
            SettingsSwitch(
                title = stringResource(CoreR.string.settings_denylist_title),
                summary = stringResource(CoreR.string.settings_denylist_summary),
                checked = uiState.denyListEnabled,
                onCheckedChange = onToggleDenyList
            )

            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )

            // DenyList Config
            SettingsArrow(
                title = stringResource(CoreR.string.settings_denylist_config_title),
                openFromSearch = true,
                summary = stringResource(CoreR.string.settings_denylist_config_summary),
                onClick = onNavigateToDenyList
            )
        }
    }
}

// --- Superuser ---

@Composable
private fun SuperuserSection(
    uiState: SettingsUiState,
    onAuthModeSelected: (SuAuthMode) -> Unit,
    onMultiuserModeSelected: (Int) -> Unit,
    onNamespaceModeSelected: (Int) -> Unit,
    onNotificationModeSelected: (Int) -> Unit,
    onTimeoutSelected: (Int) -> Unit,
    onToggleReauth: (Boolean) -> Unit,
    onToggleReview: (Boolean) -> Unit,
    onToggleSuRestrict: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    SmallTitle(text = stringResource(CoreR.string.superuser))
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
    ) {
        val authModes = stringArrayResource(CoreR.array.kitsune_auth_modes).asList()
        val unreadable = uiState.suAuthMode == SuAuthMode.UNAVAILABLE
        val unavailable = !uiState.strongBiometricsAvailable &&
            uiState.suAuthMode == SuAuthMode.BIOMETRIC
        SettingsDropdown(
            title = stringResource(CoreR.string.settings_su_auth_title),
            summary = when {
                unreadable -> stringResource(CoreR.string.kitsune_auth_unreadable)
                !uiState.isDeviceSecure -> stringResource(CoreR.string.settings_su_auth_insecure)
                unavailable -> stringResource(CoreR.string.kitsune_auth_unavailable)
                else -> null
            },
            items = if (uiState.strongBiometricsAvailable || unavailable) authModes
                else authModes.dropLast(1),
            selectedIndex = uiState.suAuthMode.value,
            enabled = uiState.isDeviceSecure && !uiState.savingAuthMode && !unavailable && !unreadable,
            onSelectedIndexChange = { onAuthModeSelected(SuAuthMode.fromStored(it)) }
        )

        if (uiState.isMultiuserSupported) {
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )

            // Multiuser Mode
            val multiuserSummaries = stringArrayResource(CoreR.array.multiuser_summary)
            SettingsDropdown(
                title = stringResource(CoreR.string.multiuser_mode),
                summary = multiuserSummaries.getOrElse(uiState.selectedMultiuserModeIndex) { "" },
                items = stringArrayResource(CoreR.array.multiuser_mode).asList(),
                selectedIndex = uiState.selectedMultiuserModeIndex,
                enabled = uiState.isMultiuserEditable,
                onSelectedIndexChange = onMultiuserModeSelected
            )
        }

        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 16.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )

        // Mount Namespace Mode
        val namespaceSummaries = stringArrayResource(CoreR.array.namespace_summary)
        SettingsDropdown(
            title = stringResource(CoreR.string.mount_namespace_mode),
            summary = namespaceSummaries.getOrElse(uiState.selectedNamespaceModeIndex) { "" },
            items = stringArrayResource(CoreR.array.namespace).asList(),
            selectedIndex = uiState.selectedNamespaceModeIndex,
            onSelectedIndexChange = onNamespaceModeSelected
        )

        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 16.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )

        SettingsDropdown(
            title = stringResource(CoreR.string.kitsune_confirm_timeout),
            items = GrantConfirmation.seconds.map { stringResource(CoreR.string.kitsune_seconds, it) },
            selectedIndex = uiState.confirmationTimeoutIndex,
            onSelectedIndexChange = onTimeoutSelected
        )

        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 16.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
        )

        // SU Notification
        SettingsDropdown(
            title = stringResource(CoreR.string.superuser_notification),
            items = stringArrayResource(CoreR.array.su_notification).asList(),
            selectedIndex = uiState.selectedNotificationModeIndex,
            onSelectedIndexChange = onNotificationModeSelected
        )

        if (uiState.isMultiuserSupported && uiState.isMultiuserEditable) {
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )
            SettingsSwitch(
                title = stringResource(CoreR.string.kitsune_review_title),
                summary = stringResource(CoreR.string.kitsune_review_summary),
                checked = uiState.reviewDenials,
                onCheckedChange = onToggleReview
            )
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )
            SettingsSwitch(
                title = stringResource(CoreR.string.kitsune_reauth_title),
                summary = stringResource(CoreR.string.kitsune_reauth_summary),
                checked = uiState.reauthOnUpdate,
                enabled = !uiState.savingReauth,
                onCheckedChange = onToggleReauth
            )
        }

        // Restrict (version >= 30.1)
        if (uiState.isSuRestrictSupported) {
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )
            SettingsSwitch(
                title = stringResource(CoreR.string.settings_su_restrict_title),
                summary = stringResource(CoreR.string.settings_su_restrict_summary),
                checked = uiState.suRestrictEnabled,
                onCheckedChange = onToggleSuRestrict
            )
        }
    }
}

// --- Dialogs ---

@Composable
private fun UpdateChannelUrlDialog(
    initialUrl: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    var url by rememberSaveable(initialUrl) { mutableStateOf(initialUrl) }
    val isValidUrl = remember(url) {
        url.isBlank() || (
            (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) &&
            URLUtil.isValidUrl(url)
        )
    }

    MagiskDialog(
        modifier = modifier,
        onDismissRequest = onDismiss,
        title = stringResource(CoreR.string.settings_update_custom_msg),
        confirmText = stringResource(android.R.string.ok),
        confirmEnabled = isValidUrl,
        onConfirm = {
            if (isValidUrl) {
                onConfirm(url)
            }
        },
        dismissText = stringResource(android.R.string.cancel),
        onDismiss = onDismiss,
        scrollable = true,
    ) {
        Column(modifier = Modifier.padding(top = 8.dp)) {
            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                isError = !isValidUrl,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun DownloadPathDialog(
    initialPath: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    var path by rememberSaveable(initialPath) { mutableStateOf(initialPath) }

    MagiskDialog(
        modifier = modifier,
        onDismissRequest = onDismiss,
        title = stringResource(CoreR.string.settings_download_path_title),
        confirmText = stringResource(android.R.string.ok),
        onConfirm = {
            onConfirm(path.trim())
        },
        dismissText = stringResource(android.R.string.cancel),
        onDismiss = onDismiss,
        scrollable = true,
    ) {
        Column {
            Text(
                text = stringResource(CoreR.string.settings_download_path_message, MediaStoreUtils.fullPath(path)),
                modifier = Modifier.padding(bottom = 8.dp)
            )
            OutlinedTextField(
                value = path,
                onValueChange = { path = it },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
