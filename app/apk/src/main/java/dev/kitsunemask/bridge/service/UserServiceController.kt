package dev.kitsunemask.bridge.service

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.RemoteCallbackList
import android.system.Os
import android.util.Log
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import moe.shizuku.server.IShizukuServiceConnection
import rikka.shizuku.ShizukuApiConstants as Keys

/**
 * Shizuku v13 UserService lifecycle in the privileged server process. Each user
 * service runs in its own app_process with the server's UID (2000 or 0), loads
 * only its owner's installed APK classes and exits if the server binder dies.
 */
@SuppressLint("NewApi", "LogNotTimber")
internal class UserServiceController(
    private val context: Context,
    private val managerApk: String,
    private val mainHandler: Handler,
) {
    private val lock = Any()
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "KitsuneUserServiceStarter").apply { isDaemon = true }
    }
    private val records = LinkedHashMap<String, Record>()
    private val tokens = HashMap<String, Record>()
    private val pm: PackageManager get() = context.packageManager

    private inner class Record(
        val key: String,
        val pkg: String,
        val className: String,
        val versionCode: Int,
        var daemon: Boolean,
        val token: String,
        val niceName: String,
        val lastUpdateTime: Long,
    ) {
        var service: IBinder? = null
        var servicePid: Int = -1
        var starting: Boolean = false
        var removed: Boolean = false
        var timeout: Runnable? = null
        var deathRecipient: IBinder.DeathRecipient? = null

        val callbacks = object : RemoteCallbackList<IShizukuServiceConnection>() {
            override fun onCallbackDied(callback: IShizukuServiceConnection) {
                val actions = synchronized(lock) {
                    if (!this@Record.daemon && getRegisteredCallbackCount() == 0) {
                        removeRecordLocked(this@Record)
                    } else {
                        emptyList()
                    }
                }
                runActions(actions)
            }
        }
    }

    private fun removeRecordLocked(record: Record): List<() -> Unit> {
        if (record.removed) return emptyList()
        record.removed = true
        records.remove(record.key)
        if (tokens[record.token] === record) tokens.remove(record.token)
        record.timeout?.let { mainHandler.removeCallbacks(it) }
        record.timeout = null
        val recipient = record.deathRecipient
        record.deathRecipient = null
        val bound = record.service
        val pid = record.servicePid
        record.service = null
        record.servicePid = -1
        val niceName = record.niceName
        return listOf {
            if (bound != null) {
                if (recipient != null) runCatching { bound.unlinkToDeath(recipient, 0) }
                if (bound.pingBinder()) {
                    val data = Parcel.obtain()
                    val reply = Parcel.obtain()
                    try {
                        data.writeInterfaceToken(bound.interfaceDescriptor.orEmpty())
                        bound.transact(ServicePolicy.USER_SERVICE_DESTROY, data, reply, IBinder.FLAG_ONEWAY)
                    } catch (_: Throwable) {
                    } finally {
                        data.recycle()
                        reply.recycle()
                    }
                }
            }
            val count = runCatching { record.callbacks.beginBroadcast() }.getOrDefault(0)
            for (i in 0 until count) {
                runCatching { record.callbacks.getBroadcastItem(i).died() }
            }
            runCatching { record.callbacks.finishBroadcast() }
            runCatching { record.callbacks.kill() }
            if (pid > 0) killOwnedProcessLater(pid, niceName)
        }
    }

    private fun runActions(actions: List<() -> Unit>) {
        actions.forEach { action -> runCatching { action() } }
    }

    @Suppress("DEPRECATION")
    private fun componentOf(options: Bundle?): ComponentName? {
        options ?: return null
        return if (Build.VERSION.SDK_INT >= 33) {
            options.getParcelable(Keys.USER_SERVICE_ARG_COMPONENT, ComponentName::class.java)
        } else {
            options.getParcelable(Keys.USER_SERVICE_ARG_COMPONENT)
        }
    }

    private fun requireOwnedPackage(component: ComponentName?, callingUid: Int): Pair<String, String> {
        require(ServicePolicy.isAppUid(callingUid)) { "Only app UIDs may create user services" }
        val pkg = component?.packageName
        val cls = component?.className
        require(!pkg.isNullOrBlank() && ServicePolicy.validPackageName(pkg) &&
            !cls.isNullOrBlank() && ServicePolicy.validClassName(cls)) { "Invalid user service component" }
        val packages = pm.getPackagesForUid(callingUid)
        require(packages?.contains(pkg) == true) { "Component package does not belong to caller" }
        return pkg to cls
    }

    fun add(
        conn: IShizukuServiceConnection?,
        options: Bundle?,
        callingUid: Int,
        apiVersion: Int,
    ): Int {
        requireNotNull(conn) { "connection is null" }
        requireNotNull(options) { "options is null" }
        val (pkg, cls) = requireOwnedPackage(componentOf(options), callingUid)
        val info = try {
            pm.getPackageInfo(pkg, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            throw SecurityException("Client package unavailable")
        }
        val sourceDir = info.applicationInfo?.sourceDir
        require(sourceDir != null && ServicePolicy.validApkPath(sourceDir) && File(sourceDir).isFile) {
            "Invalid client APK path"
        }

        val versionCode = options.getInt(Keys.USER_SERVICE_ARG_VERSION_CODE, 1)
        val tag = options.getString(Keys.USER_SERVICE_ARG_TAG)
        if (tag != null) require(tag.length <= 128 && tag.none { it.code < 32 || it.code == 127 })
        val processName = options.getString(Keys.USER_SERVICE_ARG_PROCESS_NAME)
        val noCreate = options.getBoolean(Keys.USER_SERVICE_ARG_NO_CREATE, false)
        val daemon = options.getBoolean(Keys.USER_SERVICE_ARG_DAEMON, true)
        val use32Bits = options.getBoolean(Keys.USER_SERVICE_ARG_USE_32_BIT_APP_PROCESS, false)
        val niceName = ServicePolicy.userServiceProcessName(pkg, processName)
        val key = "$pkg:" + (tag ?: cls)

        val actions = ArrayList<() -> Unit>()
        var result = 0
        var startNow: Pair<Record, UserServiceSpec>? = null

        synchronized(lock) {
            var record = records[key]
            if (record != null && (record.lastUpdateTime != info.lastUpdateTime ||
                    (!record.starting && (record.service == null || !record.service!!.pingBinder())))) {
                actions.addAll(removeRecordLocked(record))
                record = null
            }

            if (noCreate) {
                if (record != null && record.service != null && record.service!!.pingBinder()) {
                    record.callbacks.register(conn)
                    val binder = record.service!!
                    actions.add { runCatching { conn.connected(binder) } }
                    result = if (apiVersion >= ServicePolicy.API_VERSION) record.versionCode else 0
                } else {
                    result = if (apiVersion >= ServicePolicy.API_VERSION) -1 else 1
                }
            } else {
                if (record == null) {
                    val created = Record(
                        key, pkg, cls, versionCode, daemon,
                        UUID.randomUUID().toString(), niceName, info.lastUpdateTime,
                    )
                    records[key] = created
                    tokens[created.token] = created
                    record = created
                    startNow = created to UserServiceSpec(created.token, pkg, cls, callingUid / 100000)
                } else {
                    record.daemon = daemon
                }

                val current = record
                current.callbacks.register(conn)
                val liveBinder = current.service
                if (liveBinder != null && liveBinder.pingBinder()) {
                    actions.add { runCatching { conn.connected(liveBinder) } }
                } else if (!current.starting) {
                    current.starting = true
                    val timeout = Runnable {
                        val timeoutActions = synchronized(lock) {
                            if (current.starting && current.service == null) removeRecordLocked(current) else emptyList()
                        }
                        runActions(timeoutActions)
                    }
                    current.timeout = timeout
                    mainHandler.postDelayed(timeout, START_TIMEOUT_MS)
                    val spec = startNow?.second ?: UserServiceSpec(current.token, pkg, cls, callingUid / 100000)
                    enqueueStart(current, spec, use32Bits)
                    startNow = null
                }
            }
        }

        runActions(actions)
        return result
    }

    private fun enqueueStart(record: Record, spec: UserServiceSpec, use32Bits: Boolean) {
        executor.execute {
            val appProcess = if (use32Bits && File("/system/bin/app_process32").exists()) {
                "/system/bin/app_process32"
            } else {
                "/system/bin/app_process"
            }
            try {
                val cmd = ServicePolicy.userServiceCommand(managerApk, appProcess, record.niceName, spec)
                val process = Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd), null, null)
                process.outputStream.close()
                val code = process.waitFor()
                process.inputStream.close()
                process.errorStream.close()
                if (code != 0) {
                    Log.w(TAG, "User service launcher exited with $code for ${record.pkg}")
                    val actions = synchronized(lock) {
                        if (!record.removed) removeRecordLocked(record) else emptyList()
                    }
                    runActions(actions)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "User service start failed for ${record.pkg}", t)
                val actions = synchronized(lock) {
                    if (!record.removed) removeRecordLocked(record) else emptyList()
                }
                runActions(actions)
            }
        }
    }

    /** Only once per token while the record has no live service binder. */
    fun attach(binder: IBinder?, token: String?, servicePid: Int): Boolean {
        if (binder == null || token == null || !ServicePolicy.validToken(token)) return false
        var attachedRecord: Record? = null
        val attached = synchronized(lock) {
            val record = tokens[token]
            if (record != null && !record.removed) {
                val existing = record.service
                if (existing == null || !existing.pingBinder()) {
                    record.service = binder
                    record.starting = false
                    record.servicePid = if (servicePid > 0) servicePid else -1
                    record.timeout?.let { mainHandler.removeCallbacks(it) }
                    record.timeout = null
                    attachedRecord = record
                    true
                } else {
                    false
                }
            } else {
                false
            }
        }
        if (!attached) return false

        val record = attachedRecord!!
        val recipient = IBinder.DeathRecipient {
            val actions = synchronized(lock) { removeRecordLocked(record) }
            runActions(actions)
        }
        val linked = runCatching {
            record.deathRecipient = recipient
            binder.linkToDeath(recipient, 0)
            true
        }.getOrDefault(false)

        if (!linked) {
            val actions = synchronized(lock) {
                if (record.service === binder) removeRecordLocked(record) else emptyList()
            }
            runActions(actions)
            return false
        }

        val count = runCatching { record.callbacks.beginBroadcast() }.getOrDefault(0)
        for (i in 0 until count) {
            runCatching { record.callbacks.getBroadcastItem(i).connected(binder) }
        }
        runCatching { record.callbacks.finishBroadcast() }
        return true
    }

    fun remove(conn: IShizukuServiceConnection?, options: Bundle?, callingUid: Int): Int {
        val (pkg, cls) = requireOwnedPackage(componentOf(options), callingUid)
        val tag = options?.getString(Keys.USER_SERVICE_ARG_TAG)
        val key = "$pkg:" + (tag ?: cls)
        val remove = if (options?.containsKey(Keys.USER_SERVICE_ARG_REMOVE) == true) {
            options.getBoolean(Keys.USER_SERVICE_ARG_REMOVE)
        } else {
            true
        }

        val actions = ArrayList<() -> Unit>()
        val result = synchronized(lock) {
            val record = records[key]
            if (record == null) {
                1
            } else {
                if (remove) {
                    actions.addAll(removeRecordLocked(record))
                } else if (conn != null) {
                    record.callbacks.unregister(conn)
                    if (!record.daemon && record.callbacks.registeredCallbackCount == 0) {
                        actions.addAll(removeRecordLocked(record))
                    }
                }
                0
            }
        }
        runActions(actions)
        return result
    }

    fun removeForPackage(pkg: String) {
        val actions = ArrayList<() -> Unit>()
        synchronized(lock) {
            val matching = records.values.filter { it.pkg == pkg }
            matching.forEach { actions.addAll(removeRecordLocked(it)) }
        }
        runActions(actions)
    }

    fun sweep() {
        val stale = ArrayList<Record>()
        val snapshot = synchronized(lock) { records.values.toList() }
        for (record in snapshot) {
            if (record.removed) continue
            try {
                val info = pm.getPackageInfo(record.pkg, 0)
                if (info.lastUpdateTime != record.lastUpdateTime) stale.add(record)
            } catch (_: PackageManager.NameNotFoundException) {
                stale.add(record)
            }
        }
        val actions = ArrayList<() -> Unit>()
        synchronized(lock) {
            stale.forEach { actions.addAll(removeRecordLocked(it)) }
        }
        runActions(actions)
    }

    fun destroyAll() {
        val actions = ArrayList<() -> Unit>()
        synchronized(lock) {
            records.values.toList().forEach { actions.addAll(removeRecordLocked(it)) }
        }
        runActions(actions)
    }

    private fun killOwnedProcessLater(pid: Int, niceName: String) {
        if (pid <= 0 || pid == Process.myPid()) return
        Thread({
            try {
                Thread.sleep(DESTROY_GRACE_MS)
                val procDir = File("/proc/$pid")
                if (!procDir.isDirectory) return@Thread
                val stat = runCatching { Os.stat(procDir.absolutePath) }.getOrNull() ?: return@Thread
                if (stat.st_uid != Process.myUid()) return@Thread
                val cmdline = runCatching {
                    File(procDir, "cmdline").inputStream().use { input ->
                        val buffer = ByteArray(256)
                        val count = input.read(buffer)
                        if (count <= 0) "" else String(buffer, 0, count, Charsets.UTF_8)
                    }
                }.getOrDefault("")
                if (cmdline.contains(niceName)) {
                    runCatching { Process.killProcess(pid) }
                }
            } catch (_: Throwable) {
            }
        }, "KitsuneUserServiceCleanup").apply { isDaemon = true; start() }
    }

    companion object {
        private const val TAG = "KitsuneService"
        private const val START_TIMEOUT_MS = 30_000L
        private const val DESTROY_GRACE_MS = 2_500L
    }
}
