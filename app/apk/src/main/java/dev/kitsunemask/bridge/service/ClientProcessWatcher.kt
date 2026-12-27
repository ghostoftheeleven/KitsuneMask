package dev.kitsunemask.bridge.service

import android.annotation.SuppressLint
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy

/**
 * Equivalent of Shizuku's BinderSender triggers: registers system UID/process
 * observers on IActivityManager from the privileged app_process so binder is
 * pushed at the moment a client UID/process becomes active, before Activity
 * onResume checks Shizuku.pingBinder(). Works on API 24+ (process observer).
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
internal class ClientProcessWatcher(
    private val onUidActive: (uid: Int) -> Unit,
    private val onUidInactive: (uid: Int) -> Unit,
) {
    private var am: Any? = null
    private var iamClass: Class<*>? = null
    private var uidProxy: Any? = null
    private var procProxy: Any? = null

    private inner class CallbackBinder(descriptor: String, private val kind: String) : Binder() {
        init { attachInterface(null, descriptor) }

        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            try {
                data.enforceInterface(interfaceDescriptor.orEmpty())
                if (kind == "uid") handleUidCallback(code, data) else handleProcCallback(code, data)
                reply?.writeNoException()
                return true
            } catch (_: Throwable) {
                runCatching { reply?.writeNoException() }
                return true
            }
        }
    }

    private fun handleUidCallback(code: Int, data: Parcel) {
        when (code) {
            UID_GONE -> onUidInactive(data.readInt())
            UID_ACTIVE -> onUidActive(data.readInt())
            UID_CACHED -> {
                val uid = data.readInt()
                val cached = if (data.dataAvail() >= 4) data.readInt() else 0
                if (cached == 0) onUidActive(uid) else Unit
            }
            UID_IDLE, UID_STATE -> Unit
            else -> Unit
        }
    }

    private fun handleProcCallback(code: Int, data: Parcel) {
        when (code) {
            PROC_FG_ACTIVITIES -> {
                val pid = data.readInt()
                val uid = data.readInt()
                val foreground = if (data.dataAvail() >= 4) data.readInt() else 1
                if (foreground != 0 && pid > 0) onUidActive(uid)
            }
            PROC_DIED -> {
                data.readInt()
                val uid = data.readInt()
                onUidInactive(uid)
            }
            else -> Unit
        }
    }

    private fun wrap(binder: IBinder, iface: Class<*>): Any {
        return Proxy.newProxyInstance(iface.classLoader, arrayOf(iface), InvocationHandler { _, method, _ ->
            when (method.name) {
                "asBinder" -> binder
                else -> null
            }
        })
    }

    fun start(): Boolean {
        return runCatching {
            val service = ProviderLink.amService()
            val iam = Class.forName("android.app.IActivityManager")
            am = service
            iamClass = iam

            var ok = false
            // UID observer exists since API 26.
            val regUid = iam.methods.firstOrNull {
                it.name == "registerUidObserver" && it.parameterTypes.size == 4
            }
            if (regUid != null) {
                val iface = regUid.parameterTypes[0]
                val binder = CallbackBinder(iface.name, "uid")
                val proxy = wrap(binder, iface)
                regUid.invoke(service, proxy, UID_FLAGS, -1, "kitsune_service")
                uidProxy = proxy
                ok = true
            }
            // Process observer exists on API 24+ and complements/fallbacks UID observer.
            val regProc = iam.methods.firstOrNull { it.name == "registerProcessObserver" }
            if (regProc != null) {
                val iface = regProc.parameterTypes[0]
                val binder = CallbackBinder(iface.name, "proc")
                val proxy = wrap(binder, iface)
                regProc.invoke(service, proxy)
                procProxy = proxy
                ok = true
            }
            ok
        }.getOrDefault(false)
    }

    fun stop() {
        runCatching {
            val service = am ?: return
            val iam = iamClass ?: return
            uidProxy?.let { proxy ->
                val m = iam.methods.firstOrNull { it.name == "unregisterUidObserver" }
                m?.invoke(service, proxy)
            }
            procProxy?.let { proxy ->
                val m = iam.methods.firstOrNull { it.name == "unregisterProcessObserver" }
                m?.invoke(service, proxy)
            }
        }
        uidProxy = null
        procProxy = null
    }

    companion object {
        private const val UID_GONE = 1
        private const val UID_ACTIVE = 2
        private const val UID_IDLE = 3
        private const val UID_STATE = 4
        private const val UID_CACHED = 5

        private const val PROC_FG_ACTIVITIES = 1
        private const val PROC_DIED = 3

        // ActivityManager: GONE(2) | IDLE(4) | ACTIVE(8) | CACHED(16).
        private const val UID_FLAGS = 2 or 4 or 8 or 16
    }
}
