package dev.kitsunemask.bridge.service

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.RemoteException

/**
 * Local bridge between the standalone privileged server (UID 0 or 2000) and the
 * manager UI. Protected by android.permission.DUMP in the manifest AND explicit
 * UID checks here; never accepts any method from ordinary app UIDs.
 */
class ServiceBridgeProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        val ctx = context ?: return false
        if (ctx.packageName != ServicePolicy.MANAGER_PACKAGE) return false
        ServiceClient.start(ctx)
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val uid = android.os.Binder.getCallingUid()
        if (uid != 0 && uid != 2000) return null

        return when (method) {
            "serviceOnline" -> {
                val binder = extras?.getBinder("binder") ?: return null
                val descriptor = try {
                    binder.interfaceDescriptor
                } catch (_: RemoteException) {
                    null
                }
                if (descriptor != ServicePolicy.BINDER_DESCRIPTOR || !binder.pingBinder()) return null
                ServiceClient.attachFromServer(binder)
                Bundle().apply { putBoolean("accepted", true) }
            }
            "status" -> Bundle().apply { putString("info", ServiceClient.statusSummary()) }
            "serviceOffline" -> {
                ServiceClient.detachIfSame(extras?.getBinder("binder"))
                Bundle().apply { putBoolean("accepted", true) }
            }
            "sendUserService" -> {
                val token = extras?.getString("token") ?: return null
                val binder = extras.getBinder("binder") ?: return null
                val pid = extras.getInt("pid", -1)
                val server = ServiceClient.relayUserService(binder, token, pid) ?: return null
                Bundle().apply { putBinder("server", server) }
            }
            else -> null
        }
    }

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0

    override fun update(
        uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?,
    ) = 0
}
