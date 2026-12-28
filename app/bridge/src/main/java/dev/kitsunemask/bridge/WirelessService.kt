package dev.kitsunemask.bridge

import android.content.Context
import android.os.Build
import java.io.DataInputStream
import java.io.InputStream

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
        return Wireless.launch(context, port, command)
    }

    fun hasLocalKey(context: Context): Boolean = PairingKey.exists(context)
}

// Shell v2 frames consist of a stream ID and a little-endian payload length.
// The fixed launcher writes only the marker to stdout, possibly in fragments.
internal fun hasLaunchMarker(input: InputStream): Boolean {
    val stream = DataInputStream(input)
    val expected = "KITSUNE_EXEC_END\n".toByteArray()
    val received = ByteArray(expected.size)
    var offset = 0
    while (offset < expected.size) {
        if (stream.read() != 1) return false
        val length = Integer.reverseBytes(stream.readInt())
        if (length !in 1..(expected.size - offset)) return false
        stream.readFully(received, offset, length)
        offset += length
    }
    return received.contentEquals(expected)
}
