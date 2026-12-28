package com.topjohnwu.magisk.ui.home

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.topjohnwu.magisk.core.R
import dev.kitsunemask.bridge.WirelessService

// AOSP supports highlighting a preference. Some OEMs ignore the extra or disable
// the developer activity until Developer options have been enabled.
internal fun Context.openDeveloperOptions(): Boolean {
    val key = ":settings:fragment_args_key"
    val wifi = "toggle_adb_wireless"
    val options = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        .putExtra(key, wifi)
        .putExtra(":settings:show_fragment_args", Bundle().apply { putString(key, wifi) })
    return runCatching { startActivity(options) }.isSuccess ||
        runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }.isSuccess ||
        runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }.isSuccess
}

@RequiresApi(30)
@Composable
internal fun WirelessStartPanel(enabled: Boolean, expanded: Boolean, onStart: () -> Unit, more: @Composable () -> Unit) {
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
        if (message == R.string.km_wifi_search) {
            Text(stringResource(R.string.km6_developer_hint), style = MaterialTheme.typography.bodySmall)
        }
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

    // The service owns the network callback during a search. Request a fresh snapshot
    // when it finishes, including when Android returns to us as Wi-Fi disconnects.
    var conditions by remember(context) { mutableStateOf(context.conditions()) }
    LifecycleResumeEffect(context) {
        val stop = context.observeWifi { connected -> conditions = context.conditions(connected) }
        conditions = context.conditions()
        onPauseOrDispose { stop() }
    }
    val previous by ShizukuWirelessPair.lastFailure(context).collectAsStateWithLifecycle()
    val failure = conditions.issue(previous)
    val reconnect = remember(context, previous) { trySavedPairing(WirelessService.hasLocalKey(context), previous) }
    val offline = conditions.wifi == false
    val needsPermissionSettings = when (failure) {
        WirelessFailure.NOTIFICATIONS -> failure == previous || Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        WirelessFailure.LOCAL_NETWORK -> failure == previous
        else -> false
    }

    fun launch(useSaved: Boolean = reconnect) {
        if (!enabled || ShizukuWirelessPair.progress.value != null) return
        conditions = context.conditions()
        val blocked = context.wirelessBlocker()
        if (blocked != null) {
            ShizukuWirelessPair.recordFailure(context, blocked)
            return
        }
        try {
            onStart()
            ShizukuWirelessPair.clearFailure(context)
            ShizukuWirelessPair.start(context, useSaved)
            if (!useSaved || conditions.debugging == false) openSettings()
        } catch (_: RuntimeException) {
            ShizukuWirelessPair.recordFailure(context, WirelessFailure.DISCOVERY)
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        conditions = context.conditions()
        if (granted && conditions.notifications && !conditions.local) {
            // After granting notifications, let the user review the separate network request.
            ShizukuWirelessPair.clearFailure(context)
        } else {
            launch()
        }
    }
    val hint = when {
        failure != null -> failure.message
        conditions.wifi == null || conditions.debugging == null || conditions.developer == null -> R.string.km7_wifi_unknown
        previous == WirelessFailure.WIFI_OFFLINE -> R.string.km7_wifi_returned
        reconnect -> R.string.km_wifi_saved_hint
        else -> R.string.km_wifi_hint
    }
    val action = when {
        offline -> R.string.km7_wifi_connect
        failure == WirelessFailure.NOTIFICATIONS -> R.string.km7_notifications
        failure == WirelessFailure.LOCAL_NETWORK -> R.string.km7_local
        failure == WirelessFailure.DEVELOPER_OFF || failure == WirelessFailure.DEBUGGING_OFF -> R.string.km_wifi_open_settings
        failure in listOf(WirelessFailure.SAVED_REJECTED, WirelessFailure.PAIRING, WirelessFailure.CODE_TIMEOUT) ->
            R.string.km7_new_code
        failure != null || hint == R.string.km7_wifi_returned -> R.string.km7_retry_search
        else -> R.string.km_wifi_start
    }
    Text(
        stringResource(hint),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodyMedium,
        color = if (failure != null) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if ((!reconnect || expanded) && !offline && failure != WirelessFailure.DEVELOPER_OFF) {
        Text(stringResource(R.string.km8_shade_hint), style = MaterialTheme.typography.bodySmall)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(
            enabled = enabled,
            onClick = dropUnlessResumed {
                if (offline) {
                    runCatching { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
                    return@dropUnlessResumed
                }
                if (failure == WirelessFailure.DEVELOPER_OFF) {
                    openSettings()
                    return@dropUnlessResumed
                }
                if (needsPermissionSettings) {
                    if (failure == WirelessFailure.NOTIFICATIONS) {
                        if (!context.openPairSettings()) {
                            Toast.makeText(context, R.string.km8_pair_settings_failed, Toast.LENGTH_LONG).show()
                        }
                    } else {
                        val settings = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
                        runCatching { context.startActivity(settings) }
                    }
                    return@dropUnlessResumed
                }
                when {
                    Build.VERSION.SDK_INT >= 33 && failure == WirelessFailure.NOTIFICATIONS ->
                        permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    Build.VERSION.SDK_INT >= 37 && failure == WirelessFailure.LOCAL_NETWORK ->
                        permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
                    else -> launch()
                }
            },
        ) { Text(stringResource(action)) }
        more()
    }
    if (expanded && reconnect && conditions.issue(null) == null) {
        TextButton(enabled = enabled, onClick = dropUnlessResumed { launch(useSaved = false) }) {
            Text(stringResource(R.string.km7_new_code))
        }
    }
}
