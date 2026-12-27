package dev.kitsunemask.bridge.packages

import android.annotation.SuppressLint
import android.content.IntentSender
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.VersionedPackage
import android.os.Binder
import android.os.Parcel
import android.os.Process

/**
 * Decode just the two installer operations used for uninstall in Canta 4.1.
 * Never transact on a supplied binder. The handle returned here is only a marker.
 */
@SuppressLint("NewApi", "PrivateApi")
internal class RemovePackage(private val link: PackageConnection) {
    private val marker = Binder()

    private fun method(type: String, id: Int): String? {
        val stub = Class.forName("android.content.pm.I$type\$Stub")
        return stub.getMethod("getDefaultTransactionName", Int::class.javaPrimitiveType)
            .invoke(null, id) as? String
    }

    // This adapter is hosted by the authorized Android account. The regular
    // manager cannot delete packages and never requests DELETE_PACKAGES.
    @SuppressLint("MissingPermission")
    fun handle(data: Parcel, reply: Parcel): Boolean {
        require(data.dataSize() <= 8192 && !data.hasFileDescriptors())
        val target = requireNotNull(data.readStrongBinder())
        val id = data.readInt()
        require(data.readInt() == 0)
        val inner = Parcel.obtain()
        try {
            inner.appendFrom(data, data.dataPosition(), data.dataAvail())
            inner.setDataPosition(0)
            if (target !== marker) {
                inner.enforceInterface("android.content.pm.IPackageManager")
                require(method("PackageManager", id) == "getPackageInstaller" && inner.dataAvail() == 0)
                reply.writeNoException()
                reply.writeStrongBinder(marker)
            } else {
                inner.enforceInterface("android.content.pm.IPackageInstaller")
                require(method("PackageInstaller", id) == "uninstall")
                require(inner.readInt() == 1)
                val pkg = VersionedPackage.CREATOR.createFromParcel(inner)
                require(inner.readString() == "com.android.shell" && inner.readInt() == 0)
                require(inner.readInt() == 1)
                val result = IntentSender.CREATOR.createFromParcel(inner)
                require(inner.readInt() == 0 && inner.dataAvail() == 0)
                val identity = Binder.clearCallingIdentity()
                try {
                    val pm = link.context.packageManager
                    val info = pm.getApplicationInfo(pkg.packageName, 0)
                    val systemFlags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
                    require(PackagePolicy.userPackage(pkg.packageName, info.uid, info.flags and systemFlags != 0))
                    require(pm.getPackagesForUid(info.uid)?.singleOrNull() == pkg.packageName)
                    check(link.context.checkPermission("android.permission.DELETE_PACKAGES",
                        Process.myPid(), Process.myUid()) == PackageManager.PERMISSION_GRANTED)
                    link.requireOpen()
                    pm.packageInstaller.uninstall(pkg, result)
                } finally {
                    Binder.restoreCallingIdentity(identity)
                }
                reply.writeNoException()
            }
            return true
        } finally {
            inner.recycle()
        }
    }
}
