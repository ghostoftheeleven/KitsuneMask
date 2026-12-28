package com.topjohnwu.magisk.ui.settings

import android.os.Build
import android.system.Os
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.topjohnwu.magisk.core.R
import com.topjohnwu.magisk.ui.component.SettingsArrow
import com.topjohnwu.magisk.ui.component.SmallTitle
import com.topjohnwu.magisk.ui.navigation.LocalNavigator
import com.topjohnwu.magisk.ui.navigation.Route

internal val kernelVersion by lazy {
    runCatching { DiagnosticsPolicy.version(Os.uname().release) }.getOrNull() ?: "—"
}

@Composable
internal fun DeviceSummary(onOpen: () -> Unit) {
    ToolCard {
        SettingsArrow(
            title = stringResource(R.string.km6_device),
            summary = stringResource(
                R.string.km6_device_summary, Build.VERSION.RELEASE, kernelVersion,
                Build.SUPPORTED_ABIS.firstOrNull() ?: "—",
            ),
            leadingContent = { Icon(Icons.Outlined.PhoneAndroid, null) },
            onClick = onOpen,
        )
    }
}

@Composable
internal fun ManagerTools() {
    val navigator = LocalNavigator.current
    SmallTitle(text = stringResource(R.string.km6_tools))
    ToolCard {
        SettingsArrow(
            title = stringResource(R.string.km6_backup),
            openFromSearch = true,
            summary = stringResource(R.string.km6_backup_summary),
            leadingContent = { Icon(Icons.Outlined.Backup, null) },
        ) { navigator.push(Route.Backup) }
        HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
        SettingsArrow(
            title = stringResource(R.string.km6_diagnostics),
            openFromSearch = true,
            summary = stringResource(R.string.km6_diag_summary),
            leadingContent = { Icon(Icons.Outlined.MonitorHeart, null) },
        ) { navigator.push(Route.Diagnostics) }
    }
}

@Composable
internal fun ToolCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) { content() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ToolPage(
    title: Int,
    back: () -> Unit,
    refresh: (() -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(title), style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(onClick = back) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.km6_back))
                    }
                },
                actions = {
                    if (refresh != null) {
                        IconButton(onClick = refresh) {
                            Icon(Icons.Default.Refresh, stringResource(R.string.km6_refresh))
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            LazyColumn(
                modifier = Modifier.widthIn(max = 800.dp).fillMaxSize().padding(padding).consumeWindowInsets(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
        }
    }
}
