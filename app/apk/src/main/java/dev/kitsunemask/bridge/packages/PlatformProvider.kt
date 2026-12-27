package dev.kitsunemask.bridge.packages

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.AttributionSource
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Process

/**
 * Like Android's "content" tool, an Android shell process isn't an application
 * registered with ActivityThread. Acquire an external reference for user 0 and
 * report the process's actual UID. Android enforces provider access on each call.
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
internal class PlatformProvider private constructor(private val authority: String) : AutoCloseable {
    private val token = Binder()
    private val activity = ActivityManager::class.java.getMethod("getService").invoke(null)
    private val manager = Class.forName("android.app.IActivityManager")
    private val api = Class.forName("android.content.IContentProvider")
    private val instance: Any

    init {
        val acquire = manager.methods.first {
            it.name == "getContentProviderExternal" && it.parameterCount in 3..4
        }
        val holder = checkNotNull(if (acquire.parameterCount == 4)
            acquire.invoke(activity, authority, 0, token, "Kitsune")
        else acquire.invoke(activity, authority, 0, token))
        instance = checkNotNull(holder.javaClass.getField("provider").get(holder))
    }

    private fun call(method: String, data: Bundle): Bundle? {
        val uid = Process.myUid()
        val pkg = when (uid) {
            2000 -> "com.android.shell"
            0 -> "root"
            else -> throw SecurityException()
        }
        val args: Array<out Any?> = when {
            Build.VERSION.SDK_INT >= 31 -> arrayOf(
                AttributionSource.Builder(uid).setPackageName(pkg).build(), authority, method, null, data)
            Build.VERSION.SDK_INT >= 30 -> arrayOf(pkg, null, authority, method, null, data)
            Build.VERSION.SDK_INT >= 29 -> arrayOf(pkg, authority, method, null, data)
            else -> arrayOf(pkg, method, null, data)
        }
        val entry = api.methods.single {
            it.name == "call" && it.parameterCount == args.size && it.parameterTypes.first().isInstance(args[0])
        }
        return entry.invoke(instance, *args) as Bundle?
    }

    fun decision(method: String, data: Bundle): Bundle? {
        require(authority == PackagePolicy.MANAGER + ".packages")
        require(method in setOf("connect", "ready", "alive", "validate"))
        return call(method, data)
    }

    override fun close() {
        val release = manager.methods.firstOrNull { it.name == "removeContentProviderExternalAsUser" }
        if (release != null) release.invoke(activity, authority, token, 0)
        else manager.methods.first { it.name == "removeContentProviderExternal" }
            .invoke(activity, authority, token)
    }

    companion object {
        fun manager() = PlatformProvider(PackagePolicy.MANAGER + ".packages")
        fun deliver(name: String, data: Bundle) {
            require(name in PackagePolicy.clients)
            PlatformProvider("$name.shizuku").use { checkNotNull(it.call("sendBinder", data)) }
        }
    }
}
