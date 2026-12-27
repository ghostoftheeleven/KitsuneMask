package com.topjohnwu.magisk.ui.home

import android.content.Context
import com.topjohnwu.magisk.core.Info
import com.topjohnwu.superuser.Shell
import dev.kitsunemask.bridge.packages.PackageAccess
import dev.kitsunemask.bridge.packages.PackageClient

/** Use only the already active Kitsune installation and the manager's own signed APK. */
internal fun connectRoot(context: Context, client: PackageClient) {
    val source = context.applicationInfo.sourceDir
    if (!Info.env.isActive || context.packageName != "dev.kitsunemask.manager" ||
        !Regex("/data/app/[A-Za-z0-9._~=/+-]+/base[.]apk").matches(source)
    ) {
        PackageAccess.fail(client)
        return
    }
    // A single, non-interactive entry point. The child exits on disconnect, revoke or expiry.
    Shell.cmd("CLASSPATH='$source' /system/bin/app_process /system/bin " +
        "dev.kitsunemask.bridge.packages.PackageLink </dev/null >/dev/null 2>&1 &").submit { result ->
        if (!result.isSuccess) PackageAccess.fail(client)
    }
}
