package dev.kitsunemask.bridge.service

import android.annotation.SuppressLint
import android.os.Looper
import android.os.Process
import android.util.Log
import java.io.File
import kotlin.system.exitProcess

/**
 * Entry point for the standalone Kitsune Shizuku-compatible service.
 * Launched only via:
 * CLASSPATH='<manager base.apk>' /system/bin/app_process /system/bin \
 *   --nice-name=kitsune_service dev.kitsunemask.bridge.service.ServiceMain --mode=adb|root
 */
object ServiceMain {
    private const val TAG = "KitsuneService"

    @Suppress("DEPRECATION")
    @SuppressLint("LogNotTimber")
    @JvmStatic
    fun main(args: Array<String>) {
        var status = 1
        try {
            ProcessRuntime.allowHiddenApis()
            if (Looper.getMainLooper() == null) Looper.prepareMainLooper()
            val mode = ServicePolicy.parseServerArgs(args)
            if (mode == null) {
                Log.e(TAG, "ServiceMain expects exactly --mode=adb or --mode=root")
                status = 2
            } else if (Process.myUid() != mode.uid) {
                // Never let a shell launch escalate to root or a root launch claim ADB.
                Log.e(TAG, "Requested mode ${mode.wire} does not match process uid ${Process.myUid()}")
                status = 3
            } else {
                val context = ProcessRuntime.systemContext()
                val pm = context.packageManager
                val managerInfo = pm.getApplicationInfo(ServicePolicy.MANAGER_PACKAGE, 0)
                val managerApk = managerInfo.sourceDir
                val managerUid = managerInfo.uid
                require(ServicePolicy.isAppUid(managerUid) &&
                    pm.getPackagesForUid(managerUid)?.singleOrNull() == ServicePolicy.MANAGER_PACKAGE) {
                    "Manager package does not own a single app UID"
                }
                require(ServicePolicy.validApkPath(managerApk) && File(managerApk).isFile) {
                    "Unexpected manager APK path"
                }

                val core = ShizukuServiceCore(context, mode, managerApk, managerUid)
                core.start()
                Log.i(TAG, "Kitsune service started in ${mode.wire} mode (uid=${Process.myUid()}, pid=${Process.myPid()})")
                Looper.loop()
                status = 0
            }
        } catch (t: Throwable) {
            Log.e(TAG, "ServiceMain terminated", t)
        }
        exitProcess(status)
    }
}
