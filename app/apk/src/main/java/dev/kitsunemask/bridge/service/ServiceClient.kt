package dev.kitsunemask.bridge.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.RemoteException
import androidx.core.content.getSystemService
import com.topjohnwu.magisk.core.R
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.shizuku.server.IShizukuService
import timber.log.Timber

data class ServiceUiState(
    val running: Boolean = false,
    val mode: ServiceMode? = null,
    val serverPid: Int = 0,
    val grants: List<GrantView> = emptyList(),
    val prompts: List<PromptView> = emptyList(),
)

/**
 * Manager-process view of the standalone service. Holds a direct IBinder to the
 * service (never a proxy through a persistent manager foreground service), so
 * closing the activity does not stop ADB/root privileges and reopening it
 * immediately shows the server's authoritative grant list.
 */
object ServiceClient {
    private const val TAG = "KitsuneService"
    private const val NOTIF_CHANNEL = "kitsune_service"
    private const val NOTIF_ID = 0x4B31

    private val mutableState = MutableStateFlow(ServiceUiState())
    val state: StateFlow<ServiceUiState> = mutableState.asStateFlow()

    private val lock = Any()
    private var binder: IBinder? = null
    private var watched: IBinder? = null
    private var watchedDeath: IBinder.DeathRecipient? = null
    private val pollerStarted = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var appContext: Context? = null
    @Volatile private var uiResumed: Boolean = false
    private val notifiedPrompts = HashSet<Int>()

    fun setUiResumed(value: Boolean) {
        uiResumed = value
        if (value) cancelNotification()
    }

    fun start(context: Context) {
        if (context.packageName != ServicePolicy.MANAGER_PACKAGE) return
        appContext = context.applicationContext
        if (pollerStarted.compareAndSet(false, true)) {
            scope.launch {
                while (isActive) {
                    pollNow()
                    delay(1_000L)
                }
            }
        }
    }

    /** Invoked by ServiceBridgeProvider on a Binder thread when server pushes its binder. */
    fun attachFromServer(newBinder: IBinder) {
        synchronized(lock) {
            if (binder === newBinder && newBinder.isBinderAlive) return
            unlinkWatchedLocked()
            try {
                val recipient = IBinder.DeathRecipient { onBinderGone(newBinder) }
                newBinder.linkToDeath(recipient, 0)
                watched = newBinder
                watchedDeath = recipient
            } catch (_: RemoteException) {
                return
            }
            binder = newBinder
        }
        scope.launch { pollNow() }
    }

    fun statusSummary(): String {
        val s = mutableState.value
        val mode = s.mode?.wire ?: "none"
        return "running=${s.running} mode=$mode grants=${s.grants.size} prompts=${s.prompts.size}"
    }

    private fun unlinkWatchedLocked() {
        val w = watched
        val d = watchedDeath
        if (w != null && d != null) runCatching { w.unlinkToDeath(d, 0) }
        watched = null
        watchedDeath = null
    }

    fun detachIfSame(target: IBinder?) {
        synchronized(lock) {
            val current = binder
            if (target != null && current != null && target !== current) return
            unlinkWatchedLocked()
            binder = null
        }
        mutableState.value = ServiceUiState()
    }

    private fun onBinderGone(dead: IBinder) {
        detachIfSame(dead)
    }

    fun currentBinder(): IBinder? {
        val b = synchronized(lock) { binder }
        if (b != null && b.isBinderAlive && b.pingBinder()) return b
        if (b != null) detachIfSame(b)
        return null
    }

    private fun pollNow() {
        val b = currentBinder()
        if (b == null) {
            if (mutableState.value.running) mutableState.value = ServiceUiState()
            return
        }
        try {
            val snapshot = controlCall(b, ServicePolicy.TX_STATE, {}) { readStateBundle(it) } ?: return
            mutableState.value = snapshot
            updateNotifications(snapshot)
        } catch (e: Exception) {
            Timber.tag(TAG).d(e, "State poll failed")
            if (!b.pingBinder()) detachIfSame(b)
        }
    }

    private fun <T> controlCall(
        b: IBinder,
        code: Int,
        write: (Parcel) -> Unit,
        read: (Parcel) -> T,
    ): T? {
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        try {
            data.writeInterfaceToken(ServicePolicy.CONTROL_DESCRIPTOR)
            write(data)
            if (!b.transact(code, data, reply, 0)) return null
            reply.setDataPosition(0)
            reply.readException()
            return read(reply)
        } finally {
            data.recycle()
            reply.recycle()
        }
    }

    private fun readStateBundle(parcel: Parcel): ServiceUiState? {
        val bundle = parcel.readBundle(Bundle::class.java.classLoader) ?: return null
        val uid = bundle.getInt("uid", -1)
        val mode = when (bundle.getString("mode")) {
            "adb" -> ServiceMode.ADB
            "root" -> ServiceMode.ROOT
            else -> return null
        }
        if (uid != mode.uid) return null

        val grantBundles = bundle.parcelableList("grants")
        val promptBundles = bundle.parcelableList("prompts")

        val grants = grantBundles.mapNotNull { item ->
            val gUid = item.getInt("uid", -1)
            val pkg = item.getString("pkg") ?: return@mapNotNull null
            if (!ServicePolicy.isAppUid(gUid) || !ServicePolicy.validPackageName(pkg)) return@mapNotNull null
            GrantView(
                gUid, pkg,
                item.getString("label")?.ifBlank { pkg } ?: pkg,
                item.getInt("denied", 0) != 0,
                item.getLong("deadline", 0L).takeIf { it > 0L },
                item.getInt("attached", 0).coerceAtLeast(0),
            )
        }
        val prompts = promptBundles.mapNotNull { item ->
            val id = item.getInt("id", -1)
            val pUid = item.getInt("uid", -1)
            val pkg = item.getString("pkg") ?: return@mapNotNull null
            if (id <= 0 || !ServicePolicy.isAppUid(pUid) || !ServicePolicy.validPackageName(pkg)) {
                return@mapNotNull null
            }
            PromptView(
                id, pUid,
                pkg,
                item.getString("label")?.ifBlank { pkg } ?: pkg,
                item.getLong("deadline", 0L),
            )
        }
        return ServiceUiState(true, mode, bundle.getInt("pid", 0), grants, prompts)
    }

    @Suppress("DEPRECATION")
    private fun Bundle.parcelableList(key: String): List<Bundle> {
        return if (Build.VERSION.SDK_INT >= 33) {
            getParcelableArrayList(key, Bundle::class.java).orEmpty()
        } else {
            getParcelableArrayList<Bundle>(key).orEmpty()
        }
    }

    suspend fun refresh() = withContext(Dispatchers.IO) { pollNow() }

    suspend fun respondPrompt(id: Int, allow: Boolean, durationMs: Long): Boolean {
        val ok = withContext(Dispatchers.IO) {
            val b = currentBinder() ?: return@withContext false
            try {
                controlCall(b, ServicePolicy.TX_RESPOND_PROMPT, {
                    it.writeInt(id)
                    it.writeInt(if (allow) 1 else 0)
                    it.writeLong(durationMs)
                }) { it.readInt() != 0 } == true
            } catch (_: Exception) {
                false
            }
        }
        refresh()
        return ok
    }

    suspend fun setGrant(uid: Int, pkg: String?, action: Int, durationMs: Long): Boolean {
        val ok = withContext(Dispatchers.IO) {
            val b = currentBinder() ?: return@withContext false
            try {
                controlCall(b, ServicePolicy.TX_SET_GRANT, {
                    it.writeInt(uid)
                    it.writeInt(action)
                    it.writeLong(durationMs)
                    it.writeString(pkg)
                }) { it.readInt() != 0 } == true
            } catch (_: Exception) {
                false
            }
        }
        refresh()
        return ok
    }

    suspend fun stopService(): Boolean {
        val ok = withContext(Dispatchers.IO) {
            val b = currentBinder() ?: return@withContext false
            try {
                controlCall(b, ServicePolicy.TX_STOP, {}) { true } == true
            } catch (_: Exception) {
                false
            }
        }
        refresh()
        return ok
    }

    suspend fun pushBinderNow(): Boolean {
        val ok = withContext(Dispatchers.IO) {
            val b = currentBinder() ?: return@withContext false
            try {
                controlCall(b, ServicePolicy.TX_PUSH_BINDER, {}) { true } == true
            } catch (_: Exception) {
                false
            }
        }
        refresh()
        return ok
    }

    /** Called from ServiceBridgeProvider (outside main thread). Never throws to provider callers. */
    fun relayUserService(userBinder: IBinder, token: String, pid: Int): IBinder? {
        if (!ServicePolicy.validToken(token)) return null
        val server = currentBinder() ?: return null
        return try {
            IShizukuService.Stub.asInterface(server).attachUserService(userBinder, Bundle().apply {
                putString(ServicePolicy.US_TOKEN_ARG, token)
                putInt("kitsune.pid", pid)
            })
            server
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Failed to attach user service via relay")
            null
        }
    }

    private fun updateNotifications(snapshot: ServiceUiState) {
        val context = appContext ?: return
        val activeIds = snapshot.prompts.map { it.id }.toSet()
        synchronized(notifiedPrompts) {
            notifiedPrompts.retainAll(activeIds)
            if (snapshot.prompts.isEmpty()) {
                cancelNotification()
                return
            }
            if (uiResumed) return
            for (prompt in snapshot.prompts) {
                if (prompt.id in notifiedPrompts) continue
                notifiedPrompts.add(prompt.id)
                postPromptNotification(context, prompt)
            }
        }
    }

    private fun cancelNotification() {
        runCatching { appContext?.getSystemService<NotificationManager>()?.cancel(NOTIF_ID) }
    }

    private fun postPromptNotification(context: Context, prompt: PromptView) {
        val manager = context.getSystemService<NotificationManager>() ?: return
        if (!manager.areNotificationsEnabled()) return
        val modeText = if (currentBinder() != null && mutableState.value.mode == ServiceMode.ROOT) {
            context.getString(R.string.km_service_mode_root)
        } else {
            context.getString(R.string.km_service_mode_adb)
        }
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                manager.createNotificationChannel(NotificationChannel(
                    NOTIF_CHANNEL,
                    context.getString(R.string.km_service_channel),
                    NotificationManager.IMPORTANCE_HIGH,
                ))
            }
            val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                ?: return
            val pending = PendingIntent.getActivity(
                context, 0, launch,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val builder = if (Build.VERSION.SDK_INT >= 26) {
                android.app.Notification.Builder(context, NOTIF_CHANNEL)
            } else {
                @Suppress("DEPRECATION")
                android.app.Notification.Builder(context).setPriority(android.app.Notification.PRIORITY_HIGH)
            }
            val notification = builder
                .setSmallIcon(R.drawable.ic_magisk_outline)
                .setContentTitle(context.getString(R.string.km_service_prompt_title))
                .setContentText("${prompt.label} · $modeText")
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build()
            manager.notify(NOTIF_ID, notification)
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Could not post permission notification")
        }
    }
}
