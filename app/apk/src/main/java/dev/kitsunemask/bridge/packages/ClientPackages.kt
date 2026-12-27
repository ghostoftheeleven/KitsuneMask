package dev.kitsunemask.bridge.packages

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import moe.shizuku.server.IShizukuApplication
import moe.shizuku.server.IShizukuService
import moe.shizuku.server.IShizukuServiceConnection
import rikka.shizuku.ShizukuApiConstants as Keys

/**
 * Shizuku v13 compatibility for two package tools. No general transaction
 * forwarding, client class loading, property changes or process execution.
 */
@SuppressLint("RestrictedApi")
internal class ClientPackages(private val link: PackageConnection) : IShizukuService.Stub() {
    private val name = link.client.name
    private val removal by lazy { RemovePackage(link) }
    private val installs by lazy { InstallPackage(link) }
    @Volatile private var pid = -1
    @Volatile private var callback: IShizukuApplication? = null
    val attached get() = callback?.asBinder()?.isBinderAlive == true

    private fun session(): IShizukuApplication {
        if (Binder.getCallingPid() != pid || !attached) deny()
        link.checkCaller(name)
        return callback ?: deny()
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == IBinder.INTERFACE_TRANSACTION) return super.onTransact(code, data, reply, flags)
        if (Binder.getCallingUid() != link.client.uid) deny()
        if (code == Keys.BINDER_TRANSACTION_transact) {
            session()
            if (name != PackagePolicy.CANTA || reply == null || flags and FLAG_ONEWAY != 0) deny()
            data.enforceInterface(Keys.BINDER_DESCRIPTOR)
            return removal.handle(data, reply)
        }
        return super.onTransact(code, data, reply, flags)
    }

    override fun attachApplication(application: IShizukuApplication?, args: Bundle?) {
        link.checkCaller(name)
        if (application == null || args?.getString(Keys.ATTACH_APPLICATION_PACKAGE_NAME) != name ||
            args.getInt(Keys.ATTACH_APPLICATION_API_VERSION) != 13 || callback != null) deny()
        pid = Binder.getCallingPid()
        callback = application
        application.asBinder().linkToDeath({ callback = null }, 0)
        application.bindApplication(Bundle().apply {
            putInt(Keys.BIND_APPLICATION_SERVER_UID, Process.myUid())
            putInt(Keys.BIND_APPLICATION_SERVER_VERSION, 13)
            putInt(Keys.BIND_APPLICATION_SERVER_PATCH_VERSION, 0)
            putBoolean(Keys.BIND_APPLICATION_PERMISSION_GRANTED, true)
            putBoolean(Keys.BIND_APPLICATION_SHOULD_SHOW_REQUEST_PERMISSION_RATIONALE, false)
        })
    }

    override fun getUid() = Process.myUid()
    override fun getVersion() = 13
    override fun shouldShowRequestPermissionRationale() = false
    override fun checkSelfPermission(): Boolean {
        session()
        return true
    }

    override fun requestPermission(requestCode: Int) {
        session().dispatchRequestPermissionResult(requestCode, Bundle().apply {
            putBoolean(Keys.REQUEST_PERMISSION_REPLY_ALLOWED, true)
        })
    }

    override fun checkPermission(permission: String?): Int {
        session()
        return if ((name == PackagePolicy.CANTA && permission == "android.permission.DELETE_PACKAGES") ||
            (name == PackagePolicy.IWO && permission == "android.permission.INSTALL_PACKAGES"))
            link.context.checkPermission(permission, Process.myPid(), Process.myUid())
        else PackageManager.PERMISSION_DENIED
    }

    @Suppress("DEPRECATION")
    private fun isInstaller(args: Bundle?): Boolean {
        if (name != PackagePolicy.IWO || args == null) return false
        val component = args.getParcelable<ComponentName>(Keys.USER_SERVICE_ARG_COMPONENT)
        // The shipping APK may have been minified. Never use the requested class or process name.
        return component?.packageName == name && args.getString(Keys.USER_SERVICE_ARG_TAG) == "shell_service"
    }

    override fun addUserService(conn: IShizukuServiceConnection?, args: Bundle?): Int {
        session()
        if (!isInstaller(args) || conn == null) deny()
        conn.connected(installs)
        return 0
    }

    override fun removeUserService(conn: IShizukuServiceConnection?, args: Bundle?): Int {
        session()
        if (!isInstaller(args)) deny()
        return 0
    }

    private fun deny(): Nothing = throw SecurityException("Outside this package permission")
    override fun getSELinuxContext(): String = deny()
    override fun getSystemProperty(name: String?, defaultValue: String?): String = deny()
    override fun setSystemProperty(name: String?, value: String?) = deny()
    override fun newProcess(cmd: Array<out String>?, env: Array<out String>?, dir: String?) = deny()
    override fun attachUserService(binder: IBinder?, options: Bundle?) = deny()
    override fun exit() = deny()
    override fun dispatchPackageChanged(intent: Intent?) = deny()
    override fun isHidden(uid: Int): Boolean = deny()
    override fun dispatchPermissionConfirmationResult(uid: Int, pid: Int, code: Int, data: Bundle?) = deny()
    override fun getFlagsForUid(uid: Int, mask: Int): Int = deny()
    override fun updateFlagsForUid(uid: Int, mask: Int, value: Int) = deny()
}
