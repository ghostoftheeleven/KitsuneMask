package dev.kitsunemask.bridge.packages

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal fun identify(pm: PackageManager, name: String): PackageClient? {
    if (Build.VERSION.SDK_INT < 28 || name !in PackagePolicy.clients) return null
    return try {
        val pkg = pm.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES)
        val info = pkg.applicationInfo ?: return null
        if (!info.enabled || pkg.sharedUserId != null) return null
        val signer = pkg.signingInfo?.apkContentsSigners?.singleOrNull() ?: return null
        val digest = MessageDigest.getInstance("SHA-256").digest(signer.toByteArray())
            .joinToString("") { "%02x".format(it) }
        val label = pm.getApplicationLabel(info).toString().lineSequence().first().take(64)
            .filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }.trim()
        val client = PackageClient(name, label.ifEmpty { name }, info.uid, pkg.firstInstallTime,
            pkg.lastUpdateTime, digest)
        val provider = pm.resolveContentProvider("$name.shizuku", 0) ?: return null
        if (!provider.exported || provider.packageName != name || provider.applicationInfo.uid != info.uid ||
            provider.readPermission != "android.permission.INTERACT_ACROSS_USERS_FULL") return null
        client.takeIf { PackagePolicy.matches(it, pm.getPackagesForUid(it.uid)?.toList().orEmpty()) }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: RuntimeException) {
        null
    }
}

object PackageAccess {
    private val current = MutableStateFlow(AccessState())
    val state = current.asStateFlow()
    private val timer by lazy { Handler(Looper.getMainLooper()) }
    private var decision: Approval? = null
    private var channel: IBinder? = null
    private var pid = -1

    fun clients(context: Context): List<PackageClient> {
        if (context.packageName != PackagePolicy.MANAGER || Process.myUid() !in 10000..19999)
            return emptyList()
        return PackagePolicy.clients.keys.mapNotNull { identify(context.packageManager, it) }
    }

    private fun now() = SystemClock.elapsedRealtime()

    private fun clear(error: Boolean = false) {
        decision?.revoke()
        decision = null
        channel = null
        pid = -1
        current.value = if (error) current.value.copy(stage = Stage.ERROR, expiresAt = 0)
            else AccessState()
    }

    @Synchronized fun revoke() = clear()

    @Synchronized fun fail(client: PackageClient) {
        if (decision?.app === client && channel == null) clear(error = true)
    }

    @Synchronized fun allow(context: Context, client: PackageClient, mode: AccessMode): Boolean {
        clear()
        if (client !in clients(context)) {
            current.value = AccessState(Stage.ERROR, mode, client)
            return false
        }
        val session = Approval(client, mode, now())
        decision = session
        current.value = AccessState(Stage.WAITING, mode, client, session.deadline)
        fun expire() = synchronized(this) {
            if (decision === session && !session.live(now())) clear(error = !session.linked)
        }
        timer.postDelayed({ expire() }, PackagePolicy.WAIT)
        timer.postDelayed({ expire() }, PackagePolicy.DURATION)
        return true
    }

    @Synchronized internal fun check(
        pm: PackageManager, method: String, uid: Int, callerPid: Int, token: IBinder
    ): Bundle? {
        val session = decision ?: return null
        if (callerPid <= 0 || !session.live(now()) || session.mode.uid != uid) return null
        val client = session.app
        if (method == "connect") {
            if (!token.isBinderAlive || !session.claim(uid, identify(pm, client.name), now())) return null
            channel = token
            pid = callerPid
            try {
                token.linkToDeath({
                    synchronized(this) {
                        if (decision === session) clear(error = current.value.stage == Stage.WAITING)
                    }
                }, 0)
            } catch (_: android.os.RemoteException) {
                clear(error = true)
                return null
            }
            return Bundle().apply {
                putString("client", client.name)
                putInt("uid", client.uid)
                putLong("expires", session.deadline)
            }
        }
        if (method !in setOf("ready", "alive", "validate") || channel !== token || pid != callerPid)
            return null
        if (method != "alive" && !session.authorized(uid, identify(pm, client.name), now())) {
            clear(error = true)
            return null
        }
        if (method == "ready") {
            current.value = AccessState(Stage.ACTIVE, session.mode, client, session.deadline)
        }
        return Bundle().apply { putBoolean("accepted", true) }
    }
}

/** A local handshake for a pending decision. There is no API here to request or grant access. */
class PackageAccessProvider : ContentProvider() {
    override fun onCreate() = true
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val uid = Binder.getCallingUid()
        if (uid != 0 && uid != 2000 || arg != null) return null
        val token = extras?.getBinder("channel") ?: return null
        val caller = Binder.getCallingPid()
        val identity = Binder.clearCallingIdentity()
        return try {
            PackageAccess.check(requireNotNull(context).packageManager, method, uid, caller, token)
        } finally {
            Binder.restoreCallingIdentity(identity)
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
