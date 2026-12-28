package com.topjohnwu.magisk.ui.home

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.content.edit
import com.topjohnwu.magisk.core.Const
import com.topjohnwu.magisk.core.R
import com.topjohnwu.magisk.core.base.BaseService
import com.topjohnwu.magisk.core.utils.LocaleSetting
import com.topjohnwu.magisk.ui.MainActivity
import com.topjohnwu.magisk.ui.home.WirelessSession.Search
import com.topjohnwu.magisk.ui.home.WirelessSession.Step
import dev.kitsunemask.bridge.WirelessService
import dev.kitsunemask.bridge.service.ServiceClient
import dev.kitsunemask.bridge.service.ServiceMode
import dev.kitsunemask.bridge.service.ServicePolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull

private const val CHANNEL = "kitsune_wireless_pairing"
private const val SEARCH_CHANNEL = "kitsune_wireless_progress"
private const val NOTIFICATION = 0x0A71
private const val RESULT = 0x0A72
private const val CODE_REQUEST = 0x0A73
private const val SEARCH_LIMIT_MS = 150_000L
private const val COMPLETION_GRACE_MS = 20_000L
private const val INPUT = "km_pair_code"
private const val START = "kitsune.wifi.START"
private const val CANCEL = "kitsune.wifi.CANCEL"
private const val REPLY = "kitsune.wifi.REPLY"
private const val SESSION = "session"
private const val PROMPT = "prompt"
private const val MODE = "mode"
private const val LAST_FAILURE = "last_failure"

@get:StringRes
internal val WirelessFailure.message: Int get() = when (this) {
    WirelessFailure.WIFI_OFFLINE -> R.string.km7_wifi_offline
    WirelessFailure.DEBUGGING_OFF -> R.string.km7_debugging_off
    WirelessFailure.DEVELOPER_OFF -> R.string.km7_developer_off
    WirelessFailure.NOTIFICATIONS -> R.string.km_wifi_notifications
    WirelessFailure.LOCAL_NETWORK -> R.string.km_wifi_permission
    WirelessFailure.OPEN_SETTINGS -> R.string.km_wifi_settings_failed
    WirelessFailure.DISCOVERY -> R.string.km_wifi_search_failed
    WirelessFailure.SEARCH_TIMEOUT -> R.string.km_wifi_timeout
    WirelessFailure.SAVED_TIMEOUT -> R.string.km_wifi_saved_timeout
    WirelessFailure.SAVED_REJECTED -> R.string.km_wifi_saved_rejected
    WirelessFailure.CODE_TIMEOUT -> R.string.km_wifi_code_timeout
    WirelessFailure.PAIRING -> R.string.km_wifi_retry
    WirelessFailure.CONNECT_TIMEOUT -> R.string.km_wifi_connect_timeout
    WirelessFailure.START -> R.string.km_wifi_launch_failed
    WirelessFailure.CONFIRMATION -> R.string.km_wifi_not_confirmed
}

/** Channel importance is observable. Whether Android actually showed a banner is not. */
internal enum class PairChannel(val enabled: Boolean, @StringRes val label: Int) {
    DISABLED(false, R.string.km6_off),
    NOT_CREATED(true, R.string.km8_channel_pending),
    QUIET(true, R.string.km8_channel_quiet),
    HIGH(true, R.string.km8_channel_high),
    UNKNOWN(true, R.string.km7_unknown);

    companion object {
        fun classify(allowed: Boolean, importance: Int?) = when {
            !allowed || importance == NotificationManager.IMPORTANCE_NONE -> DISABLED
            importance == null -> NOT_CREATED
            importance >= NotificationManager.IMPORTANCE_HIGH -> HIGH
            importance >= NotificationManager.IMPORTANCE_MIN -> QUIET
            else -> UNKNOWN
        }
    }
}

@RequiresApi(30)
internal fun Context.pairChannel(): PairChannel {
    val manager = getSystemService(NotificationManager::class.java)
    return PairChannel.classify(manager.areNotificationsEnabled(), manager.getNotificationChannel(CHANNEL)?.importance)
}

@RequiresApi(30)
internal fun Context.openPairSettings(): Boolean {
    val manager = getSystemService(NotificationManager::class.java)
    if (manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL) != null) {
        val channel = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL)
        if (runCatching { startActivity(channel) }.isSuccess) return true
    }
    return runCatching {
        startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
    }.isSuccess
}

@RequiresApi(30)
internal fun Context.pairNotificationsEnabled(): Boolean {
    val manager = getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(
        NotificationChannel(CHANNEL, getString(R.string.km_pairing_channel), NotificationManager.IMPORTANCE_HIGH)
    )
    return pairChannel().enabled
}

/** The UI can answer a live request, but never observes the discovered ports or a saved code. */
internal data class WirelessProgress(
    @StringRes val message: Int,
    val inApp: Boolean,
    val submitCode: ((String) -> Unit)? = null,
)

/** Runs only during a visible, user-initiated launch or pairing attempt. */
@RequiresApi(30)
internal class ShizukuWirelessPair : BaseService() {
    companion object {
        private val status = MutableStateFlow<WirelessProgress?>(null)
        val progress = status.asStateFlow()

        private var failure: MutableStateFlow<WirelessFailure?>? = null

        private fun preferences(context: Context) =
            context.applicationContext.getSharedPreferences("wireless_launch", Context.MODE_PRIVATE)

        fun savedFailure(context: Context) =
            WirelessFailure.restore(preferences(context).getString(LAST_FAILURE, null))

        @MainThread
        fun lastFailure(context: Context): StateFlow<WirelessFailure?> {
            return failure ?: MutableStateFlow(savedFailure(context)).also { failure = it }
        }

        @MainThread
        fun recordFailure(context: Context, issue: WirelessFailure?) {
            preferences(context).edit { putString(LAST_FAILURE, issue?.name) }
            failure?.value = issue
        }

        @MainThread
        fun clearFailure(context: Context) = recordFailure(context, null)

        fun start(context: Context, mode: WirelessMode) {
            val intent = Intent(context, ShizukuWirelessPair::class.java)
                .setAction(START)
                .putExtra(MODE, mode.name)
            context.startForegroundService(intent)
        }

        fun cancel(context: Context) {
            context.stopService(Intent(context, ShizukuWirelessPair::class.java))
        }
    }

    private val scope = MainScope()
    private val sessionId = SystemClock.elapsedRealtimeNanos()
    private val manager by lazy { getSystemService(NotificationManager::class.java) }
    private var discovery: WirelessDiscovery? = null
    private var session: WirelessSession? = null
    private var inApp = false
    private var lastPrompt = -1
    private var deadline = 0L
    private var finished = false
    private var stopObserving: (() -> Unit)? = null

    // The service may start immediately after an app-language change, before
    // Android has propagated the new locale to the application context.
    private val strings by lazy {
        createConfigurationContext(Configuration().apply {
            setLocale(LocaleSetting.instance.currentLocale)
        }).resources
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == START && !finished && session == null) {
            try {
                val mode = WirelessMode.entries.firstOrNull { it.name == intent.getStringExtra(MODE) }
                if (mode != null) startSearch(mode) else stopSelf()
            } catch (_: RuntimeException) {
                finish(WirelessFailure.DISCOVERY)
            }
        } else if (session == null || finished) {
            stopSelf()
        } else if (intent != null && intent.getLongExtra(SESSION, -1) == sessionId) {
            when (intent.action) {
                CANCEL -> finish()
                REPLY -> if (!inApp) {
                    val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(INPUT)?.toString()?.trim().orEmpty()
                    submit(intent.getIntExtra(PROMPT, -1), code)
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun startSearch(mode: WirelessMode) {
        inApp = mode.inApp
        manager.cancel(CODE_REQUEST)
        wirelessBlocker(mode)?.let { return finish(it) }
        manager.cancel(RESULT)
        deadline = SystemClock.elapsedRealtime() + SEARCH_LIMIT_MS
        val saved = mode.reconnect && WirelessService.hasLocalKey(this)
        val message = if (saved) R.string.km_wifi_reconnecting else R.string.km_wifi_search
        // Android 16 can group even two alerting notifications and hide the reply action.
        // Keep the existing channel (including user preferences) for the actual request.
        manager.createNotificationChannel(
            NotificationChannel(SEARCH_CHANNEL, strings.getString(R.string.km8_search_channel), NotificationManager.IMPORTANCE_LOW)
        )
        startForeground(NOTIFICATION, notification(message))
        status.value = WirelessProgress(message, inApp)
        session = WirelessSession(saved)
        stopObserving = observeWifi { connected ->
            if (!connected) finish(WirelessFailure.WIFI_OFFLINE)
        }
        if (wifiConnected() == false) return finish(WirelessFailure.WIFI_OFFLINE)
        ServiceClient.start(this)
        scope.launch {
            // A reply just before the cutoff can still be waiting for the binder.
            // Never extend code entry; bound the entire operation below three minutes.
            delay(SEARCH_LIMIT_MS)
            if (session?.operationInFlight == true) delay(COMPLETION_GRACE_MS)
            finishTimedOut()
        }
        scope.launch {
            ServiceClient.state.first { it.running }
            finish(started = true)
        }
        if (finished) return
        LastDiscovery.state = DiscoveryState.SEARCHING
        discovery = WirelessDiscovery(
            this,
            onPort = { endpoint, port ->
                if (!finished) {
                    if (port != null) LastDiscovery.state = DiscoveryState.FOUND
                    session?.discovered(endpoint, port)
                    advance()
                }
            },
            onFailure = { finish(if (wifiConnected() == false) WirelessFailure.WIFI_OFFLINE else WirelessFailure.DISCOVERY) },
        )
        discovery?.start()
    }

    private fun advance() {
        val current = session ?: return
        if (SystemClock.elapsedRealtime() >= deadline && !current.operationInFlight &&
            !(current.paired && current.step == Step.START)) return finishTimedOut()
        when (current.step) {
            Step.SEARCH -> show(when (current.search) {
                Search.PAIR -> R.string.km_wifi_search
                Search.SAVED -> R.string.km_wifi_reconnecting
                Search.SAVED_REJECTED -> R.string.km_wifi_saved_rejected
                Search.PAIR_AGAIN -> R.string.km_wifi_retry
            })
            Step.CODE -> show(R.string.km_wifi_enter, current.promptId)
            Step.PAIRING -> show(R.string.km_wifi_pairing)
            Step.WAIT_CONNECT -> show(R.string.km_wifi_paired)
            Step.START -> {
                val port = current.beginStart()
                show(R.string.km_service_starting)
                scope.launch {
                    val sent = operation {
                        val command = ServicePolicy.serverStartCommand(applicationInfo.sourceDir, ServiceMode.ADB)
                        WirelessService.launch(this@ShizukuWirelessPair, port, command)
                    }
                    // A completed shell command alone does not establish a running service.
                    if (!sent && wifiConnected() == false) {
                        finish(WirelessFailure.WIFI_OFFLINE)
                    } else if (sent) {
                        current.commandSent()
                        delay(12_000L)
                        finishTimedOut()
                    } else if (current.paired) {
                        finish(WirelessFailure.START)
                    } else {
                        current.savedKeyRejected()
                        recordFailure(this@ShizukuWirelessPair, WirelessFailure.SAVED_REJECTED)
                        advance()
                    }
                }
            }
            Step.STARTING, Step.CONFIRMING -> Unit
        }
    }

    @MainThread
    private fun submit(id: Int, code: String) {
        val current = session ?: return
        if (finished || current.step != Step.CODE || id != current.promptId) return
        if (SystemClock.elapsedRealtime() >= deadline) return finishTimedOut()
        if (wifiConnected() == false) return finish(WirelessFailure.WIFI_OFFLINE)
        if (!localNetworkAllowed()) return finish(WirelessFailure.LOCAL_NETWORK)
        val port = current.submit(id, code) ?: return show(R.string.km_wifi_invalid, id, force = true)
        advance()
        scope.launch {
            val paired = operation {
                WirelessService.pair(this@ShizukuWirelessPair, port, code)
                true
            }
            current.pairingFinished(paired)
            recordFailure(this@ShizukuWirelessPair, if (paired) null else WirelessFailure.PAIRING)
            advance()
        }
    }

    private suspend fun operation(block: () -> Boolean): Boolean = try {
        withTimeoutOrNull(18_000L) { runInterruptible(Dispatchers.IO, block) } == true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    } catch (_: LinkageError) {
        false
    }

    private fun action(action: String, prompt: Int = -1): PendingIntent {
        val intent = Intent(this, ShizukuWirelessPair::class.java)
            .setAction(action)
            .putExtra(SESSION, sessionId)
            .putExtra(PROMPT, prompt)
        // Only RemoteInput needs a mutable intent. Never accept a port or command from it.
        val mutability = when {
            action != REPLY -> PendingIntent.FLAG_IMMUTABLE
            Build.VERSION.SDK_INT >= 31 -> PendingIntent.FLAG_MUTABLE
            else -> 0
        }
        return PendingIntent.getService(this, prompt, intent, PendingIntent.FLAG_CANCEL_CURRENT or mutability)
    }

    private fun notification(message: Int, prompt: Int = -1, done: Boolean = false): Notification {
        val text = strings.getString(message)
        val progressOnly = prompt < 0 && !done
        val builder = NotificationCompat.Builder(this, if (progressOnly) SEARCH_CHANNEL else CHANNEL)
            .setSmallIcon(R.drawable.ic_magisk_outline)
            .setContentTitle(strings.getString(if (prompt >= 0) R.string.km8_code_title else R.string.km_service_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(if (prompt >= 0) Notification.CATEGORY_EVENT else Notification.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setOngoing(!done)
            .setAutoCancel(done)
            .setSilent(progressOnly)
        // Switching activities dismisses Android's pairing dialog. Keep the
        // notification body inert until the flow is over.
        if (done) {
            val open = Intent(this, MainActivity::class.java)
                .putExtra(Const.Key.OPEN_SECTION, Const.Nav.SHIZUKU)
            builder.setContentIntent(PendingIntent.getActivity(
                this, NOTIFICATION, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ))
        }
        if (prompt >= 0) {
            // Bound the standalone request even if Android kills the service without onDestroy.
            builder.setTimeoutAfter((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
                .setOnlyAlertOnce(true)
            val input = RemoteInput.Builder(INPUT).setLabel(strings.getString(R.string.km_wifi_code)).build()
            builder.addAction(
                NotificationCompat.Action.Builder(0, strings.getString(R.string.km_wifi_reply), action(REPLY, prompt))
                    .addRemoteInput(input)
                    .setAllowGeneratedReplies(false)
                    .setAuthenticationRequired(true)
                    .build()
            )
        }
        if (done) builder.setTimeoutAfter(30_000L)
        else if (prompt < 0) builder.addAction(0, strings.getString(android.R.string.cancel), action(CANCEL))
        return builder.build()
    }

    private fun show(message: Int, prompt: Int = -1, force: Boolean = false) {
        if (finished || (!force && status.value?.message == message && lastPrompt == prompt)) return
        val previous = lastPrompt
        val request = if (inApp && prompt >= 0) session?.codeRequest(::submit) else null
        status.value = WirelessProgress(message, inApp, request)
        lastPrompt = prompt
        try {
            if (inApp) {
                val text = if (prompt >= 0) R.string.km9_wait_in_app else message
                manager.notify(NOTIFICATION, notification(text))
                return
            }
            if (previous >= 0 && previous != prompt) {
                if (message == R.string.km_wifi_pairing) {
                    // Android can keep direct replies alive after cancel(). Acknowledge on the
                    // same ID, without an action or a copy of the submitted text.
                    val received = NotificationCompat.Builder(this, CHANNEL)
                        .setSmallIcon(R.drawable.ic_magisk_outline)
                        .setContentTitle(strings.getString(message))
                        .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                        .setSilent(true)
                        .setOnlyAlertOnce(true)
                        .setTimeoutAfter(1_000L)
                        .build()
                    manager.notify(CODE_REQUEST, received)
                } else manager.cancel(CODE_REQUEST)
            }
            if (prompt >= 0) {
                if (!pairChannel().enabled) return finish(WirelessFailure.NOTIFICATIONS)
                // Keep the foreground status silent. A new notification can alert even when
                // System UI suppresses alerts for updates to an ongoing notification.
                if (previous < 0) manager.notify(NOTIFICATION, notification(R.string.km8_wait_code))
                manager.notify(CODE_REQUEST, notification(message, prompt))
            } else {
                manager.notify(NOTIFICATION, notification(message))
            }
        } catch (_: SecurityException) {
            finish(WirelessFailure.NOTIFICATIONS)
        }
    }

    private fun finish(issue: WirelessFailure? = null, started: Boolean = false) {
        if (finished) return
        finished = true
        manager.cancel(CODE_REQUEST)
        session = null
        stopObserving?.invoke()
        stopObserving = null
        discovery?.close()
        if (issue == WirelessFailure.WIFI_OFFLINE) {
            LastDiscovery.state = DiscoveryState.OFFLINE
        } else if (issue == WirelessFailure.DISCOVERY) {
            LastDiscovery.state = DiscoveryState.FAILED
        } else if (issue == WirelessFailure.SEARCH_TIMEOUT || issue == WirelessFailure.SAVED_TIMEOUT ||
            issue == WirelessFailure.CONNECT_TIMEOUT) {
            // Finding one endpoint doesn't guarantee the required one was announced.
            LastDiscovery.state = DiscoveryState.TIMEOUT
        } else if (LastDiscovery.state == DiscoveryState.SEARCHING) {
            LastDiscovery.state = if (issue == null) DiscoveryState.IDLE else DiscoveryState.TIMEOUT
        }
        scope.cancel()
        if (issue != null || started) recordFailure(this, issue)
        status.value = null
        // Detaching can asynchronously repost the last foreground notification,
        // overwriting a result with the same ID on newer Android versions.
        stopForeground(STOP_FOREGROUND_REMOVE)
        val result = if (started) R.string.km_wifi_started else issue?.takeUnless { it == WirelessFailure.WIFI_OFFLINE }?.message
        if (!inApp && result != null) {
            runCatching { manager.notify(RESULT, notification(result, done = true)) }
        }
        stopSelf()
    }

    private fun finishTimedOut() {
        if (ServiceClient.state.value.running) return finish(started = true)
        finish(if (wifiConnected() == false) WirelessFailure.WIFI_OFFLINE
            else session?.timeout ?: WirelessFailure.SEARCH_TIMEOUT)
    }
    override fun onTimeout(startId: Int) = finishTimedOut()

    override fun onDestroy() {
        finish()
        super.onDestroy()
    }
}
