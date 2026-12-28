package com.topjohnwu.magisk.ui.home

import android.Manifest
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon as PlatformIcon
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import com.topjohnwu.magisk.core.R
import dev.kitsunemask.bridge.WirelessService
import dev.kitsunemask.bridge.service.ServiceClient
import dev.kitsunemask.bridge.service.ServiceUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import com.topjohnwu.magisk.R as AppR

internal enum class DiscoveryState(val title: Int) {
    IDLE(R.string.km6_shz_idle),
    SEARCHING(R.string.km6_shz_searching),
    FOUND(R.string.km6_shz_found),
    TIMEOUT(R.string.km6_shz_not_found),
    FAILED(R.string.km6_shz_failed), OFFLINE(R.string.km7_wifi_offline),
}

// Only the last outcome is retained in memory. No endpoint data goes to the report.
internal object LastDiscovery {
    @Volatile var state = DiscoveryState.IDLE
}

internal fun Context.localNetworkAllowed() = Build.VERSION.SDK_INT < 37 ||
    checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

@RequiresApi(30)
internal fun Context.wirelessBlocker(mode: WirelessMode): WirelessFailure? = when {
    wifiConnected() == false -> WirelessFailure.WIFI_OFFLINE
    !mode.inApp && !pairNotificationsEnabled() -> WirelessFailure.NOTIFICATIONS
    !localNetworkAllowed() -> WirelessFailure.LOCAL_NETWORK
    else -> null
}

internal fun Context.canReconnect(): Boolean {
    if (Build.VERSION.SDK_INT < 30 || !shizukuAvailable || ShizukuWirelessPair.progress.value != null) return false
    return runCatching {
        val current = conditions()
        current.issue(null, WirelessMode.forSavedKey(current.notifications)) == null &&
            trySavedPairing(WirelessService.hasLocalKey(this), ShizukuWirelessPair.savedFailure(this))
    }.getOrDefault(false)
}

@RequiresApi(30)
internal fun Context.reconnectSaved(): Boolean {
    if (ServiceClient.state.value.running || !canReconnect()) return false
    return try {
        val mode = WirelessMode.forSavedKey(pairChannel().enabled)
        if (wirelessBlocker(mode) != null) return false
        ShizukuWirelessPair.clearFailure(this)
        ShizukuWirelessPair.start(this, mode)
        true
    } catch (_: RuntimeException) {
        ShizukuWirelessPair.recordFailure(this, WirelessFailure.DISCOVERY)
        false
    }
}

private fun Context.debuggingState(): String {
    if (Build.VERSION.SDK_INT < 30) return "unsupported"
    // Some vendors restrict this setting. A missing value is not proof that debugging is off.
    return when (runCatching { Settings.Global.getInt(contentResolver, "adb_wifi_enabled") }.getOrNull()) {
        1 -> "on"
        0 -> "off"
        else -> "unknown"
    }
}

internal fun ServiceUiState.activeGrantCount(now: Long) =
    if (!running) 0 else grants.count { !it.denied && (it.deadline == null || it.deadline > now) }

internal fun pairChannelLabel(value: String?): Int = when (value) {
    "not_required" -> R.string.km6_unsupported
    else -> PairChannel.entries.firstOrNull { it.name == value }?.label ?: R.string.km7_unknown
}

/** Read-only snapshot. Never starts a network check or requests a permission. */
internal fun shizukuDiagnostics(context: Context, connected: Boolean? = null): Map<String, String> {
    val state = ServiceClient.state.value
    val wifi = Build.VERSION.SDK_INT >= 30
    val prompts = ServiceClient.promptNotificationsEnabled(context)
    val pairing = if (Build.VERSION.SDK_INT >= 30) context.pairChannel() else null
    return linkedMapOf(
        "service" to (state.mode?.wire ?: "stopped"),
        "version" to when {
            !state.running -> "none"
            state.serverVersion <= 0 -> "legacy"
            else -> state.serverVersion.toString()
        },
        "accessCount" to state.activeGrantCount(SystemClock.elapsedRealtime()).toString(),
        "promptNotifications" to if (prompts) "on" else "off",
        "pairNotifications" to (pairing?.name ?: "not_required"),
        "localNetwork" to when {
            Build.VERSION.SDK_INT < 37 -> "not_required"
            context.localNetworkAllowed() -> "granted"
            else -> "denied"
        },
        "wirelessDebugging" to context.debuggingState(),
        "wifi" to if (!wifi) "unsupported" else when (connected ?: context.wifiConnected()) {
            true -> "on"
            false -> "off"
            null -> "unknown"
        },
        "discovery" to if (wifi) LastDiscovery.state.name.lowercase() else "unsupported",
        "lastFailure" to if (Build.VERSION.SDK_INT >= 30) {
            ShizukuWirelessPair.savedFailure(context)?.name ?: "none"
        } else "none",
    )
}

@RequiresApi(30)
private suspend fun probeLocalService(context: Context): DiscoveryState {
    val answer = CompletableDeferred<DiscoveryState>()
    val stop = context.observeWifi { connected -> if (!connected) answer.complete(DiscoveryState.OFFLINE) }
    return try {
        WirelessDiscovery(
            context,
            onPort = { _, port -> if (port != null) answer.complete(DiscoveryState.FOUND) },
            onFailure = { answer.complete(DiscoveryState.FAILED) },
        ).use { discovery ->
            discovery.start()
            withTimeoutOrNull(7_000L) { answer.await() } ?: DiscoveryState.TIMEOUT
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: RuntimeException) {
        DiscoveryState.FAILED
    } finally {
        stop()
    }
}

@RequiresApi(33)
private fun Context.addTile() {
    try {
        getSystemService(StatusBarManager::class.java).requestAddTileService(
            ComponentName(this, ShizukuTileService::class.java),
            getString(R.string.km_shizuku_tab),
            PlatformIcon.createWithResource(this, AppR.drawable.ic_shizuku),
            mainExecutor,
        ) { result ->
            val text = when (result) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED,
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> R.string.km6_shz_tile_added
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> return@requestAddTileService
                else -> R.string.km6_shz_tile_hint
            }
            Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
        }
    } catch (_: RuntimeException) {
        Toast.makeText(this, R.string.km6_shz_tile_hint, Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun DiagnosticRow(label: Int, status: String) {
    val fontScale = LocalDensity.current.fontScale
    // Reserve the dialog margins and text padding before splitting the remaining width.
    if (LocalWindowInfo.current.containerDpSize.width < 112.dp + 224.dp * fontScale) {
        Column {
            Text(stringResource(label), style = MaterialTheme.typography.bodySmall)
            Text(status, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(status, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
internal fun ShizukuDiagnosticsDialog(dismiss: () -> Unit) {
    val context = LocalContext.current
    var facts by remember(context) { mutableStateOf(shizukuDiagnostics(context)) }
    var probing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf(LastDiscovery.state) }
    val progress = if (Build.VERSION.SDK_INT >= 30) {
        ShizukuWirelessPair.progress.collectAsStateWithLifecycle().value
    } else null
    val launching = progress != null
    LifecycleResumeEffect(context) {
        val stop = if (Build.VERSION.SDK_INT >= 30) {
            context.observeWifi { connected -> facts = shizukuDiagnostics(context, connected) }
        } else null
        facts = shizukuDiagnostics(context)
        onPauseOrDispose {
            stop?.invoke()
            probing = false
        }
    }
    LaunchedEffect(probing, progress) {
        if (!probing || launching || Build.VERSION.SDK_INT < 30) {
            probing = false
            result = LastDiscovery.state
        } else {
            result = if (context.wifiConnected() == false) DiscoveryState.OFFLINE else probeLocalService(context)
            if (context.wifiConnected() == false) result = DiscoveryState.OFFLINE
            if (ShizukuWirelessPair.progress.value == null) LastDiscovery.state = result
            probing = false
        }
        facts = shizukuDiagnostics(context)
    }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.km6_shz_diagnostics)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val network = facts["localNetwork"] != "denied"
                DiagnosticRow(R.string.km6_shz_notifications, stringResource(
                    if (facts["promptNotifications"] == "on") R.string.km6_shz_on else R.string.km6_shz_off
                ))
                if (Build.VERSION.SDK_INT >= 30) {
                    DiagnosticRow(R.string.km7_wifi_label, stringResource(when (facts["wifi"]) {
                        "on" -> R.string.km6_shz_on
                        "off" -> R.string.km6_shz_off
                        else -> R.string.km7_unknown
                    }))
                    DiagnosticRow(R.string.km6_shz_pair_channel, stringResource(pairChannelLabel(facts["pairNotifications"])))
                    DiagnosticRow(R.string.km6_shz_local_network, stringResource(when (facts["localNetwork"]) {
                        "not_required" -> R.string.km6_shz_not_required
                        "granted" -> R.string.km6_shz_granted
                        else -> R.string.km6_shz_denied
                    }))
                    DiagnosticRow(R.string.km6_shz_wireless, stringResource(when (facts["wirelessDebugging"]) {
                        "on" -> R.string.km6_shz_on
                        "off" -> R.string.km6_shz_off
                        else -> R.string.km6_shz_unknown
                    }))
                    val outcome = when {
                        facts["wifi"] == "off" -> DiscoveryState.OFFLINE
                        probing -> DiscoveryState.SEARCHING
                        result == DiscoveryState.OFFLINE -> DiscoveryState.IDLE
                        else -> result
                    }
                    DiagnosticRow(R.string.km6_shz_discovery, stringResource(outcome.title))
                    Text(stringResource(R.string.km6_shz_probe_hint), style = MaterialTheme.typography.bodySmall)
                    if (progress != null) Text(stringResource(progress.message), style = MaterialTheme.typography.bodyMedium)
                    val failure = WirelessFailure.restore(facts["lastFailure"])
                    if (!probing && !launching && failure != null && failure != WirelessFailure.WIFI_OFFLINE &&
                        outcome != DiscoveryState.OFFLINE) {
                        Text(stringResource(R.string.km8_previous_attempt, stringResource(failure.message)),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    FilledTonalButton(
                        enabled = !probing && !launching && network && outcome != DiscoveryState.OFFLINE,
                        onClick = { probing = true },
                    ) { Text(stringResource(R.string.km6_shz_probe)) }
                    if (!launching && facts["pairNotifications"] != PairChannel.NOT_CREATED.name) {
                        TextButton(onClick = dropUnlessResumed {
                            if (!context.openPairSettings()) {
                                Toast.makeText(context, R.string.km8_pair_settings_failed, Toast.LENGTH_LONG).show()
                            }
                        }) { Text(stringResource(R.string.km8_pair_settings)) }
                    }
                    if (facts["wifi"] == "off") {
                        TextButton(onClick = dropUnlessResumed {
                            runCatching { context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS)) }
                        }) { Text(stringResource(R.string.km7_wifi_connect)) }
                    } else if (facts["promptNotifications"] == "off" || !network) {
                        TextButton(onClick = dropUnlessResumed {
                            val intent = if (!network) {
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
                            } else {
                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                            }
                            runCatching { context.startActivity(intent) }
                        }) { Text(stringResource(R.string.kitsune_app_details)) }
                    } else {
                        TextButton(onClick = dropUnlessResumed {
                            if (!context.openDeveloperOptions()) {
                                Toast.makeText(context, R.string.km_wifi_settings_failed, Toast.LENGTH_SHORT).show()
                            }
                        }) { Text(stringResource(R.string.km_wifi_open_settings)) }
                    }
                } else {
                    Text(stringResource(R.string.km6_shz_no_wifi), style = MaterialTheme.typography.bodySmall)
                }
                Text(stringResource(R.string.km6_shz_tile_help), style = MaterialTheme.typography.bodySmall)
                if (Build.VERSION.SDK_INT >= 33) {
                    TextButton(onClick = dropUnlessResumed { context.addTile() }) {
                        Text(stringResource(R.string.km6_shz_tile_add))
                    }
                } else {
                    Text(stringResource(R.string.km6_shz_tile_hint), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = dismiss) { Text(stringResource(android.R.string.ok)) }
        },
    )
}
