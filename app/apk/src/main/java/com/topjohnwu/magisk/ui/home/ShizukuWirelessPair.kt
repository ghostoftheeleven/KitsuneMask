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
private const val NOTIFICATION = 0x0A71
private const val RESULT = 0x0A72
private const val INPUT = "km_pair_code"
private const val START = "kitsune.wifi.START"
private const val CANCEL = "kitsune.wifi.CANCEL"
private const val REPLY = "kitsune.wifi.REPLY"
private const val SESSION = "session"
private const val PROMPT = "prompt"
private const val RECONNECT = "reconnect"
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

internal fun Context.canShowPairNotifications(): Boolean {
    val manager = getSystemService(NotificationManager::class.java)
    return manager.areNotificationsEnabled() && (Build.VERSION.SDK_INT < 30 ||
        manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE)
}

@RequiresApi(30)
internal fun Context.pairNotificationsEnabled(): Boolean {
    val manager = getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(
        NotificationChannel(CHANNEL, getString(R.string.km_pairing_channel), NotificationManager.IMPORTANCE_HIGH)
    )
    return canShowPairNotifications()
}

/** Runs only during a visible, user-initiated launch or pairing attempt. */
@RequiresApi(30)
internal class ShizukuWirelessPair : BaseService() {
    companion object {
        private val status = MutableStateFlow<Int?>(null)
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

        fun start(context: Context, reconnect: Boolean) {
            val intent = Intent(context, ShizukuWirelessPair::class.java)
                .setAction(START)
                .putExtra(RECONNECT, reconnect)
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
    private var lastPrompt = -1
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
                startSearch(intent.getBooleanExtra(RECONNECT, false))
            } catch (_: RuntimeException) {
                finish(WirelessFailure.DISCOVERY)
            }
        } else if (session == null) {
            stopSelf()
        } else if (intent != null && intent.getLongExtra(SESSION, -1) == sessionId) {
            when (intent.action) {
                CANCEL -> finish()
                REPLY -> reply(intent)
            }
        }
        return START_NOT_STICKY
    }

    private fun startSearch(reconnect: Boolean) {
        if (!pairNotificationsEnabled()) return finish(WirelessFailure.NOTIFICATIONS)
        manager.cancel(RESULT)
        val saved = reconnect && WirelessService.hasLocalKey(this)
        val message = if (saved) R.string.km_wifi_reconnecting else R.string.km_wifi_search
        startForeground(NOTIFICATION, notification(message))
        status.value = message
        session = WirelessSession(saved)
        stopObserving = observeWifi { connected ->
            if (!connected) finish(WirelessFailure.WIFI_OFFLINE)
        }
        if (wifiConnected() == false) return finish(WirelessFailure.WIFI_OFFLINE)
        ServiceClient.start(this)
        scope.launch {
            // Leave headroom under the platform's three-minute shortService limit.
            delay(150_000L)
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

    private fun reply(intent: Intent) {
        val current = session ?: return
        val id = intent.getIntExtra(PROMPT, -1)
        if (current.step != Step.CODE || id != current.promptId) return
        val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(INPUT)?.toString()?.trim().orEmpty()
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
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_magisk_outline)
            .setContentTitle(strings.getString(R.string.km_service_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setOngoing(!done)
            .setAutoCancel(done)
            .setSilent(prompt < 0 && !done)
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
            val input = RemoteInput.Builder(INPUT).setLabel(strings.getString(R.string.km_wifi_code)).build()
            builder.addAction(
                NotificationCompat.Action.Builder(0, strings.getString(R.string.km_wifi_reply), action(REPLY, prompt))
                    .addRemoteInput(input)
                    .setAllowGeneratedReplies(false)
                    .setAuthenticationRequired(true)
                    .build()
            )
        }
        if (!done) builder.addAction(0, strings.getString(android.R.string.cancel), action(CANCEL))
        else builder.setTimeoutAfter(30_000L)
        return builder.build()
    }

    private fun show(message: Int, prompt: Int = -1, force: Boolean = false) {
        if (finished || (!force && status.value == message && lastPrompt == prompt)) return
        status.value = message
        lastPrompt = prompt
        try {
            manager.notify(NOTIFICATION, notification(message, prompt))
        } catch (_: SecurityException) {
            finish(WirelessFailure.NOTIFICATIONS)
        }
    }

    private fun finish(issue: WirelessFailure? = null, started: Boolean = false) {
        if (finished) return
        finished = true
        session = null
        stopObserving?.invoke()
        stopObserving = null
        discovery?.close()
        if (issue == WirelessFailure.WIFI_OFFLINE) {
            LastDiscovery.state = DiscoveryState.OFFLINE
        } else if (issue == WirelessFailure.DISCOVERY) {
            LastDiscovery.state = DiscoveryState.FAILED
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
        if (result != null) {
            runCatching { manager.notify(RESULT, notification(result, done = true)) }
        }
        stopSelf()
    }

    private fun finishTimedOut() = finish(
        if (wifiConnected() == false) WirelessFailure.WIFI_OFFLINE
        else session?.timeout ?: WirelessFailure.SEARCH_TIMEOUT
    )
    override fun onTimeout(startId: Int) = finishTimedOut()

    override fun onDestroy() {
        finish()
        super.onDestroy()
    }
}
