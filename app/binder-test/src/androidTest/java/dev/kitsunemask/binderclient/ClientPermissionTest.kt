package dev.kitsunemask.binderclient

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager.PERMISSION_DENIED
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import rikka.shizuku.Shizuku
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.MILLISECONDS

private const val TIMEOUT = 20_000L

/** Separate, same-signature debug client. The explicit test bind does not test SDK discovery. */
@RunWith(AndroidJUnit4::class)
class ClientPermissionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val host = when (InstrumentationRegistry.getArguments().getString("host", "phone")) {
        "phone" -> "dev.kitsunemask.phone"
        "manager" -> "dev.kitsunemask.manager"
        else -> error("Unknown test host")
    }

    private fun click(label: String) {
        val button = device.wait(Until.findObject(By.pkg(host).text(label).enabled(true)), TIMEOUT)
        checkNotNull(button) { "Missing Kitsune button: $label" }.click()
    }

    private fun assertAccess(expected: Int) {
        assertEquals("Remote INTERNET check", expected,
            Shizuku.checkRemotePermission(Manifest.permission.INTERNET))
        assertEquals("Client access", expected, Shizuku.checkSelfPermission())
    }

    // The test itself takes the role of the SDK's transport, exclusively for its own client.
    @SuppressLint("RestrictedApi")
    @Test
    fun denyAllowAndRevokeOnTheSameConnection() {
        val serverUid = context.packageManager.getPackageUid(host, 0)
        assertNotEquals(Process.myUid(), serverUid)
        val ready = LinkedBlockingQueue<Boolean>()
        val results = LinkedBlockingQueue<Pair<Int, Int>>()
        val received = Shizuku.OnBinderReceivedListener { ready.offer(true) }
        val result = Shizuku.OnRequestPermissionResultListener { code, grant ->
            results.offer(code to grant)
        }
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                Shizuku.onBinderReceived(service, context.packageName)
            }

            override fun onServiceDisconnected(name: ComponentName) {
                Shizuku.onBinderReceived(null, context.packageName)
            }
        }

        fun decide(code: Int, label: String, expected: Int) {
            Shizuku.requestPermission(code)
            context.startActivity(checkNotNull(context.packageManager.getLaunchIntentForPackage(host))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            assertTrue(device.wait(Until.hasObject(By.pkg(host).textContains(context.packageName)), TIMEOUT))
            click(label)
            assertEquals("Permission callback", code to expected, results.poll(TIMEOUT, MILLISECONDS))
            assertAccess(expected)
        }

        val endpoint = Intent().setComponent(ComponentName(host, "dev.kitsunemask.bridge.compat.ClientService"))
        var bound = false

        fun bind() {
            ready.clear()
            bound = context.bindService(endpoint, connection, Context.BIND_AUTO_CREATE)
            assertTrue("Install the matching debug build of $host", bound)
            assertEquals("SDK attachment timed out", true, ready.poll(TIMEOUT, MILLISECONDS))
            assertTrue(Shizuku.pingBinder())
            assertEquals(13, Shizuku.getVersion())
            assertEquals(serverUid, Shizuku.getUid())
            assertAccess(PERMISSION_DENIED)
        }

        Shizuku.addBinderReceivedListener(received)
        Shizuku.addRequestPermissionResultListener(result)
        try {
            bind()
            decide(101, "Deny", PERMISSION_DENIED)
            decide(102, "Allow access", PERMISSION_GRANTED)
            assertEquals(PERMISSION_DENIED, Shizuku.checkRemotePermission(Manifest.permission.CAMERA))
            click("Revoke")
            // Check the server immediately on the same connection. The SDK also caches a
            // positive checkSelfPermission result until it receives an updated app binding.
            val deadline = SystemClock.elapsedRealtime() + TIMEOUT
            while (SystemClock.elapsedRealtime() < deadline) {
                if (Shizuku.checkRemotePermission(Manifest.permission.INTERNET) == PERMISSION_DENIED &&
                    Shizuku.checkSelfPermission() == PERMISSION_DENIED) break
                SystemClock.sleep(100)
            }
            assertAccess(PERMISSION_DENIED)
            decide(103, "Allow access", PERMISSION_GRANTED)
            context.unbindService(connection)
            bound = false
            Shizuku.onBinderReceived(null, context.packageName)
            assertTrue("Client still shown after unbind",
                device.wait(Until.gone(By.pkg(host).text("Revoke")), TIMEOUT))
            bind()
            assertTrue("Unexpected duplicate callback", results.isEmpty())
        } finally {
            Shizuku.removeRequestPermissionResultListener(result)
            Shizuku.removeBinderReceivedListener(received)
            if (bound) context.unbindService(connection)
            Shizuku.onBinderReceived(null, context.packageName)
        }
    }
}
