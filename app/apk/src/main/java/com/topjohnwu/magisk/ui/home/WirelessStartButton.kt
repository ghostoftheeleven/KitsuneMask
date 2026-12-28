package com.topjohnwu.magisk.ui.home

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import com.topjohnwu.magisk.core.R
import dev.kitsunemask.bridge.WirelessService

// AOSP supports highlighting a preference. Some OEMs ignore the extra or disable
// the developer activity until Developer options have been enabled.
private fun Context.openDeveloperOptions(): Boolean {
    val key = ":settings:fragment_args_key"
    val wifi = "toggle_adb_wireless"
    val options = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        .putExtra(key, wifi)
        .putExtra(":settings:show_fragment_args", Bundle().apply { putString(key, wifi) })
    return runCatching { startActivity(options) }.isSuccess ||
        runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }.isSuccess
}

@RequiresApi(30)
@Composable
internal fun WirelessStartPanel(enabled: Boolean, onStart: () -> Unit, more: @Composable () -> Unit) {
    val context = LocalContext.current
    val progress by ShizukuWirelessPair.progress.collectAsStateWithLifecycle()
    val message = progress

    fun openSettings() {
        if (!context.openDeveloperOptions()) {
            ShizukuWirelessPair.recordFailure(context, WirelessFailure.OPEN_SETTINGS)
            ShizukuWirelessPair.cancel(context)
        }
    }

    if (message != null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(
            stringResource(if (message == R.string.km_wifi_enter) R.string.km_wifi_check_notification else message),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (message) {
                R.string.km_wifi_search, R.string.km_wifi_reconnecting, R.string.km_wifi_saved_rejected,
                R.string.km_wifi_retry, R.string.km_wifi_paired -> {
                    FilledTonalButton(onClick = dropUnlessResumed { openSettings() }) {
                        Text(stringResource(R.string.km_wifi_open_settings))
                    }
                }
            }
            TextButton(onClick = { ShizukuWirelessPair.cancel(context) }) {
                Text(stringResource(android.R.string.cancel))
            }
        }
        return
    }

    val failure by ShizukuWirelessPair.lastFailure(context).collectAsStateWithLifecycle()
    val reconnect = remember(context, failure) { trySavedPairing(WirelessService.hasLocalKey(context), failure) }

    fun launch() {
        if (!enabled || ShizukuWirelessPair.progress.value != null) return
        val blocked = when {
            !context.pairNotificationsEnabled() -> WirelessFailure.NOTIFICATIONS
            Build.VERSION.SDK_INT >= 37 &&
                context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED ->
                WirelessFailure.LOCAL_NETWORK
            else -> null
        }
        if (blocked != null) {
            ShizukuWirelessPair.recordFailure(context, blocked)
            return
        }
        try {
            onStart()
            ShizukuWirelessPair.clearFailure(context)
            ShizukuWirelessPair.start(context, reconnect)
            if (!reconnect) openSettings()
        } catch (_: RuntimeException) {
            ShizukuWirelessPair.recordFailure(context, WirelessFailure.DISCOVERY)
        }
    }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        launch()
    }
    val hint = if (reconnect) R.string.km_wifi_saved_hint else R.string.km_wifi_hint
    Text(
        stringResource(failure?.message ?: hint),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium,
        color = if (failure != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            enabled = enabled,
            onClick = dropUnlessResumed {
                val missing = buildList {
                    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                    if (Build.VERSION.SDK_INT >= 37) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
                }.filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
                if (missing.isEmpty()) launch() else permissions.launch(missing.toTypedArray())
            },
        ) { Text(stringResource(R.string.km_wifi_start)) }
        more()
        if (failure == WirelessFailure.NOTIFICATIONS || failure == WirelessFailure.LOCAL_NETWORK) {
            TextButton(onClick = dropUnlessResumed {
                val settings = if (failure == WirelessFailure.NOTIFICATIONS) {
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                } else {
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
                }
                runCatching { context.startActivity(settings) }
            }) { Text(stringResource(R.string.kitsune_app_details)) }
        }
    }
}
