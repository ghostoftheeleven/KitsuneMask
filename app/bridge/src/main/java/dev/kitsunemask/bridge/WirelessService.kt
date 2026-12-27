package dev.kitsunemask.bridge

import android.content.Context
import android.os.Build

/**
 * Narrow public bridge for starting the manager's ADB service over paired
 * wireless debugging. Never exposes a general shell to other packages.
 */
object WirelessService {
    fun pair(context: Context, port: Int, code: String) {
        if (Build.VERSION.SDK_INT < 30) return
        Wireless.pair(context, port, code)
    }

    fun launch(context: Context, port: Int, command: String): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val output = Wireless.exec(context, port, command)
        return output.contains("KITSUNE_EXEC_END")
    }
}
