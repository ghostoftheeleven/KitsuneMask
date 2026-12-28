package com.topjohnwu.magisk.ui.superuser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import com.topjohnwu.magisk.ui.component.onlyHorizontal
import com.topjohnwu.magisk.ui.component.rememberBiometricAuth
import com.topjohnwu.magisk.ui.component.verticalScrollbar
import com.topjohnwu.magisk.ui.navigation.LocalNavigator
import com.topjohnwu.magisk.ui.navigation.Route
import com.topjohnwu.magisk.core.R as CoreR

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SuperuserScreen(
    viewModel: SuperuserViewModel,
    isFabAtBottom: Boolean,
    modifier: Modifier = Modifier,
    onRegisterFab: (((() -> Unit)?) -> Unit)? = null,
    contentFocusRequester: FocusRequester? = null,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior()
    val navigator = LocalNavigator.current
    val requireAuth = rememberBiometricAuth()
    val toggle = rememberPolicyToggle(viewModel, requireAuth, PolicyToggle.ACCESS)
    // Drop taps while a screen transition runs, so a quick second tap can't open another screen
    val openGrant = dropUnlessResumed { navigator.push(Route.SuperuserGrant) }

    DisposableEffect(onRegisterFab) {
        onRegisterFab?.invoke(openGrant)
        onDispose {
            onRegisterFab?.invoke(null)
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(stringResource(CoreR.string.superuser)) },
                scrollBehavior = scrollBehavior
            )
        },
        floatingActionButton = {
            if (onRegisterFab == null) {
                FloatingActionButton(
                    onClick = openGrant,
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    content = {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = stringResource(CoreR.string.superuser_grant),
                            modifier = Modifier.size(28.dp),
                        )
                    },
                )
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
            return@Scaffold
        }

        var filter by rememberSaveable { mutableStateOf(PolicyFilter.ALL) }
        // The view model reloads these rows at the next expiry.
        val overview = remember(uiState.policies) {
            PolicyOverview(uiState.policies, System.currentTimeMillis() / 1000L)
        }
        val hasPolicies = overview.rows(PolicyFilter.ALL).isNotEmpty()
        val visible = overview.rows(filter)

        val listBottomPadding = padding.calculateBottomPadding() + if (isFabAtBottom) 92.dp else 12.dp
        val scrollbarBottomPadding = padding.calculateBottomPadding() + if (isFabAtBottom) 80.dp else 12.dp

        val gridState = rememberLazyGridState()
        LazyVerticalGrid(
            columns = GridCells.Adaptive(320.dp),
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
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (hasPolicies) {
                item(key = "filters", span = { GridItemSpan(maxLineSpan) }) {
                    Column {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (choice in PolicyFilter.entries) {
                                val label = when (choice) {
                                    PolicyFilter.ALL -> CoreR.string.kitsune_policy_all
                                    PolicyFilter.ALLOWED -> CoreR.string.kitsune_policy_allowed
                                    PolicyFilter.TEMPORARY -> CoreR.string.kitsune_policy_temporary
                                }
                                FilterChip(
                                    selected = filter == choice,
                                    onClick = { filter = choice },
                                    label = { Text(stringResource(label, overview.count(choice))) }
                                )
                            }
                        }
                        if (visible.isNotEmpty()) {
                            Text(
                                text = stringResource(CoreR.string.kitsune_policy_counts),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 4.dp)
                            )
                        }
                    }
                }
            }
            if (visible.isEmpty()) {
                item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                    EmptyPolicyList(if (hasPolicies) filter else PolicyFilter.ALL)
                }
            }
            items(
                items = visible,
                key = { "${it.uid}_${it.packageName}" },
                contentType = { "PolicyCard" }
            ) { item ->
                val isLast = item == visible.lastOrNull()
                PolicyCard(
                    item = item,
                    onToggle = { toggle(item) },
                    onDetail = dropUnlessResumed { navigator.push(Route.SuperuserDetail(item.uid)) },
                    modifier = if (isLast && contentFocusRequester != null) {
                        Modifier.focusRequester(contentFocusRequester)
                    } else Modifier,
                )
            }
        }
    }
}

@Composable
private fun EmptyPolicyList(filter: PolicyFilter) {
    val message = when (filter) {
        PolicyFilter.ALL -> CoreR.string.superuser_policy_none
        PolicyFilter.ALLOWED -> CoreR.string.kitsune_policy_no_allowed
        PolicyFilter.TEMPORARY -> CoreR.string.kitsune_policy_no_temporary
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.padding(horizontal = 32.dp, vertical = 48.dp)
    ) {
        Icon(
            painter = painterResource(CoreR.drawable.ic_superuser),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier.size(64.dp)
        )
        Text(
            text = stringResource(message),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun PolicyCard(
    item: PolicyItem,
    onToggle: () -> Unit,
    onDetail: () -> Unit,
    modifier: Modifier = Modifier
) {
    SuperuserAppCard(
        packageName = item.packageName,
        title = item.title,
        expiry = if (item.until > 0L) "${grantExpiry(item.until)} · UID ${item.uid}" else "UID ${item.uid}",
        isSharedUid = item.isSharedUid,
        onClick = onDetail,
        contentDescription = item.appName,
        modifier = modifier.alpha(if (item.isEnabled) 1f else 0.5f),
        trailingContent = {
            Switch(
                modifier = Modifier.semantics { contentDescription = item.title },
                checked = item.isEnabled,
                enabled = item.isKnown,
                onCheckedChange = { onToggle() }
            )
        }
    )
}
