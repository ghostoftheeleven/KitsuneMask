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
import android.os.SystemClock
import androidx.core.content.getSystemService
import com.topjohnwu.magisk.core.Const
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
    // Zero means a legacy server (including Alpha 5) with no version field.
    val serverVersion: Int = 0,
) {
    internal fun needsRestart(managerVersion: Int) = running && serverVersion != managerVersion

    internal fun matchesServer(expectedPid: Int) = running && expectedPid > 0 && serverPid == expectedPid

    internal fun matchesPrompt(id: Int, expectedPid: Int, now: Long) =
        matchesServer(expectedPid) && prompts.any { it.id == id && it.deadline > now }
}

/**
 * Manager-process view of the standalone service. Holds a direct IBinder to the
 * service (never a proxy through a persistent manager foreground service), so
 * closing the activity does not stop ADB/root privileges and reopening it
 * immediately shows the server's authoritative grant list.
 */
object ServiceClient {
    const val EXTRA_PROMPT_ID = "kitsune.service.prompt_id"
    const val EXTRA_SERVER_PID = "kitsune.service.server_pid"
    private const val TAG = "KitsuneService"
    private const val NOTIF_CHANNEL = "kitsune_service"
    private const val NOTIF_TAG = "kitsune_service_prompt"
    private const val LEGACY_NOTIF_ID = 0x4B31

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
    private val notifiedPrompts = HashMap<Int, Int>() // prompt ID -> serving PID
    private var clearedOrphans = false
    private val pollLock = Any()
    private val history = PermissionHistory { requireNotNull(appContext) }
    internal val historyState = history.updates

    internal fun promptNotificationsEnabled(context: Context): Boolean {
        val manager = context.getSystemService<NotificationManager>() ?: return false
        return manager.areNotificationsEnabled() && (Build.VERSION.SDK_INT < 26 ||
            manager.getNotificationChannel(NOTIF_CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE)
    }

    fun setUiResumed(value: Boolean) {
        uiResumed = value
        scope.launch { updateNotifications() }
    }

    internal suspend fun clearHistory() = withContext(Dispatchers.IO) {
        if (appContext != null) synchronized(pollLock) {
            // Include any decisions still waiting for the next periodic poll.
            pollNow()
            history.clear()
        }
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
            mutableState.value = ServiceUiState()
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
            mutableState.value = ServiceUiState()
        }
        scope.launch { updateNotifications() }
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

    // Serialize the read/ack cycle across periodic polls, immediate refreshes and clear.
    private fun pollNow(): Unit = synchronized(pollLock) {
        if (appContext == null) return
        val cursor = history.cursor()
        val b = currentBinder() ?: return updateNotifications()
        try {
            val (snapshot, batch) = controlCall(b, ServicePolicy.TX_STATE, {
                it.writeString(cursor)
            }, ::readStateBundle) ?: return
            synchronized(lock) {
                if (binder !== b) return
                mutableState.value = snapshot
            }
            if (batch != null) history.receive(batch)
        } catch (e: Exception) {
            Timber.tag(TAG).d(e, "State poll failed")
            if (!b.pingBinder()) detachIfSame(b)
        } finally {
            // Even a failed refresh must retire expired requests on Android 7.
            updateNotifications()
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

    private fun readStateBundle(parcel: Parcel): Pair<ServiceUiState, PermissionBatch?>? {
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
                item.getLong("lastActiveAt", 0L).coerceAtLeast(0L),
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
        val batch = PermissionBatch.decode(
            bundle.getString("historyCursor"),
            bundle.getStringArrayList("historyEvents").orEmpty(),
        )
        return ServiceUiState(
            true, mode, bundle.getInt("pid", 0), grants, prompts,
            bundle.getInt("managerVersion", 0).coerceAtLeast(0),
        ) to batch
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

    suspend fun respondPrompt(id: Int, allow: Boolean, durationMs: Long, expectedPid: Int): Boolean {
        val ok = withContext(Dispatchers.IO) {
            val b = currentBinder() ?: return@withContext false
            synchronized(lock) {
                if (binder !== b || !mutableState.value.matchesPrompt(id, expectedPid, SystemClock.elapsedRealtime())) {
                    return@withContext false
                }
            }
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

    suspend fun setGrant(uid: Int, pkg: String?, action: Int, durationMs: Long, expectedPid: Int): Boolean {
        val ok = withContext(Dispatchers.IO) {
            val b = currentBinder() ?: return@withContext false
            synchronized(lock) {
                if (binder !== b || !mutableState.value.matchesServer(expectedPid)) return@withContext false
            }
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

    suspend fun stopService(expectedPid: Int): Boolean {
        val ok = withContext(Dispatchers.IO) {
            val b = currentBinder() ?: return@withContext false
            synchronized(lock) {
                val snapshot = mutableState.value
                if (binder !== b || !snapshot.matchesServer(expectedPid) || snapshot.prompts.isNotEmpty()) {
                    return@withContext false
                }
            }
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

    private fun updateNotifications() {
        val context = appContext ?: return
        synchronized(notifiedPrompts) {
            val snapshot = mutableState.value
            val now = SystemClock.elapsedRealtime()
            val live = snapshot.prompts.filter {
                !uiResumed && snapshot.serverPid > 0 && it.deadline > now
            }
            if (clearedOrphans && notifiedPrompts.isEmpty() && live.isEmpty()) return
            val manager = context.getSystemService<NotificationManager>() ?: return
            try {
                if (!clearedOrphans) {
                    // A previous manager process may have died while a request was open.
                    manager.cancel(LEGACY_NOTIF_ID)
                    manager.activeNotifications.filter { it.tag == NOTIF_TAG }.forEach {
                        manager.cancel(NOTIF_TAG, it.id)
                    }
                    clearedOrphans = true
                }
                val stale = notifiedPrompts.filter { (id, pid) ->
                    pid != snapshot.serverPid || live.none { it.id == id }
                }
                for (id in stale.keys) {
                    manager.cancel(NOTIF_TAG, id)
                    notifiedPrompts.remove(id)
                }
                for (prompt in live) {
                    if (prompt.id in notifiedPrompts) continue
                    if (!manager.areNotificationsEnabled()) return
                    if (postPromptNotification(context, manager, snapshot, prompt)) {
                        notifiedPrompts[prompt.id] = snapshot.serverPid
                    }
                }
            } catch (e: Exception) {
                Timber.tag(TAG).w(e, "Could not update permission notifications")
            }
        }
    }

    private fun postPromptNotification(
        context: Context,
        manager: NotificationManager,
        snapshot: ServiceUiState,
        prompt: PromptView,
    ): Boolean {
        val modeText = if (snapshot.mode == ServiceMode.ROOT) {
            context.getString(R.string.km_service_mode_root)
        } else {
            context.getString(R.string.km_service_mode_adb)
        }
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            ?.setAction("$NOTIF_TAG.${snapshot.serverPid}")
            ?.putExtra(Const.Key.OPEN_SECTION, Const.Nav.SHIZUKU)
            ?.putExtra(EXTRA_PROMPT_ID, prompt.id)
            ?.putExtra(EXTRA_SERVER_PID, snapshot.serverPid)
            ?: return false
        val pending = PendingIntent.getActivity(
            context, prompt.id, launch,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(
                NOTIF_CHANNEL,
                context.getString(R.string.km_service_channel),
                NotificationManager.IMPORTANCE_HIGH,
            ))
            android.app.Notification.Builder(context, NOTIF_CHANNEL)
                .setTimeoutAfter((prompt.deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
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
            .setOnlyAlertOnce(true)
            .build()
        return try {
            manager.notify(NOTIF_TAG, prompt.id, notification)
            true
        } catch (_: SecurityException) {
            // Notification permission can be withdrawn between the check and notify().
            false
        }
    }
}
