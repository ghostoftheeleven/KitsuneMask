package dev.kitsunemask.bridge.packages

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.res.AssetFileDescriptor
import android.os.Binder
import android.os.Parcel
import android.os.Process
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Install with Options 0.9.2 typed installer contract. We handle APK data, never
 * load the client's classes or accept its SessionParams, paths, or commands.
 */
internal class InstallPackage(private val link: PackageConnection) : Binder() {
    private val descriptor = PackagePolicy.IWO + ".IShellInterface"
    private val busy = AtomicBoolean()

    init { attachInterface(null, descriptor) }

    @Suppress("DEPRECATION")
    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == INTERFACE_TRANSACTION) return super.onTransact(code, data, reply, flags)
        link.checkCaller(PackagePolicy.IWO)
        // Android may add framework bookkeeping flags to a synchronous call.
        require(flags and FLAG_ONEWAY == 0 && reply != null && data.dataSize() <= 65536) {
            "Expected a synchronous installer request"
        }
        data.enforceInterface(descriptor)
        when (code) {
            FIRST_CALL_TRANSACTION + 1 -> {
                require(busy.compareAndSet(false, true)) { "Another installation is running" }
                val fds = ArrayList<AssetFileDescriptor>()
                try {
                    // Only the platform class loader can decode the file descriptors.
                    val groups = requireNotNull(data.readHashMap(AssetFileDescriptor::class.java.classLoader))
                    require(groups.size in 1..16)
                    val batches = groups.values.map { group ->
                        require(group is List<*> && group.size in 1..32)
                        group.map { fd -> (fd as AssetFileDescriptor).also { fds.add(it) } }
                    }
                    val options = requireNotNull(data.createIntArray())
                    data.readStrongBinder() // Client-provided option applier is not used.
                    val installer = data.readString()
                    val user = data.readInt()
                    data.readStrongBinder() // Synchronous validation failures go back as exceptions.
                    require(data.dataAvail() == 0 && PackagePolicy.installOptions(options, installer, user)) {
                        "Kitsune supports ordinary APK installation and Replace Existing for this user"
                    }
                    val identity = Binder.clearCallingIdentity()
                    try {
                        batches.forEach { install(it, PackagePolicy.REPLACE_EXISTING in options) }
                    } finally {
                        Binder.restoreCallingIdentity(identity)
                    }
                    reply.writeNoException()
                } catch (e: Exception) {
                    android.util.Log.w("KitsunePackages", "Installation refused", e)
                    throw IllegalArgumentException(e.message ?: "Package installation failed")
                } finally {
                    fds.forEach { runCatching { it.close() } }
                    busy.set(false)
                }
            }
            FIRST_CALL_TRANSACTION + 2 -> {
                reply.writeNoException()
                reply.writeList(listOf(0))
            }
            FIRST_CALL_TRANSACTION + 3 -> {
                reply.writeNoException()
                reply.writeInt(if (Process.myUid() == 0) 1 else 0)
            }
            16777115 -> reply.writeNoException()
            else -> throw SecurityException("Unknown installer request")
        }
        return true
    }

    @SuppressLint("MutableImplicitPendingIntent", "PrivateApi")
    private fun install(parts: List<AssetFileDescriptor>, replace: Boolean) {
        link.requireOpen()
        val installer = link.context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        // Shell and root sessions require an explicit replace flag. Android still
        // checks the installed package's signing key and version on every update.
        if (replace) {
            val field = PackageInstaller.SessionParams::class.java.getField("installFlags")
            field.setInt(params, field.getInt(params) or PackagePolicy.REPLACE_EXISTING)
        }
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                var available = PackagePolicy.MAX_BYTES
                val buffer = ByteArray(64 * 1024)
                parts.forEachIndexed { index, part ->
                    require(part.length <= available)
                    val name = if (index == 0) "base.apk" else "split_$index.apk"
                    session.openWrite(name, 0, part.length).use { output ->
                        part.createInputStream().use { input ->
                            while (true) {
                                val size = input.read(buffer)
                                if (size < 0) break
                                available -= size
                                require(available >= 0)
                                output.write(buffer, 0, size)
                            }
                        }
                        session.fsync(output)
                    }
                }
                val status = Intent(PackagePolicy.IWO + ".intent.action.INSTALL_STATUS")
                    .setPackage(PackagePolicy.IWO)
                val mutable = if (android.os.Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                val callback = PendingIntent.getBroadcast(link.context, sessionId, status,
                    PendingIntent.FLAG_ONE_SHOT or mutable)
                link.requireOpen()
                session.commit(callback.intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(sessionId) }
            throw e
        }
    }
}
