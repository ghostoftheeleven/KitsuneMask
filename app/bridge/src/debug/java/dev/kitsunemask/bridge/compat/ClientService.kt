package dev.kitsunemask.bridge.compat

import android.annotation.SuppressLint
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import moe.shizuku.server.IShizukuApplication
import moe.shizuku.server.IShizukuService
import moe.shizuku.server.IShizukuServiceConnection
import rikka.shizuku.ShizukuApiConstants as Keys

/** Debug only. Explicit binding by a test client signed with the same key. */
class ClientService : Service() {
    internal companion object {
        private val mutablePrompts = MutableStateFlow<List<Consent>>(emptyList())
        val prompts = mutablePrompts.asStateFlow()
        private var bound: Endpoint? = null // accessed only on the main thread

        fun respond(prompt: Consent, allow: Boolean, visibleSince: Long = -1L) {
            val approved = allow && prompt.canConfirm(SystemClock.elapsedRealtime(), visibleSince)
            bound?.resolve(prompt, approved)
        }
    }

    override fun onBind(intent: Intent): IBinder? {
        if (intent.action != null || intent.data != null || intent.categories != null ||
            intent.type != null || intent.identifierOrNull() != null) return null
        return bound ?: Endpoint().also { bound = it }
    }

    private fun Intent.identifierOrNull() =
        if (android.os.Build.VERSION.SDK_INT >= 29) identifier else null

    private fun disconnect() {
        bound?.close()
        bound = null
    }

    override fun onUnbind(intent: Intent): Boolean {
        disconnect()
        return false
    }

    override fun onDestroy() {
        disconnect()
        super.onDestroy()
    }

    private data class Caller(val uid: Int, val pid: Int)

    private data class Installation(
        val name: String, val uid: Int, val installed: Long, val updated: Long,
    )

    private fun installation(name: String, uid: Int): Installation? {
        val pm = packageManager
        if (pm.getPackagesForUid(uid)?.singleOrNull() != name ||
            pm.checkSignatures(Process.myUid(), uid) != PackageManager.SIGNATURE_MATCH) return null
        return try {
            val info = pm.getPackageInfo(name, 0)
            if (info.applicationInfo?.uid != uid || info.sharedUserId != null) return null
            Installation(name, uid, info.firstInstallTime, info.lastUpdateTime)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    // Use the official v13 AIDL and wire constants. Only the permission contract is supported.
    @SuppressLint("RestrictedApi")
    private inner class Endpoint : IShizukuService.Stub() {
        private val main = Handler(Looper.getMainLooper())
        private val clients = mutableMapOf<Caller, Client>()
        private var closed = false

        private inner class Client(
            val caller: Caller,
            val app: IShizukuApplication,
            val access: Access,
            val owner: Installation,
        ) : IBinder.DeathRecipient {
            override fun binderDied() = detach(this)

            fun connected() = app.asBinder().isBinderAlive && installation(owner.name, caller.uid) == owner

            fun send(block: IShizukuApplication.() -> Unit) {
                // Never invoke a remote callback while holding the session lock.
                main.post {
                    if (synchronized(this@Endpoint) { clients[caller] !== this }) return@post
                    try {
                        app.block()
                    } catch (_: RemoteException) {
                        detach(this)
                    }
                }
            }

            fun reply(code: Int, granted: Boolean) = send {
                dispatchRequestPermissionResult(code, Bundle().apply {
                    putBoolean(Keys.REQUEST_PERMISSION_REPLY_ALLOWED, granted)
                })
            }
        }

        private fun identity() = Caller(Binder.getCallingUid(), Binder.getCallingPid())

        private fun current(): Client = clients[identity()]
            ?: throw SecurityException("No attached client")

        private fun publish() {
            mutablePrompts.value = clients.values.mapNotNull { it.access.current }
        }

        @Synchronized
        private fun detach(client: Client) {
            if (clients[client.caller] !== client) return
            clients.remove(client.caller)
            client.app.asBinder().unlinkToDeath(client, 0)
            publish()
        }

        @Synchronized
        fun close() {
            closed = true
            clients.values.toList().forEach(::detach)
            main.removeCallbacksAndMessages(null)
        }

        private fun binding() = Bundle().apply {
            putInt(Keys.BIND_APPLICATION_SERVER_UID, Process.myUid())
            putInt(Keys.BIND_APPLICATION_SERVER_VERSION, version)
            putInt(Keys.BIND_APPLICATION_SERVER_PATCH_VERSION, 0)
            putBoolean(Keys.BIND_APPLICATION_PERMISSION_GRANTED, false)
            putBoolean(Keys.BIND_APPLICATION_SHOULD_SHOW_REQUEST_PERMISSION_RATIONALE, false)
        }

        override fun attachApplication(application: IShizukuApplication?, args: Bundle?) {
            val caller = identity()
            val name = args?.getString(Keys.ATTACH_APPLICATION_PACKAGE_NAME)
            if (name.isNullOrBlank() || application == null || caller.pid <= 0 ||
                args.getInt(Keys.ATTACH_APPLICATION_API_VERSION) != version
            ) throw SecurityException("Invalid client identity or API version")
            val owner = installation(name, caller.uid) ?: throw SecurityException("Ambiguous client")
            val label = try {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(name, 0))
                    .toString().lineSequence().first().filterNot { it.isISOControl() ||
                        it.category == CharCategory.FORMAT }.trim().take(64).ifBlank { name }
            } catch (_: PackageManager.NameNotFoundException) {
                throw SecurityException("Client unavailable")
            }

            synchronized(this) {
                if (closed) throw SecurityException("Connection closed")
                clients[caller]?.let(::detach)
                val client = Client(caller, application, Access(name, caller.uid, label), owner)
                application.asBinder().linkToDeath(client, 0)
                clients[caller] = client
                client.send { bindApplication(binding()) }
            }
        }

        private fun schedule(prompt: Consent) {
            main.postDelayed({ resolve(prompt, false) }, prompt.lifetime)
        }

        @Synchronized
        fun resolve(prompt: Consent, allow: Boolean) {
            val client = clients.values.firstOrNull { it.access.current === prompt } ?: return
            if (prompt.granted) {
                client.access.revoke(prompt)
                // The SDK caches successful checks. Refresh the binding on revocation.
                client.send { bindApplication(binding()) }
            } else {
                val granted = client.access.decide(prompt, allow && client.connected(), SystemClock.elapsedRealtime())
                client.access.current?.let(::schedule)
                client.reply(prompt.requestCode, granted)
            }
            publish()
        }

        @Synchronized
        override fun requestPermission(requestCode: Int) {
            val client = current()
            val now = SystemClock.elapsedRealtime()
            client.access.current?.takeUnless { it.active(now) }?.let { resolve(it, false) }
            val prompt = client.access.request(requestCode, now)
            if (prompt == null) {
                client.reply(requestCode, client.access.allowed(now))
            } else {
                schedule(prompt)
                publish()
            }
        }

        @Synchronized
        override fun checkSelfPermission(): Boolean {
            val client = current()
            return client.access.allowed(SystemClock.elapsedRealtime()) && client.connected()
        }

        override fun checkPermission(permission: String?): Int {
            if (!checkSelfPermission() || permission.isNullOrBlank()) return PackageManager.PERMISSION_DENIED
            return this@ClientService.checkSelfPermission(permission)
        }

        override fun getUid() = Process.myUid()
        override fun getVersion() = 13
        override fun shouldShowRequestPermissionRationale() = false

        private fun unsupported(): Nothing = throw SecurityException("Unsupported by Kitsune permission service")

        override fun getSELinuxContext(): String = unsupported()
        override fun getSystemProperty(name: String?, defaultValue: String?): String = unsupported()
        override fun setSystemProperty(name: String?, value: String?) = unsupported()
        override fun newProcess(cmd: Array<out String>?, env: Array<out String>?, dir: String?) = unsupported()
        override fun addUserService(conn: IShizukuServiceConnection?, args: Bundle?): Int = unsupported()
        override fun removeUserService(conn: IShizukuServiceConnection?, args: Bundle?): Int = unsupported()
        override fun attachUserService(binder: IBinder?, options: Bundle?) = unsupported()
        override fun exit() = unsupported()
        override fun dispatchPackageChanged(intent: Intent?) = unsupported()
        override fun isHidden(uid: Int): Boolean = unsupported()
        override fun dispatchPermissionConfirmationResult(uid: Int, pid: Int, code: Int, data: Bundle?) = unsupported()
        override fun getFlagsForUid(uid: Int, mask: Int): Int = unsupported()
        override fun updateFlagsForUid(uid: Int, mask: Int, value: Int) = unsupported()
    }
}
