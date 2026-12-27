package dev.kitsunemask.bridge.service

import android.annotation.SuppressLint
import android.content.Context

/** Small reflection helpers for standalone app_process processes. */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
internal object ProcessRuntime {
    fun allowHiddenApis() {
        runCatching {
            val runtimeClass = Class.forName("dalvik.system.VMRuntime")
            val runtime = runtimeClass.getMethod("getRuntime").invoke(null)
            runtimeClass.getMethod("setHiddenApiExemptions", Array<String>::class.java)
                .invoke(runtime, arrayOf(""))
        }
    }

    fun systemContext(): Context {
        val at = Class.forName("android.app.ActivityThread")
        val thread = at.getMethod("systemMain").invoke(null)
        return at.getMethod("getSystemContext").invoke(thread) as Context
    }

    fun packageContext(system: Context, pkg: String, userId: Int): Context {
        require(ServicePolicy.validPackageName(pkg) && userId >= 0) { "Invalid package context" }
        val flags = Context.CONTEXT_INCLUDE_CODE or Context.CONTEXT_IGNORE_SECURITY
        if (userId == 0) return system.createPackageContext(pkg, flags)
        return runCatching {
            val handleClass = Class.forName("android.os.UserHandle")
            val handle = handleClass.getMethod("of", Int::class.javaPrimitiveType).invoke(null, userId)
            val method = system.javaClass.methods.first {
                it.name == "createPackageContextAsUser" && it.parameterCount == 3
            }
            method.invoke(system, pkg, flags, handle) as Context
        }.getOrElse { system.createPackageContext(pkg, flags) }
    }

    fun selinuxContext(): String? = runCatching {
        Class.forName("android.os.SELinux").getMethod("getContext").invoke(null) as? String
    }.getOrNull()

    private fun propertiesClass() = Class.forName("android.os.SystemProperties")

    fun systemPropertyGet(name: String, defaultValue: String?): String {
        requireValidProperty(name)
        return runCatching {
            propertiesClass().getMethod("get", String::class.java, String::class.java)
                .invoke(null, name, defaultValue ?: "") as? String
        }.getOrNull() ?: (defaultValue ?: "")
    }

    fun systemPropertySet(name: String, value: String?) {
        requireValidProperty(name)
        propertiesClass().getMethod("set", String::class.java, String::class.java)
            .invoke(null, name, value)
    }

    private fun requireValidProperty(name: String) {
        require(name.isNotBlank() && name.length <= 128 && name.none { it.code < 32 || it == '=' || it == 127.toChar() }) {
            "Invalid system property name"
        }
    }
}
