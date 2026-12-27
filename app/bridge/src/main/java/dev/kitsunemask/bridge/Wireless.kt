package dev.kitsunemask.bridge

import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import java.io.ByteArrayOutputStream
import java.security.KeyStore
import java.util.concurrent.TimeUnit

/** Local Android 11+ pairing. No remote endpoints, discovery, free-form commands or boot jobs. */
@RequiresApi(30)
internal object Wireless {
    private const val HOST = "127.0.0.1"
    private class Client(private val key: KeyStore.PrivateKeyEntry) : AbsAdbConnectionManager() {
        init {
            setApi(Build.VERSION.SDK_INT)
            setHostAddress(HOST)
            setTimeout(8, TimeUnit.SECONDS)
            setThrowOnUnauthorised(true)
        }
        override fun getPrivateKey() = key.privateKey
        override fun getCertificate() = key.certificate
        override fun getDeviceName() = "Kitsune Mask"
    }

    fun pair(context: Context, port: Int, code: String) {
        require(port in 1024..65535 && validPairingCode(code))
        Client(PairingKey.load(context, create = true)).use { check(it.pair(HOST, port, code)) }
    }

    fun read(context: Context, port: Int): Report {
        require(port in 1024..65535)
        Client(PairingKey.load(context, create = false)).use { client ->
            check(client.connect(HOST, port))
            // One fixed operation. Refuse environments running adbd as a different user.
            val probe = "shell:if [ \"\$(id -u)\" = 2000 ]; then " +
                "getprop ro.boot.flash.locked; getprop ro.boot.verifiedbootstate; " +
                "getprop ro.build.ab_update; getprop ro.virtual_ab.enabled; " +
                "getprop ro.boot.dynamic_partitions; getprop ro.boot.slot_suffix; " +
                "stat -f -c %T /system 2>/dev/null || echo unknown; echo KITSUNE_END; fi"
            val out = ByteArrayOutputStream()
            client.openStream(probe).use { stream ->
                val input = stream.openInputStream()
                val bytes = ByteArray(256)
                while (out.size() < 1024) {
                    val count = input.read(bytes)
                    if (count < 0) break
                    out.write(bytes, 0, count)
                    if (out.toString("UTF-8").endsWith("KITSUNE_END\n") ||
                        out.toString("UTF-8").endsWith("KITSUNE_END\r\n")) break
                }
            }
            return parseShellReport(out.toString("UTF-8"))
        }
    }
}
