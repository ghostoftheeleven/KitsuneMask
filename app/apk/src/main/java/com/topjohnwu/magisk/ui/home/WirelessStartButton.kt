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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.topjohnwu.magisk.core.R
import dev.kitsunemask.bridge.WirelessService
import dev.kitsunemask.bridge.R as BridgeR

// AOSP supports highlighting a preference. Some OEMs ignore the extra or disable
// the developer activity until Developer options have been enabled.
internal fun Context.openDeveloperOptions(adjacent: Boolean = false): Boolean {
    val key = ":settings:fragment_args_key"
    val wifi = "toggle_adb_wireless"
    val options = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        .putExtra(key, wifi)
        .putExtra(":settings:show_fragment_args", Bundle().apply { putString(key, wifi) })
    if (adjacent) {
        val beside = Intent(options).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
        if (runCatching { startActivity(beside) }.isSuccess) return true
    }
    return runCatching { startActivity(options) }.isSuccess ||
        runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }.isSuccess ||
        runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }.isSuccess
}

@Composable
private fun PairingCodeField(submit: (String) -> Unit, cancel: () -> Unit) {
    // Never use saved instance state, a ViewModel or an Intent for the user's code.
    var code by remember { mutableStateOf("") }
    val focus = LocalFocusManager.current
    LifecycleResumeEffect(Unit) { onPauseOrDispose { code = "" } }
    val connect = dropUnlessResumed {
        val input = code
        if (validPairingCode(input)) {
            code = ""
            focus.clearFocus()
            submit(input)
        }
    }
    OutlinedTextField(
        value = code,
        onValueChange = { input -> if (input.length <= 6 && input.all { it in '0'..'9' }) code = input },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(BridgeR.string.km_code)) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { connect() }),
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(enabled = validPairingCode(code), onClick = connect) { Text(stringResource(R.string.km9_connect)) }
        TextButton(onClick = { code = ""; cancel() }) { Text(stringResource(android.R.string.cancel)) }
    }
}

@RequiresApi(30)
@Composable
internal fun WirelessStartPanel(
    progress: WirelessProgress?,
    enabled: Boolean,
    expanded: Boolean,
    onStart: () -> Unit,
    more: @Composable () -> Unit,
) {
    val context = LocalContext.current
    fun openSettings(adjacent: Boolean = false) {
        if (!context.openDeveloperOptions(adjacent)) {
            ShizukuWirelessPair.recordFailure(context, WirelessFailure.OPEN_SETTINGS)
            ShizukuWirelessPair.cancel(context)
        }
    }

    if (progress != null) {
        val message = progress.message
        val submit = progress.submitCode
        if (submit != null) {
            key(submit) {
                PairingCodeField(submit) { ShizukuWirelessPair.cancel(context) }
            }
            return
        }
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(
            stringResource(when {
                message == R.string.km_wifi_enter -> R.string.km_wifi_check_notification
                progress.inApp && message == R.string.km_wifi_search -> R.string.km9_split_search
                else -> message
            }),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium,
        )
        if (message == R.string.km_wifi_search && !progress.inApp) {
            Text(stringResource(R.string.km6_developer_hint), style = MaterialTheme.typography.bodySmall)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when (message) {
                R.string.km_wifi_search, R.string.km_wifi_reconnecting, R.string.km_wifi_saved_rejected,
                R.string.km_wifi_retry, R.string.km_wifi_paired -> {
                    FilledTonalButton(onClick = dropUnlessResumed { openSettings(progress.inApp) }) {
                        Text(stringResource(if (progress.inApp) R.string.km9_beside else R.string.km_wifi_open_settings))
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
    val previous = ShizukuWirelessPair.lastFailure(context).collectAsStateWithLifecycle().value
    val reconnect = remember(context, previous) { trySavedPairing(WirelessService.hasLocalKey(context), previous) }
    val defaultMode = if (reconnect) WirelessMode.forSavedKey(conditions.notifications) else WirelessMode.NOTIFICATION
    val failure = conditions.issue(previous, defaultMode)
    val offline = conditions.wifi == false
    val needsPermissionSettings = when (failure) {
        WirelessFailure.NOTIFICATIONS -> failure == previous || Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        WirelessFailure.LOCAL_NETWORK -> failure == previous
        else -> false
    }

    fun launch(mode: WirelessMode = defaultMode) {
        if (!enabled || ShizukuWirelessPair.progress.value != null) return
        conditions = context.conditions()
        val blocked = context.wirelessBlocker(mode)
        if (blocked != null) {
            ShizukuWirelessPair.recordFailure(context, blocked)
            return
        }
        try {
            onStart()
            ShizukuWirelessPair.clearFailure(context)
            ShizukuWirelessPair.start(context, mode)
            if (mode == WirelessMode.NOTIFICATION || (mode.reconnect && conditions.debugging == false)) openSettings()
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
    val nearby = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        conditions = context.conditions()
        if (granted) launch(WirelessMode.IN_APP)
        else ShizukuWirelessPair.recordFailure(context, WirelessFailure.LOCAL_NETWORK)
    }
    fun openAppSettings() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
        runCatching { context.startActivity(intent) }
    }
    val startInApp = dropUnlessResumed {
        conditions = context.conditions()
        when {
            conditions.developer == false -> openSettings(adjacent = true)
            Build.VERSION.SDK_INT >= 37 && !conditions.local -> {
                if (previous == WirelessFailure.LOCAL_NETWORK) openAppSettings()
                else nearby.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
            }
            else -> launch(WirelessMode.IN_APP)
        }
    }
    val hint = when {
        failure == WirelessFailure.NOTIFICATIONS -> R.string.km9_notification_choice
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
        color = if (failure != null && failure != WirelessFailure.NOTIFICATIONS) MaterialTheme.colorScheme.error
            else MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if ((!reconnect || expanded) && conditions.notifications && !offline && failure != WirelessFailure.DEVELOPER_OFF) {
        Text(stringResource(R.string.km8_shade_hint), style = MaterialTheme.typography.bodySmall)
    }
    if (failure == WirelessFailure.NOTIFICATIONS && previous != null &&
        previous !in listOf(WirelessFailure.NOTIFICATIONS, WirelessFailure.LOCAL_NETWORK, WirelessFailure.WIFI_OFFLINE)) {
        Text(stringResource(R.string.km8_previous_attempt, stringResource(previous.message)),
            style = MaterialTheme.typography.bodySmall)
    }
    val mainAction = dropUnlessResumed {
        when {
            offline -> runCatching { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
            failure == WirelessFailure.DEVELOPER_OFF -> openSettings()
            needsPermissionSettings && failure == WirelessFailure.NOTIFICATIONS -> {
                if (!context.openPairSettings()) {
                    Toast.makeText(context, R.string.km8_pair_settings_failed, Toast.LENGTH_LONG).show()
                }
            }
            needsPermissionSettings -> openAppSettings()
            Build.VERSION.SDK_INT >= 33 && failure == WirelessFailure.NOTIFICATIONS ->
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            Build.VERSION.SDK_INT >= 37 && failure == WirelessFailure.LOCAL_NETWORK ->
                permission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
            else -> launch()
        }
    }
    val inlineFirst = failure == WirelessFailure.NOTIFICATIONS
    val offerInline = !offline && failure != WirelessFailure.DEVELOPER_OFF &&
        failure != WirelessFailure.LOCAL_NETWORK && (!reconnect || expanded)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(enabled = enabled, onClick = if (inlineFirst) startInApp else mainAction) {
            Text(stringResource(if (inlineFirst) R.string.km9_in_app else action))
        }
        if (offerInline) {
            FilledTonalButton(enabled = enabled, onClick = if (inlineFirst) mainAction else startInApp) {
                Text(stringResource(if (inlineFirst) action else R.string.km9_in_app))
            }
        }
        more()
    }
    if (expanded && reconnect && conditions.issue(null) == null) {
        TextButton(enabled = enabled, onClick = dropUnlessResumed { launch(WirelessMode.NOTIFICATION) }) {
            Text(stringResource(R.string.km7_new_code))
        }
    }
}
