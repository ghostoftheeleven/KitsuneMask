package com.topjohnwu.magisk.ui.home

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.annotation.RequiresApi

// A VPN or cellular data can be the default even while a local Wi-Fi link is usable.
@Suppress("DEPRECATION")
internal fun Context.wifiConnected(): Boolean? = runCatching {
    val manager = getSystemService(ConnectivityManager::class.java)
    val networks = manager.allNetworks.map { manager.getNetworkCapabilities(it) }
    when {
        networks.any { it?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true } -> true
        networks.any { it == null } -> null
        else -> false
    }
}.getOrNull()

@RequiresApi(30)
internal fun Context.observeWifi(onChange: (Boolean) -> Unit): () -> Unit {
    val manager = getSystemService(ConnectivityManager::class.java)
    // Synchronous capabilities can still include the disappearing network inside onLost.
    // Track the matching links delivered to this callback on the main thread instead.
    var active = true
    val callback = object : ConnectivityManager.NetworkCallback() {
        private val links = mutableSetOf<Network>()

        override fun onAvailable(network: Network) {
            if (active && links.add(network)) onChange(true)
        }

        override fun onLost(network: Network) {
            if (active && links.remove(network) && links.isEmpty()) onChange(false)
        }
    }
    val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
    val registered = runCatching {
        manager.registerNetworkCallback(request, callback, Handler(Looper.getMainLooper()))
    }.isSuccess
    return {
        active = false
        if (registered) runCatching { manager.unregisterNetworkCallback(callback) }
    }
}

private fun Context.setting(key: String): Boolean? = when (
    runCatching { Settings.Global.getInt(contentResolver, key) }.getOrNull()
) {
    1 -> true
    0 -> false
    else -> null
}

internal data class WirelessConditions(
    val wifi: Boolean?, val developer: Boolean?, val debugging: Boolean?,
    val notifications: Boolean, val local: Boolean,
) {
    fun issue(previous: WirelessFailure?, mode: WirelessMode = WirelessMode.NOTIFICATION) =
        wirelessIssue(wifi, developer, debugging, mode.inApp || notifications, local, previous)
}

@RequiresApi(30)
internal fun Context.conditions(wifi: Boolean? = wifiConnected()) = WirelessConditions(
    wifi, setting(Settings.Global.DEVELOPMENT_SETTINGS_ENABLED), setting("adb_wifi_enabled"),
    pairChannel().enabled, localNetworkAllowed(),
)
