package dev.kitsunemask.bridge.service

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.util.Log
import kotlin.system.exitProcess

/**
 * Loader for Shizuku UserService processes started by UserServiceController.
 * Receives --token, --package, --class, --user (never a classpath or uid override)
 * and hands the instantiated binder back to the running server via its bridge.
 */
@SuppressLint("LogNotTimber")
object UserServiceMain {
    private const val TAG = "KitsuneUserService"

    // Death recipients on BinderProxy require a strong reference to stay linked.
    @Volatile private var serverBinderRef: IBinder? = null
    @Volatile private var serviceBinderRef: IBinder? = null

    @Suppress("DEPRECATION")
    @JvmStatic
    fun main(args: Array<String>) {
        var status = 1
        try {
            ProcessRuntime.allowHiddenApis()
            if (Looper.getMainLooper() == null) Looper.prepareMainLooper()
            val spec = ServicePolicy.parseUserServiceArgs(args)
            if (spec == null) {
                Log.e(TAG, "Invalid user service arguments")
                status = 2
            } else if (ServiceMode.fromUid(Process.myUid()) == null) {
                Log.e(TAG, "User services must run as shell or root, uid=${Process.myUid()}")
                status = 3
            } else {
                val system = ProcessRuntime.systemContext()
                val appContext: Context = ProcessRuntime.packageContext(system, spec.pkg, spec.userId)
                val serviceClass = Class.forName(spec.className, true, appContext.classLoader)
                val instance = try {
                    serviceClass.getConstructor(Context::class.java).newInstance(appContext)
                } catch (_: NoSuchMethodException) {
                    serviceClass.getConstructor().newInstance()
                }
                require(instance is IBinder) { "User service class is not an IBinder" }
                val serviceBinder: IBinder = instance
                serviceBinderRef = serviceBinder

                val serverBinder = deliver(serviceBinder, spec.token, Process.myPid())
                if (serverBinder == null) {
                    Log.e(TAG, "Server did not accept user service ${spec.pkg}/${spec.className}")
                } else {
                    serverBinderRef = serverBinder
                    serverBinder.linkToDeath({ exitProcess(0) }, 0)
                    Log.i(TAG, "User service attached: ${spec.pkg}/${spec.className}")
                    Looper.loop()
                    status = 0
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "User service terminated", t)
        }
        exitProcess(status)
    }

    private fun deliver(serviceBinder: IBinder, token: String, pid: Int): IBinder? {
        val extras = Bundle().apply {
            putBinder("binder", serviceBinder)
            putString("token", token)
            putInt("pid", pid)
        }
        repeat(20) { attempt ->
            try {
                val reply = ProviderLink(ServicePolicy.BRIDGE_AUTHORITY, 0).use { link ->
                    link.call("sendUserService", null, extras)
                }
                val server = reply?.getBinder("server")
                if (server != null && server.pingBinder()) return server
            } catch (e: Exception) {
                if (attempt >= 3) Log.w(TAG, "User service relay retry ${attempt + 1}", e)
            }
            try {
                Thread.sleep(500L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            }
        }
        return null
    }
}
