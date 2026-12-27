package dev.kitsunemask.bridge.service

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.os.Build
import android.os.Bundle
import android.os.IInterface
import android.os.IBinder
import android.os.Process
import java.lang.reflect.InvocationTargetException

/**
 * External ContentProvider reference from a non-application process (shell or
 * root), following Android's content tool and Shizuku's BinderSender. A null
 * token is intentional: system_server counts references by user/authority and
 * avoids BinderProxy identity mismatch on release. Always close promptly with
 * use() so a stopped manager process is never pinned in memory.
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
internal class ProviderLink(
    private val authority: String,
    private val userId: Int = 0,
) : AutoCloseable {
    private val activity: Any = amService()
    private val manager = Class.forName("android.app.IActivityManager")
    private val api = Class.forName("android.content.IContentProvider")
    private val instance: IInterface

    init {
        require(authority.isNotBlank() && userId >= 0)
        val acquire = manager.methods.filter {
            it.name == "getContentProviderExternal" && it.parameterCount in 3..4
        }.maxByOrNull { it.parameterCount } ?: error("getContentProviderExternal not found")
        val holder = if (acquire.parameterCount == 4) {
            acquire.invoke(activity, authority, userId, null, authority)
        } else {
            acquire.invoke(activity, authority, userId, null)
        } ?: throw IllegalStateException("Provider is unavailable: $authority")
        val raw = holder.javaClass.getField("provider").get(holder) as? IInterface
            ?: throw IllegalStateException("Provider handle has no binder: $authority")
        if (!raw.asBinder().pingBinder()) {
            throw IllegalStateException("Provider binder is dead: $authority")
        }
        instance = raw
    }

    fun call(method: String, arg: String? = null, extras: Bundle? = null): Bundle? {
        val uid = Process.myUid()
        val pkg = when (uid) {
            0 -> "root"
            else -> "com.android.shell"
        }
        val args: Array<out Any?> = when {
            Build.VERSION.SDK_INT >= 31 -> arrayOf(
                AttributionSource.Builder(uid).setPackageName(pkg).build(), authority, method, arg, extras)
            Build.VERSION.SDK_INT >= 30 -> arrayOf(pkg, null, authority, method, arg, extras)
            Build.VERSION.SDK_INT >= 29 -> arrayOf(pkg, authority, method, arg, extras)
            else -> arrayOf(pkg, method, arg, extras)
        }
        val entry = api.methods.first {
            it.name == "call" && it.parameterCount == args.size &&
                args[0]?.let { value -> it.parameterTypes.first() == value.javaClass } == true
        }
        try {
            return entry.invoke(instance, *args) as Bundle?
        } catch (e: InvocationTargetException) {
            val cause = e.cause
            if (cause is RuntimeException) throw cause
            if (cause is Exception) throw IllegalStateException(cause.message, cause)
            throw e
        }
    }

    override fun close() {
        runCatching {
            val release = manager.methods.firstOrNull {
                it.name == "removeContentProviderExternal" && it.parameterCount == 3
            } ?: manager.methods.first {
                it.name == "removeContentProviderExternalAsUser" && it.parameterCount == 3
            }
            release.invoke(activity, authority, null as IBinder?, userId)
        }
    }

    companion object {
        @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
        fun amService(): Any {
            // ActivityManager.getService() was added in API 26; API 24-25 use ActivityManagerNative.
            val getter = runCatching {
                Class.forName("android.app.ActivityManager").getMethod("getService")
            }.getOrElse {
                Class.forName("android.app.ActivityManagerNative").getMethod("getDefault")
            }
            return getter.invoke(null) ?: error("ActivityManager service is unavailable")
        }
    }
}
