package dev.kitsunemask.bridge.service

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import com.topjohnwu.magisk.core.BuildConfig
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import moe.shizuku.api.BinderContainer
import moe.shizuku.server.IRemoteProcess
import moe.shizuku.server.IShizukuApplication
import moe.shizuku.server.IShizukuService
import moe.shizuku.server.IShizukuServiceConnection
import rikka.shizuku.ShizukuApiConstants as Keys
import kotlin.system.exitProcess

/**
 * Shizuku API v13 server running in a dedicated app_process (UID 2000 shell or
 * UID 0 root). Grants are held in memory and never written to disk; they last
 * until revoked, expired, or the service stops/restarts.
 */
// Standalone app_process has no Timber tree; write diagnostics straight to logcat.
@SuppressLint("RestrictedApi", "LogNotTimber")
internal class ShizukuServiceCore(
    private val context: Context,
    val mode: ServiceMode,
    private val managerApk: String,
    private val managerUid: Int,
) : IShizukuService.Stub() {
    private data class SessionKey(val uid: Int, val pid: Int)
    private data class PackageFacts(
        val pkg: String,
        val label: String,
        val uid: Int,
        val installTime: Long,
        val lastUpdateTime: Long,
    )

    private inner class ClientSession(
        val key: SessionKey,
        val app: IShizukuApplication,
        val pkg: String,
        val label: String,
        val apiVersion: Int,
        val installTime: Long,
    ) {
        val processes = LinkedHashSet<RemoteProcessHolder>()
        @Volatile var closed = false
        var deathRecipient: IBinder.DeathRecipient? = null
    }

    private val lock = Any()
    private val sessions = HashMap<SessionKey, ClientSession>()
    private val events = PermissionEvents(mode)
    private val grants = GrantBook(events)
    private val prompts = PromptBook(events)
    private val stopped = AtomicBoolean(false)
    private val users = UserServiceController(context, managerApk, Handler(Looper.getMainLooper()))
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pushExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "KitsuneBinderPush").apply { isDaemon = true }
    }
    private val serverPid = Process.myPid()
    private val serverUid = Process.myUid()
    private val startedAt = SystemClock.elapsedRealtime()
    private val activityManager: ActivityManager? by lazy {
        runCatching { context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager }.getOrNull()
    }

    // Accessed only on pushExecutor.
    private val pushedPids = HashMap<String, MutableSet<Int>>()
    private val lastPushAt = HashMap<String, Long>()
    private val lastUidPush = HashMap<Int, Long>()
    private var clientsCache: Map<String, Int> = emptyMap()
    private var clientsCacheAt = 0L
    private var notifiedManagerPid = -1
    private var lastManagerNotifyAt = 0L
    private var lastSlowSweep = 0L
    @Volatile private var watcher: ClientProcessWatcher? = null

    private val sweeper = object : Runnable {
        override fun run() {
            if (stopped.get()) return
            sweepOnce()
            mainHandler.postDelayed(this, 1_000L)
        }
    }

    fun start() {
        mainHandler.postDelayed(sweeper, 1_000L)
        pushExecutor.execute {
            try {
                watcher = ClientProcessWatcher(
                    onUidActive = { uid -> enqueueUidBinderPush(uid) },
                    onUidInactive = { uid -> pushExecutor.execute { lastUidPush.remove(uid) } },
                ).also {
                    val ok = it.start()
                    Log.i(TAG, "System UID/process observers active: $ok")
                }
                refreshClientsCache()
                pushBinderToAllClients(force = true)
            } catch (t: Throwable) {
                Log.w(TAG, "Initial binder push / observer setup failed", t)
            }
            if (stopped.get()) runCatching { watcher?.stop() }
        }
        // Leave the serial worker free for app starts, grants and manual refreshes
        // between scans. All client cache mutations still run on this one thread.
        pushExecutor.scheduleWithFixedDelay(::scanClients, 5L, 5L, TimeUnit.SECONDS)
    }

    private fun scanClients() {
        if (stopped.get()) return
        try {
            scanProcessesAndNotify()
        } catch (t: Throwable) {
            Log.w(TAG, "Process scan / manager notify failed", t)
        }
        try {
            users.sweep()
            checkManagerAlive()
            checkGrantPackages()
            if (SystemClock.elapsedRealtime() - clientsCacheAt > 20_000L) refreshClientsCache()
        } catch (t: Throwable) {
            Log.w(TAG, "Background sweep failed", t)
        }
    }

    private fun enqueueUidBinderPush(uid: Int) {
        if (stopped.get()) return
        if (uid != managerUid && !ServicePolicy.isAppUid(uid)) return
        pushExecutor.execute {
            if (stopped.get()) return@execute
            val nowMs = System.currentTimeMillis()
            val prev = lastUidPush[uid] ?: 0L
            if (nowMs - prev < UID_EVENT_DEBOUNCE_MS) return@execute
            lastUidPush[uid] = nowMs
            if (uid == managerUid) {
                notifyManagerBinder(force = true)
            } else {
                var pkgs = cachedClients().filterValues { it == uid }.keys.toList()
                if (pkgs.isEmpty()) {
                    refreshClientsCache()
                    pkgs = cachedClients().filterValues { it == uid }.keys.toList()
                }
                for (pkg in pkgs) {
                    try {
                        pushBinderToPackage(pkg, force = true)
                    } catch (t: Throwable) {
                        Log.w(TAG, "Fast binder push failed for $pkg", t)
                    }
                }
            }
        }
    }

    private fun cachedClients(): Map<String, Int> {
        val nowMs = System.currentTimeMillis()
        if (clientsCache.isEmpty() || nowMs - clientsCacheAt > CLIENTS_CACHE_MS) refreshClientsCache()
        return clientsCache
    }

    private fun refreshClientsCache() {
        clientsCache = installedShizukuClients()
        clientsCacheAt = System.currentTimeMillis()
    }

    private fun notifyManagerBinder(force: Boolean) {
        val nowMs = System.currentTimeMillis()
        if (!force && nowMs - lastManagerNotifyAt < 2_000L) return
        try {
            ProviderLink(ServicePolicy.BRIDGE_AUTHORITY, 0).use { link ->
                link.call("serviceOnline", null, Bundle().apply {
                    putBinder("binder", asBinder())
                    putInt("uid", serverUid)
                    putInt("pid", serverPid)
                })
            }
            lastManagerNotifyAt = nowMs
            Log.i(TAG, "Manager notified with service binder")
        } catch (t: Throwable) {
            Log.w(TAG, "Could not notify manager", t)
        }
    }

    private fun now() = SystemClock.elapsedRealtime()

    private fun attachedCount(uid: Int): Int {
        synchronized(lock) {
            return sessions.values.count { it.key.uid == uid && !it.closed && isSessionAllowedLocked(it) }
        }
    }

    private fun isSessionAllowedLocked(session: ClientSession): Boolean =
        !session.closed && session.app.asBinder().isBinderAlive &&
            grants.isAllowed(session.key.uid, session.pkg, now(), session.installTime)

    private fun isManagerCaller(): Boolean {
        val uid = Binder.getCallingUid()
        val pid = Binder.getCallingPid()
        if (uid == serverUid && pid == serverPid) return true
        if (!ServicePolicy.isAppUid(uid) || uid != managerUid) return false
        return context.packageManager.getPackagesForUid(uid)?.singleOrNull() == ServicePolicy.MANAGER_PACKAGE
    }

    private fun enforceControlCaller(func: String) {
        if (!isManagerCaller()) {
            throw SecurityException("Permission Denial: $func from pid=${Binder.getCallingPid()} is not manager")
        }
    }

    private fun enforceCallingPermission(func: String): ClientSession? {
        val uid = Binder.getCallingUid()
        val pid = Binder.getCallingPid()
        if (uid == serverUid || pid == serverPid) return null
        val session = synchronized(lock) {
            val found = sessions[SessionKey(uid, pid)]
            if (found != null && isSessionAllowedLocked(found)) {
                grants.recordUse(uid, found.pkg, now(), found.installTime, System.currentTimeMillis())
                found
            } else null
        }
        if (session == null) throw SecurityException("Permission Denial: $func from uid=$uid requires permission")
        return session
    }

    private fun findSession(): ClientSession? {
        val key = SessionKey(Binder.getCallingUid(), Binder.getCallingPid())
        return synchronized(lock) { sessions[key] }
    }

    private fun requireSession(): ClientSession =
        findSession() ?: throw IllegalStateException("Not an attached client")

    // ---------------- IShizukuService implementation ----------------

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == IBinder.INTERFACE_TRANSACTION) return super.onTransact(code, data, reply, flags)
        if (code == Keys.BINDER_TRANSACTION_transact) {
            data.enforceInterface(ServicePolicy.BINDER_DESCRIPTOR)
            transactRemote(data, reply, flags)
            return true
        }
        if (code == 14) {
            data.enforceInterface(ServicePolicy.BINDER_DESCRIPTOR)
            val binder = data.readStrongBinder()
            val packageName = data.readString()
            val args = Bundle().apply {
                putString(Keys.ATTACH_APPLICATION_PACKAGE_NAME, packageName)
                putInt(Keys.ATTACH_APPLICATION_API_VERSION, -1)
            }
            attachApplication(IShizukuApplication.Stub.asInterface(binder), args)
            reply?.writeNoException()
            return true
        }
        if (code in ServicePolicy.TX_STATE..ServicePolicy.TX_PUSH_BINDER) {
            data.enforceInterface(ServicePolicy.CONTROL_DESCRIPTOR)
            enforceControlCaller("control")
            handleControl(code, data, reply)
            return true
        }
        return super.onTransact(code, data, reply, flags)
    }

    private fun transactRemote(data: Parcel, reply: Parcel?, flags: Int) {
        val session = enforceCallingPermission("transactRemote")
        require(data.dataSize() in 0..1_048_576) { "Transaction too large" }
        val target = data.readStrongBinder() ?: throw IllegalArgumentException("Null target binder")
        if (target === asBinder() || runCatching {
                target.queryLocalInterface(ServicePolicy.BINDER_DESCRIPTOR) != null
            }.getOrDefault(false)) {
            throw SecurityException("Refusing self-referential Shizuku transact")
        }
        val targetCode = data.readInt()
        val apiVersion = session?.apiVersion ?: ServicePolicy.API_VERSION
        val targetFlags = (if (apiVersion >= 13) data.readInt() else flags) and IBinder.FLAG_ONEWAY
        if (targetFlags and IBinder.FLAG_ONEWAY == 0 && reply == null) {
            throw IllegalArgumentException("Synchronous target call needs a reply parcel")
        }

        val inner = Parcel.obtain()
        try {
            inner.appendFrom(data, data.dataPosition(), data.dataAvail())
            val identity = Binder.clearCallingIdentity()
            try {
                target.transact(targetCode, inner, reply, targetFlags)
            } finally {
                Binder.restoreCallingIdentity(identity)
            }
        } finally {
            inner.recycle()
        }
    }

    override fun getVersion(): Int = ServicePolicy.API_VERSION

    override fun getUid(): Int = serverUid

    override fun checkPermission(permission: String?): Int {
        enforceCallingPermission("checkPermission")
        if (permission.isNullOrBlank() || permission.length > 256 ||
            permission.any { it.code < 32 || it.code == 127 }) return PackageManager.PERMISSION_DENIED
        return if (serverUid == 0) PackageManager.PERMISSION_GRANTED
        else context.checkPermission(permission, serverPid, serverUid)
    }

    override fun newProcess(cmd: Array<out String>?, env: Array<out String>?, dir: String?): IRemoteProcess {
        val session = enforceCallingPermission("newProcess")
        require(!cmd.isNullOrEmpty() && cmd.size <= 64) { "Invalid command" }
        require(cmd.all { it.length in 1..8192 } && cmd.sumOf { it.length } <= 65_536) {
            "Invalid command arguments"
        }
        require(env == null || (env.size <= 256 && env.all { it.length <= 8192 })) {
            "Invalid environment"
        }
        require(dir == null || (dir.length <= 1024 && File(dir).isDirectory)) { "Invalid working directory" }

        val process = Runtime.getRuntime().exec(
            cmd.map { it }.toTypedArray(),
            env?.map { it }?.toTypedArray(),
            dir?.let { File(it) },
        )
        val holder = RemoteProcessHolder(process, session?.app?.asBinder()) { closed ->
            if (session != null) synchronized(lock) { session.processes.remove(closed) }
        }
        if (session != null) {
            val keep = synchronized(lock) {
                if (!session.closed) {
                    session.processes.add(holder)
                    true
                } else {
                    false
                }
            }
            if (!keep) {
                holder.destroyQuietly()
                throw SecurityException("Client session ended")
            }
        }
        return holder
    }

    override fun getSELinuxContext(): String {
        enforceCallingPermission("getSELinuxContext")
        return ProcessRuntime.selinuxContext() ?: "u:r:shell:s0"
    }

    override fun getSystemProperty(name: String?, defaultValue: String?): String {
        enforceCallingPermission("getSystemProperty")
        if (name.isNullOrBlank()) return defaultValue ?: ""
        return ProcessRuntime.systemPropertyGet(name, defaultValue)
    }

    override fun setSystemProperty(name: String?, value: String?) {
        enforceCallingPermission("setSystemProperty")
        if (name.isNullOrBlank()) throw IllegalArgumentException("Property name is required")
        ProcessRuntime.systemPropertySet(name, value)
    }

    override fun addUserService(conn: IShizukuServiceConnection?, options: Bundle?): Int {
        val session = enforceCallingPermission("addUserService")
        val apiVersion = session?.apiVersion ?: ServicePolicy.API_VERSION
        return users.add(conn, options, Binder.getCallingUid(), apiVersion)
    }

    override fun removeUserService(conn: IShizukuServiceConnection?, options: Bundle?): Int {
        enforceCallingPermission("removeUserService")
        return users.remove(conn, options, Binder.getCallingUid())
    }

    override fun attachUserService(binder: IBinder?, options: Bundle?) {
        if (!isManagerCaller() && Binder.getCallingUid() != serverUid) {
            throw SecurityException("Permission Denial: attachUserService")
        }
        val token = options?.getString(ServicePolicy.US_TOKEN_ARG)
        val pid = options?.getInt(KEY_PID, -1) ?: -1
        if (!users.attach(binder, token, pid)) {
            throw SecurityException("Unknown, expired or already attached user service token")
        }
    }

    override fun exit() {
        enforceControlCaller("exit")
        shutdownAsync()
    }

    override fun dispatchPackageChanged(intent: android.content.Intent?) = Unit

    override fun isHidden(uid: Int): Boolean = false

    override fun dispatchPermissionConfirmationResult(
        requestUid: Int, requestPid: Int, requestCode: Int, data: Bundle?
    ) {
        enforceControlCaller("dispatchPermissionConfirmationResult")
        val allow = data?.getBoolean(Keys.REQUEST_PERMISSION_REPLY_ALLOWED) == true
        val promptId = synchronized(lock) {
            prompts.snapshot(now()).firstOrNull { it.uid == requestUid }?.id
        } ?: return
        completePrompt(promptId, allow, ServicePolicy.DEFAULT_DURATION)
    }

    override fun getFlagsForUid(uid: Int, mask: Int): Int {
        enforceControlCaller("getFlagsForUid")
        return synchronized(lock) {
            val entry = grants.get(uid, now())
            val flags = when {
                entry == null -> 0
                entry.denied -> ServicePolicy.FLAG_DENIED
                else -> ServicePolicy.FLAG_ALLOWED
            }
            flags and mask
        }
    }

    override fun updateFlagsForUid(uid: Int, mask: Int, value: Int) {
        enforceControlCaller("updateFlagsForUid")
        if (mask and ServicePolicy.MASK_PERMISSION == 0) return
        when {
            value and ServicePolicy.FLAG_ALLOWED != 0 ->
                applyGrantChange(uid, null, ServicePolicy.GRANT_ALLOW, ServicePolicy.DEFAULT_DURATION)
            value and ServicePolicy.FLAG_DENIED != 0 ->
                applyGrantChange(uid, null, ServicePolicy.GRANT_DENY, 0L)
            else ->
                applyGrantChange(uid, null, ServicePolicy.GRANT_REVOKE, 0L)
        }
    }

    override fun attachApplication(application: IShizukuApplication?, args: Bundle?) {
        if (application == null || args == null) return
        val callerUid = Binder.getCallingUid()
        val callerPid = Binder.getCallingPid()
        val packageName = args.getString(Keys.ATTACH_APPLICATION_PACKAGE_NAME)
        val apiVersion = args.getInt(Keys.ATTACH_APPLICATION_API_VERSION, ServicePolicy.API_VERSION)

        if (!ServicePolicy.isAppUid(callerUid) || callerUid == managerUid || callerPid <= 0 ||
            packageName.isNullOrBlank() || !ServicePolicy.validPackageName(packageName) ||
            !application.asBinder().isBinderAlive) {
            throw SecurityException("Invalid client identity")
        }
        val facts = findSolePackage(callerUid, packageName)
            ?: throw SecurityException("Request package $packageName does not belong solely to uid $callerUid")

        val key = SessionKey(callerUid, callerPid)
        val toDetach: ClientSession?
        val session: ClientSession
        val replyBundle: Bundle
        synchronized(lock) {
            if (stopped.get()) throw SecurityException("Service is stopping")
            toDetach = sessions[key]
            session = ClientSession(key, application, facts.pkg, facts.label, apiVersion, facts.installTime)
            sessions[key] = session
            val recipient = IBinder.DeathRecipient { detachSession(key, session) }
            session.deathRecipient = recipient
            try {
                application.asBinder().linkToDeath(recipient, 0)
            } catch (_: RemoteException) {
                sessions.remove(key, session)
                throw SecurityException("Client binder died during attach")
            }
            replyBundle = buildBindingBundleLocked(session, facts)
        }

        if (toDetach != null) cleanupDetachedSession(toDetach)
        runCatching { application.bindApplication(replyBundle) }
            .onFailure { detachSession(key, session) }
    }

    private fun buildBindingBundleLocked(session: ClientSession, facts: PackageFacts): Bundle {
        val allowed = isSessionAllowedLocked(session)
        val denied = grants.get(facts.uid, now())?.denied == true
        return Bundle().apply {
            putInt(Keys.BIND_APPLICATION_SERVER_UID, serverUid)
            putInt(
                Keys.BIND_APPLICATION_SERVER_VERSION,
                if (session.apiVersion == -1) 12 else ServicePolicy.API_VERSION,
            )
            putInt(Keys.BIND_APPLICATION_SERVER_PATCH_VERSION, ServicePolicy.PATCH_VERSION)
            putString(Keys.BIND_APPLICATION_SERVER_SECONTEXT, ProcessRuntime.selinuxContext())
            putBoolean(Keys.BIND_APPLICATION_PERMISSION_GRANTED, allowed)
            putBoolean(Keys.BIND_APPLICATION_SHOULD_SHOW_REQUEST_PERMISSION_RATIONALE, denied)
        }
    }

    override fun checkSelfPermission(): Boolean {
        val uid = Binder.getCallingUid()
        val pid = Binder.getCallingPid()
        if (uid == serverUid || pid == serverPid) return true
        return synchronized(lock) {
            val session = sessions[SessionKey(uid, pid)]
            session != null && isSessionAllowedLocked(session)
        }
    }

    override fun requestPermission(requestCode: Int) {
        val uid = Binder.getCallingUid()
        val pid = Binder.getCallingPid()
        val session = requireSession()
        if (synchronized(lock) { isSessionAllowedLocked(session) }) {
            replyPermission(session, requestCode, true)
            return
        }
        val nowValue = now()
        val (expiredFirst, promptId) = synchronized(lock) {
            prompts.expire(nowValue) to prompts.add(session.key.uid, session.pkg, session.label, pid, requestCode, nowValue)
        }
        for (expired in expiredFirst) {
            for (requester in expired.requesters) {
                val other = synchronized(lock) { sessions[SessionKey(expired.uid, requester.pid)] }
                if (other != null) replyPermission(other, requester.requestCode, false)
            }
        }
        if (promptId < 0) replyPermission(session, requestCode, false)
    }

    override fun shouldShowRequestPermissionRationale(): Boolean {
        val session = findSession() ?: return false
        return synchronized(lock) {
            grants.get(session.key.uid, now())?.denied == true
        }
    }

    private fun replyPermission(session: ClientSession, requestCode: Int, allowed: Boolean) {
        mainHandler.post {
            if (session.closed || !session.app.asBinder().isBinderAlive) return@post
            runCatching {
                session.app.dispatchRequestPermissionResult(requestCode, Bundle().apply {
                    putBoolean(Keys.REQUEST_PERMISSION_REPLY_ALLOWED, allowed)
                })
            }.onFailure {
                Log.w(TAG, "Failed to deliver permission callback", it)
            }
        }
    }

    private fun pushBindingRefresh(uid: Int) {
        val targets: List<Pair<IShizukuApplication, Bundle>> = synchronized(lock) {
            val list = ArrayList<Pair<IShizukuApplication, Bundle>>()
            for (session in sessions.values) {
                if (session.key.uid != uid || session.closed) continue
                val facts = PackageFacts(session.pkg, session.label, uid, session.installTime, 0L)
                list.add(session.app to buildBindingBundleLocked(session, facts))
            }
            list
        }
        mainHandler.post {
            targets.forEach { (app, bundle) ->
                runCatching { app.bindApplication(bundle) }
            }
        }
    }

    // ---------------- Manager control channel ----------------

    private fun handleControl(code: Int, data: Parcel, reply: Parcel?) {
        when (code) {
            ServicePolicy.TX_STATE -> {
                val cursor = if (data.dataAvail() > 0) data.readString() else null
                val snapshot = synchronized(lock) {
                    val nowClean = now()
                    val grantsList = grants.snapshot(nowClean) { uid ->
                        sessions.values.count { it.key.uid == uid && !it.closed && isSessionAllowedLocked(it) }
                    }
                    val promptList = prompts.snapshot(nowClean)
                    val bundle = Bundle().apply {
                        putInt("uid", serverUid)
                        putInt("pid", serverPid)
                        putInt("managerVersion", BuildConfig.MANAGER_VERSION_CODE)
                        putLong("started", startedAt)
                        putString("mode", mode.wire)
                        putParcelableArrayList("grants", ArrayList(grantsList.map { it.toBundle() }))
                        putParcelableArrayList("prompts", ArrayList(promptList.map { it.toBundle() }))
                        events.pendingAfter(cursor)?.let { batch ->
                            putString("historyCursor", batch.cursor)
                            putStringArrayList("historyEvents", ArrayList(batch.rows.map { it.encode() }))
                        }
                    }
                    bundle
                }
                reply?.writeNoException()
                reply?.writeBundle(snapshot)
            }
            ServicePolicy.TX_RESPOND_PROMPT -> {
                val id = data.readInt()
                val allow = data.readInt() != 0
                val duration = data.readLong()
                val ok = completePrompt(id, allow, duration)
                reply?.writeNoException()
                reply?.writeInt(if (ok) 1 else 0)
            }
            ServicePolicy.TX_SET_GRANT -> {
                val uid = data.readInt()
                val action = data.readInt()
                val duration = data.readLong()
                val expectedPkg = data.readString()
                val ok = applyGrantChange(uid, expectedPkg, action, duration)
                reply?.writeNoException()
                reply?.writeInt(if (ok) 1 else 0)
            }
            ServicePolicy.TX_STOP -> {
                reply?.writeNoException()
                shutdownAsync()
            }
            ServicePolicy.TX_PUSH_BINDER -> {
                pushExecutor.execute { pushBinderToAllClients(force = true) }
                reply?.writeNoException()
            }
            else -> throw IllegalArgumentException("Unknown control transaction $code")
        }
    }

    private fun GrantView.toBundle() = Bundle().apply {
        putInt("uid", uid)
        putString("pkg", pkg)
        putString("label", label)
        putInt("denied", if (denied) 1 else 0)
        putLong("deadline", deadline ?: 0L)
        putInt("attached", attachedCount)
        putLong("lastActiveAt", lastActiveAt)
    }

    private fun PromptView.toBundle() = Bundle().apply {
        putInt("id", id)
        putInt("uid", uid)
        putString("pkg", pkg)
        putString("label", label)
        putLong("deadline", deadline)
    }

    private fun completePrompt(id: Int, allow: Boolean, durationMs: Long): Boolean {
        if (!ServicePolicy.validDuration(durationMs)) return false
        val prompt = synchronized(lock) { prompts.take(id, now()) } ?: return false
        var granted = false
        if (allow) {
            val facts = findSolePackage(prompt.uid, prompt.pkg)
            if (facts != null) {
                synchronized(lock) {
                    if (!stopped.get()) {
                        grants.allow(facts.uid, facts.pkg, facts.label, now(), durationMs, facts.installTime)
                        granted = true
                    }
                }
                if (granted) {
                    pushExecutor.execute { pushBinderToPackage(facts.pkg, force = true) }
                }
            }
        }
        val effective = granted && allow
        if (!effective) synchronized(lock) {
            events.record(if (allow) AccessAction.NOT_GRANTED else AccessAction.DECLINED, prompt.pkg)
        }
        for (requester in prompt.requesters) {
            val session = synchronized(lock) { sessions[SessionKey(prompt.uid, requester.pid)] }
            if (session != null) replyPermission(session, requester.requestCode, effective)
        }
        pushBindingRefresh(prompt.uid)
        return true
    }

    private fun applyGrantChange(uid: Int, expectedPkg: String?, action: Int, durationMs: Long): Boolean {
        if (!ServicePolicy.isAppUid(uid) || uid == managerUid) return false
        if (action !in ServicePolicy.GRANT_ALLOW..ServicePolicy.GRANT_REVOKE) return false
        if (action == ServicePolicy.GRANT_ALLOW && !ServicePolicy.validDuration(durationMs)) return false

        if (action == ServicePolicy.GRANT_REVOKE) {
            revokeUid(uid)
            return true
        }

        val facts = findSolePackage(uid, expectedPkg) ?: return false
        val cancelled: PromptBook.Prompt?
        synchronized(lock) {
            if (stopped.get()) return false
            if (action == ServicePolicy.GRANT_ALLOW) {
                grants.allow(facts.uid, facts.pkg, facts.label, now(), durationMs, facts.installTime)
            } else {
                grants.deny(facts.uid, facts.pkg, facts.label, now(), facts.installTime)
            }
            cancelled = prompts.cancelForUid(uid)
        }

        if (cancelled != null) {
            for (requester in cancelled.requesters) {
                val session = synchronized(lock) { sessions[SessionKey(uid, requester.pid)] }
                if (session != null) {
                    replyPermission(session, requester.requestCode, action == ServicePolicy.GRANT_ALLOW)
                }
            }
        }
        pushBindingRefresh(uid)
        if (action == ServicePolicy.GRANT_ALLOW) {
            pushExecutor.execute { pushBinderToPackage(facts.pkg, force = true) }
        } else {
            cleanupClientResources(uid)
        }
        return true
    }

    private fun revokeUid(uid: Int, invalidated: Boolean = false) {
        val cancelled = synchronized(lock) {
            grants.revoke(uid, invalidated)
            prompts.cancelForUid(uid)
        }
        if (cancelled != null) {
            for (requester in cancelled.requesters) {
                val session = synchronized(lock) { sessions[SessionKey(uid, requester.pid)] }
                if (session != null) replyPermission(session, requester.requestCode, false)
            }
        }
        pushBindingRefresh(uid)
        cleanupClientResources(uid)
    }

    private fun cleanupClientResources(uid: Int) {
        val toStop: List<RemoteProcessHolder> = synchronized(lock) {
            val list = ArrayList<RemoteProcessHolder>()
            for (session in sessions.values) {
                if (session.key.uid == uid) {
                    list.addAll(session.processes)
                    session.processes.clear()
                }
            }
            list
        }
        toStop.forEach { runCatching { it.destroyQuietly() } }
        val pkg = findSolePackage(uid, null)?.pkg
        val packages = if (pkg != null) listOf(pkg) else {
            context.packageManager.getPackagesForUid(uid)?.toList().orEmpty()
        }
        packages.forEach { users.removeForPackage(it) }
    }

    private fun sweepOnce() {
        val nowValue = now()
        val (expiredUids, expiredPrompts) = synchronized(lock) {
            val expiredG = grants.expire(nowValue)
            val expiredP = prompts.expire(nowValue)
            expiredG to expiredP
        }
        for (uid in expiredUids) {
            val cancelled = synchronized(lock) { prompts.cancelForUid(uid) }
            if (cancelled != null) {
                for (requester in cancelled.requesters) {
                    val session = synchronized(lock) { sessions[SessionKey(uid, requester.pid)] }
                    if (session != null) replyPermission(session, requester.requestCode, false)
                }
            }
            pushBindingRefresh(uid)
            cleanupClientResources(uid)
        }
        for (prompt in expiredPrompts) {
            for (requester in prompt.requesters) {
                val session = synchronized(lock) { sessions[SessionKey(prompt.uid, requester.pid)] }
                if (session != null) replyPermission(session, requester.requestCode, false)
            }
        }
    }

    private fun findSolePackage(uid: Int, expectedPkg: String?): PackageFacts? {
        if (!ServicePolicy.isAppUid(uid) || uid == managerUid) return null
        val packages = context.packageManager.getPackagesForUid(uid) ?: return null
        if (packages.size != 1) return null
        val pkg = packages[0]
        if (expectedPkg != null && pkg != expectedPkg || !ServicePolicy.validPackageName(pkg)) return null
        return try {
            val info = context.packageManager.getPackageInfo(pkg, 0)
            val appInfo = info.applicationInfo ?: return null
            if (appInfo.uid != uid) return null
            val label = try {
                context.packageManager.getApplicationLabel(appInfo).toString()
                    .lineSequence().firstOrNull().orEmpty()
                    .filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }
                    .trim().take(64)
            } catch (_: Exception) {
                ""
            }.ifBlank { pkg }
            PackageFacts(pkg, label, uid, info.firstInstallTime, info.lastUpdateTime)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    private fun detachSession(key: SessionKey, expected: ClientSession) {
        val removed = synchronized(lock) {
            if (sessions[key] === expected) sessions.remove(key) else null
        } ?: return
        cleanupDetachedSession(removed)
    }

    private fun cleanupDetachedSession(session: ClientSession) {
        if (session.closed) return
        session.closed = true
        session.deathRecipient?.let { recipient ->
            runCatching { session.app.asBinder().unlinkToDeath(recipient, 0) }
        }
        session.deathRecipient = null
        val holders = synchronized(lock) {
            val list = session.processes.toList()
            session.processes.clear()
            list
        }
        holders.forEach { runCatching { it.destroyQuietly() } }
    }

    // ---------------- Binder delivery to Shizuku client providers ----------------

    private fun pushBinderToAllClients(force: Boolean) {
        val clients = installedShizukuClients()
        for ((pkg, _) in clients) {
            try {
                pushBinderToPackage(pkg, force)
            } catch (t: Throwable) {
                Log.w(TAG, "Failed to deliver binder to $pkg", t)
            }
        }
    }

    private fun installedShizukuClients(): Map<String, Int> {
        val result = LinkedHashMap<String, Int>()
        val pm = context.packageManager
        val packages = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(
                    (PackageManager.GET_PERMISSIONS or PackageManager.GET_META_DATA).toLong()
                ))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledPackages(PackageManager.GET_PERMISSIONS or PackageManager.GET_META_DATA)
            }
        }.getOrDefault(emptyList())

        for (pi in packages) {
            val appInfo = pi.applicationInfo ?: continue
            val uid = appInfo.uid
            if (!ServicePolicy.isAppUid(uid) || uid == managerUid || !appInfo.enabled) continue
            val pkg = pi.packageName
            if (!ServicePolicy.validPackageName(pkg)) continue
            val hasPermission = pi.requestedPermissions?.contains(ServicePolicy.API_PERMISSION) == true
            val hasMeta = appInfo.metaData?.getBoolean(ServicePolicy.V3_META, false) == true
            if (hasPermission || hasMeta) {
                val owners = pm.getPackagesForUid(uid)
                if (owners != null && owners.size == 1) result[pkg] = uid
            }
        }
        return result
    }

    private fun pushBinderToPackage(pkg: String, force: Boolean) {
        if (stopped.get()) return
        val nowValue = System.currentTimeMillis()
        val previous = lastPushAt[pkg] ?: 0L
        if (!force && nowValue - previous < PUSH_INTERVAL_MS) return
        lastPushAt[pkg] = nowValue

        val pm = context.packageManager
        val authority = "$pkg.shizuku"
        val providerInfo = runCatching { pm.resolveContentProvider(authority, 0) }.getOrNull() ?: return
        if (!providerInfo.exported || providerInfo.packageName != pkg ||
            providerInfo.applicationInfo == null || providerInfo.applicationInfo.uid !in 10000..19999) return

        val extras = Bundle().apply {
            putParcelable(ServicePolicy.EXTRA_BINDER, BinderContainer(asBinder()))
        }
        ProviderLink(authority, 0).use { link ->
            link.call("sendBinder", null, extras)
        }
        Log.d(TAG, "Binder sent to $pkg")
    }

    private fun scanProcessesAndNotify() {
        val am = activityManager ?: return
        val running = runCatching { am.runningAppProcesses }.getOrNull() ?: return
        val alivePairs = HashSet<String>()
        val clientsByUid = HashMap<Int, MutableSet<String>>()
        for ((pkg, uid) in installedShizukuClients()) {
            clientsByUid.getOrPut(uid) { HashSet() }.add(pkg)
        }

        var managerRunningPid = -1
        for (proc in running) {
            if (proc.uid == managerUid) {
                if (managerRunningPid < 0) managerRunningPid = proc.pid
            }
            val pkgs = clientsByUid[proc.uid] ?: continue
            val name = proc.processName ?: continue
            for (pkg in pkgs) {
                if (name == pkg || name.startsWith("$pkg:")) {
                    alivePairs.add("$pkg:${proc.pid}")
                    val known = pushedPids.getOrPut(pkg) { HashSet() }
                    if (proc.pid !in known) {
                        pushBinderToPackage(pkg, force = false)
                        known.add(proc.pid)
                    }
                }
            }
        }
        val iterator = pushedPids.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val pkg = entry.key
            entry.value.removeAll { pid -> "$pkg:$pid" !in alivePairs }
            if (entry.value.isEmpty()) iterator.remove()
        }

        if (managerRunningPid > 0 && managerRunningPid != notifiedManagerPid) {
            notifyManagerBinder(force = true)
            notifiedManagerPid = managerRunningPid
        }
    }

    private fun checkManagerAlive() {
        if (stopped.get()) return
        val alive = runCatching {
            val info = context.packageManager.getApplicationInfo(ServicePolicy.MANAGER_PACKAGE, 0)
            info.sourceDir == managerApk && File(managerApk).isFile
        }.getOrDefault(false)
        if (!alive) {
            Log.i(TAG, "Manager package removed or replaced; stopping service")
            shutdownAsync()
        }
    }

    private fun checkGrantPackages() {
        val snapshot = synchronized(lock) { grants.snapshot(now()) { 0 } }
        for (view in snapshot) {
            val facts = findSolePackage(view.uid, view.pkg)
            if (facts == null) {
                revokeUid(view.uid, invalidated = true)
                continue
            }
            val entry = synchronized(lock) { grants.get(view.uid, now()) }
            if (entry != null && entry.installTime != facts.installTime) revokeUid(view.uid, invalidated = true)
        }
    }

    fun shutdownAsync() {
        if (!stopped.compareAndSet(false, true)) return
        mainHandler.removeCallbacks(sweeper)
        runCatching { watcher?.stop() }
        mainHandler.postDelayed({
            runCatching { users.destroyAll() }
            val holders = synchronized(lock) {
                val list = sessions.values.flatMap { it.processes }.distinct()
                sessions.values.forEach { it.closed = true }
                sessions.clear()
                list
            }
            holders.forEach { runCatching { it.destroyQuietly() } }
            pushExecutor.shutdownNow()
            runCatching {
                ProviderLink(ServicePolicy.BRIDGE_AUTHORITY, 0).use { link ->
                    link.call("serviceOffline", null, Bundle().apply {
                        putBinder("binder", asBinder())
                    })
                }
            }
            mainHandler.postDelayed({ exitProcess(0) }, 100L)
        }, 120L)
    }

    companion object {
        private const val TAG = "KitsuneService"
        private const val PUSH_INTERVAL_MS = 15_000L
        private const val UID_EVENT_DEBOUNCE_MS = 2_000L
        private const val CLIENTS_CACHE_MS = 15_000L
        private const val KEY_PID = "kitsune.pid"
    }
}
