package com.topjohnwu.magisk.ui.home

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.topjohnwu.magisk.core.R
import com.topjohnwu.magisk.ui.component.MagiskDialog
import com.topjohnwu.magisk.ui.component.SettingsArrow
import com.topjohnwu.magisk.ui.component.SettingsSwitch
import com.topjohnwu.magisk.ui.component.SmallTitle
import java.text.DateFormat
import java.util.Date

@Composable
internal fun ManagerUpdateSettings() {
    val context = LocalContext.current
    val monitor = ManagerUpdateMonitor
    val automatic by monitor.atStartup.collectAsStateWithLifecycle()
    var notifications by remember { mutableStateOf(monitor.enabled(context)) }
    var blocked by rememberSaveable { mutableStateOf(notifications && !monitor.allowed(context)) }
    var failed by remember { mutableStateOf(false) }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(context) {
        monitor.refreshSettings()
        blocked = (blocked || notifications) && !monitor.allowed(context)
        onPauseOrDispose {}
    }
    fun toggle(value: Boolean) {
        failed = !monitor.setEnabled(context, value)
        notifications = monitor.enabled(context)
        blocked = value && !monitor.allowed(context)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) toggle(true) else blocked = true
    }
    val divider = Modifier.padding(horizontal = 16.dp)
    SmallTitle(text = stringResource(R.string.km_updates_title))
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        SettingsSwitch(
            title = stringResource(R.string.km_update_at_start),
            checked = automatic,
            onCheckedChange = monitor::setStartup,
        )
        HorizontalDivider(divider)
        SettingsSwitch(
            title = stringResource(R.string.km6_update_alerts),
            summary = stringResource(R.string.km6_update_alerts_summary),
            checked = notifications,
            onCheckedChange = { value ->
                if (value && Build.VERSION.SDK_INT >= 33 &&
                    context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) ask.launch(Manifest.permission.POST_NOTIFICATIONS) else toggle(value)
            },
        )
        if (blocked) {
            TextButton(
                modifier = divider,
                onClick = {
                    val intent = if (Build.VERSION.SDK_INT >= 26) {
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    } else {
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
                    }
                    runCatching { context.startActivity(intent) }
                },
            ) { Text(stringResource(R.string.km6_update_unblock)) }
        } else if (failed) {
            Text(
                stringResource(R.string.km6_update_schedule_error), divider,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        HorizontalDivider(divider)
        SettingsArrow(
            title = stringResource(R.string.km6_update_history),
            onClick = { showHistory = true },
        )
    }
    if (showHistory) ManagerHistoryDialog { showHistory = false }
}

@Composable
private fun ManagerHistoryDialog(onClose: () -> Unit) {
    val context = LocalContext.current
    val installs = remember(context) { ManagerUpdateMonitor.history(context) }
    val dates = remember(context) { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    val magisk = HomeViewModel.computeMagiskInstalledVersion().ifEmpty { stringResource(R.string.not_installed) }
    MagiskDialog(
        onDismissRequest = onClose,
        title = stringResource(R.string.km6_update_history),
        confirmText = stringResource(android.R.string.ok),
        onConfirm = onClose,
        scrollable = true,
    ) {
        Column(Modifier.fillMaxWidth()) {
            Text(
                stringResource(R.string.km6_update_core, magisk),
                style = MaterialTheme.typography.bodyMedium,
            )
            if (HomeViewModel.needsAvdUpdate()) {
                Text(
                    stringResource(R.string.km6_update_separate),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Text(
                stringResource(R.string.km6_update_history_summary),
                Modifier.padding(top = 12.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            installs.forEachIndexed { index, record ->
                HorizontalDivider(Modifier.padding(vertical = 10.dp))
                Text(
                    "${record.version} (${record.code})",
                    style = MaterialTheme.typography.titleSmall,
                    color = if (index == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                )
                Text(dates.format(Date(record.installedAt)), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
