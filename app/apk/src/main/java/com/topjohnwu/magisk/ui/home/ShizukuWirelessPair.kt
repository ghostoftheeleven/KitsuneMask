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
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import com.topjohnwu.magisk.core.R
import com.topjohnwu.magisk.core.base.BaseService
import com.topjohnwu.magisk.core.utils.LocaleSetting
import com.topjohnwu.magisk.ui.MainActivity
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

@RequiresApi(30)
internal fun Context.pairNotificationsEnabled(): Boolean {
    val manager = getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(
        NotificationChannel(CHANNEL, getString(R.string.km_pairing_channel), NotificationManager.IMPORTANCE_HIGH)
    )
    return manager.areNotificationsEnabled() &&
        manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
}

/** Runs only during a visible, user-initiated Settings round trip. */
@RequiresApi(30)
internal class ShizukuWirelessPair : BaseService() {
    companion object {
        private val status = MutableStateFlow<Int?>(null)
        val progress = status.asStateFlow()

        fun start(context: Context) {
            context.startForegroundService(Intent(context, ShizukuWirelessPair::class.java).setAction(START))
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
                startSearch()
            } catch (_: RuntimeException) {
                finish(R.string.km_wifi_search_failed)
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

    private fun startSearch() {
        if (!pairNotificationsEnabled()) return finish()
        manager.cancel(RESULT)
        val message = R.string.km_wifi_search
        startForeground(NOTIFICATION, notification(message))
        status.value = message
        ServiceClient.start(this)
        scope.launch {
            // Leave headroom under the platform's three-minute shortService limit.
            delay(150_000L)
            finish(R.string.km_wifi_timeout)
        }
        scope.launch {
            ServiceClient.state.first { it.running }
            finish(R.string.km_wifi_started)
        }
        if (finished) return
        session = WirelessSession(WirelessService.hasLocalKey(this))
        discovery = WirelessDiscovery(
            this,
            onPort = { endpoint, port ->
                session?.discovered(endpoint, port)
                advance()
            },
            onFailure = { finish(R.string.km_wifi_search_failed) },
        )
        discovery?.start()
    }

    private fun advance() {
        val current = session ?: return
        when (current.step) {
            Step.SEARCH -> show(R.string.km_wifi_search)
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
                    if (sent) {
                        delay(12_000L)
                        finish(R.string.km_service_start_failed)
                    } else if (current.paired) {
                        finish(R.string.km_service_start_failed)
                    } else {
                        current.savedKeyRejected()
                        advance()
                    }
                }
            }
            Step.STARTING -> Unit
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
            if (!paired && current.step == Step.SEARCH) show(R.string.km_wifi_retry) else advance()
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
            builder.setContentIntent(PendingIntent.getActivity(
                this, NOTIFICATION, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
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
            finish()
        }
    }

    private fun finish(result: Int? = null) {
        if (finished) return
        finished = true
        session = null
        discovery?.close()
        scope.cancel()
        status.value = null
        // Detaching can asynchronously repost the last foreground notification,
        // overwriting a result with the same ID on newer Android versions.
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (result != null) {
            runCatching { manager.notify(RESULT, notification(result, done = true)) }
        }
        stopSelf()
    }

    override fun onTimeout(startId: Int) = finish(R.string.km_wifi_timeout)

    override fun onDestroy() {
        finish()
        super.onDestroy()
    }
}
