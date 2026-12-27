package dev.kitsunemask.bridge.packages

import android.annotation.SuppressLint
import android.content.Context
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import moe.shizuku.api.BinderContainer
import kotlin.system.exitProcess

/**
 * One foreground-approved package session. No command, path, package name or
 * privilege setting can be supplied on the command line. No listening sockets.
 */
object PackageLink {
    @JvmStatic fun main(args: Array<String>) {
        val status = try {
            check(args.isEmpty() && Build.VERSION.SDK_INT >= 28)
            check(AccessMode.entries.any { it.uid == Process.myUid() })
            if (Looper.getMainLooper() == null) Looper.prepareMainLooper()
            val context = packageContext()
            PlatformProvider.manager().use { PackageConnection(context, it).useSession() }
            0
        } catch (e: Exception) {
            Log.e("KitsunePackages", "Package connection ended", e)
            1
        }
        exitProcess(status)
    }

    /** app_process has no Android application. Use the platform context for this OS account. */
    @SuppressLint("PrivateApi")
    private fun packageContext(): Context {
        val at = Class.forName("android.app.ActivityThread")
        val thread = at.getMethod("systemMain").invoke(null)
        val system = at.getMethod("getSystemContext").invoke(thread) as Context
        return if (Process.myUid() == 2000) system.createPackageContext("com.android.shell", 0) else system
    }
}

internal class PackageConnection(val context: Context, private val manager: PlatformProvider) {
    private val marker = Binder()
    private val data = Bundle().apply { putBinder("channel", marker) }
    private var expires = 0L
    lateinit var client: PackageClient
        private set

    private fun call(method: String) = manager.decision(method, data)

    private fun live(method: String): Boolean {
        if (SystemClock.elapsedRealtime() >= expires) return false
        return try {
            call(method)?.getBoolean("accepted") == true
        } catch (_: Exception) {
            false
        }
    }

    fun useSession() {
        val pm = context.packageManager
        val owner = pm.resolveContentProvider(PackagePolicy.MANAGER + ".packages", 0)
        check(owner?.packageName == PackagePolicy.MANAGER && owner.readPermission == "android.permission.DUMP")
        val request = checkNotNull(call("connect")) { "No pending package approval" }
        expires = request.getLong("expires")
        check(expires - SystemClock.elapsedRealtime() in 1..PackagePolicy.DURATION)
        val name = checkNotNull(request.getString("client"))
        client = checkNotNull(identify(pm, name)) { "Unverified client" }
        check(client.uid == request.getInt("uid") && live("validate"))

        val endpoint = ClientPackages(this)
        val offer = Bundle().apply {
            putParcelable("moe.shizuku.privileged.api.intent.extra.BINDER", BinderContainer(endpoint))
        }
        PlatformProvider.deliver(name, offer)
        check(endpoint.attached && live("ready")) { "Client did not accept the provider" }
        println("Kitsune package access active")
        while (endpoint.attached && live("alive")) Thread.sleep(750L)
    }

    /** Called under the authenticated caller's identity, before each package operation. */
    fun checkCaller(pkg: String) {
        if (client.name != pkg || Binder.getCallingUid() != client.uid || Binder.getCallingPid() <= 0)
            throw SecurityException("Unapproved caller")
        val identity = Binder.clearCallingIdentity()
        val valid = try { live("validate") } finally { Binder.restoreCallingIdentity(identity) }
        if (!valid) throw SecurityException("Approval ended")
    }

    fun requireOpen() {
        if (!live("validate")) throw SecurityException("Approval ended")
    }
}
