package com.topjohnwu.magisk.ui.home

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ext.SdkExtensions
import androidx.annotation.RequiresApi
import java.net.NetworkInterface

internal enum class WirelessEndpoint(val type: String) {
    PAIR("_adb-tls-pairing._tcp"),
    CONNECT("_adb-tls-connect._tcp"),
}

/**
 * Listen only while the user is in the pairing flow. Resolve one record at a time:
 * Android 11/12 allow only one outstanding resolveService per NSD client.
 * Only ports advertised by this device can reach the loopback-only bridge.
 */
@RequiresApi(30)
@Suppress("DEPRECATION")
internal class WirelessDiscovery(
    context: Context,
    private val onPort: (WirelessEndpoint, Int?) -> Unit,
    private val onFailure: () -> Unit,
) : AutoCloseable {
    private val manager = context.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableListOf<NsdManager.DiscoveryListener>()
    private val multicast = if (
        Build.VERSION.SDK_INT < 33 || SdkExtensions.getExtensionVersion(Build.VERSION_CODES.TIRAMISU) < 7
    ) {
        context.applicationContext.getSystemService(WifiManager::class.java)
            ?.createMulticastLock("Kitsune:WirelessDebugging")
    } else null

    private data class Record(val endpoint: WirelessEndpoint, val name: String)
    private val pending = linkedMapOf<Record, NsdServiceInfo>()
    private val local = mutableMapOf<WirelessEndpoint, Record>()
    private var resolving: NsdServiceInfo? = null
    private var closed = false

    fun start() {
        multicast?.acquire()
        for (endpoint in WirelessEndpoint.entries) {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(type: String) = Unit
                override fun onDiscoveryStopped(type: String) = Unit
                override fun onStartDiscoveryFailed(type: String, error: Int) = fail()
                override fun onStopDiscoveryFailed(type: String, error: Int) = fail()

                override fun onServiceFound(info: NsdServiceInfo) {
                    main.post {
                        if (closed) return@post
                        pending[Record(endpoint, info.serviceName)] = info
                        resolveNext()
                    }
                }

                override fun onServiceLost(info: NsdServiceInfo) {
                    main.post {
                        if (closed) return@post
                        val record = Record(endpoint, info.serviceName)
                        pending.remove(record)
                        if (local[endpoint] == record) {
                            local.remove(endpoint)
                            onPort(endpoint, null)
                        }
                    }
                }
            }
            manager.discoverServices(endpoint.type, NsdManager.PROTOCOL_DNS_SD, listener)
            listeners += listener
        }
    }

    private fun fail() {
        main.post { if (!closed) onFailure() }
    }

    private fun resolveNext() {
        if (closed || resolving != null) return
        val (record, info) = pending.entries.firstOrNull() ?: return
        resolving = info
        try {
            manager.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, error: Int) {
                    main.post { resolved(record, info, null) }
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    val hosts = if (Build.VERSION.SDK_INT >= 34) serviceInfo.hostAddresses
                        else listOfNotNull(serviceInfo.host)
                    val own = hosts.any { host ->
                        host.isLoopbackAddress || runCatching {
                            NetworkInterface.getByInetAddress(host) != null
                        }.getOrDefault(false)
                    }
                    val port = serviceInfo.port.takeIf { own && it in 1024..65535 }
                    main.post { resolved(record, info, port) }
                }
            })
        } catch (_: RuntimeException) {
            fail()
        }
    }

    private fun resolved(record: Record, info: NsdServiceInfo, port: Int?) {
        if (closed) return
        resolving = null
        // Discard results for records lost or replaced while resolving.
        if (pending[record] === info) {
            pending.remove(record)
            if (port != null) {
                local[record.endpoint] = record
                onPort(record.endpoint, port)
            }
        }
        resolveNext()
    }

    override fun close() {
        if (closed) return
        closed = true
        listeners.forEach { runCatching { manager.stopServiceDiscovery(it) } }
        listeners.clear()
        pending.clear()
        if (multicast?.isHeld == true) multicast.release()
    }
}
