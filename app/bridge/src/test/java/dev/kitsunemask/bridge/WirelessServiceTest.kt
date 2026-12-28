package dev.kitsunemask.bridge

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WirelessServiceTest {
    private val marker = "KITSUNE_EXEC_END\n"

    private fun frame(text: String, channel: Int = 1): ByteArray =
        byteArrayOf(channel.toByte(), text.length.toByte(), 0, 0, 0) + text.toByteArray()

    @Test fun acceptsOnlyTheExpectedStdout() {
        assertTrue(hasLaunchMarker(frame(marker).inputStream()))
        val split = frame(marker.take(4)) + frame(marker.drop(4))
        assertTrue(hasLaunchMarker(split.inputStream()))
        assertFalse(hasLaunchMarker(frame(marker, channel = 2).inputStream()))
        assertFalse(hasLaunchMarker(frame("X" + marker.drop(1)).inputStream()))
        assertFalse(hasLaunchMarker(frame(marker + "extra").inputStream()))
        assertFalse(hasLaunchMarker(frame("").inputStream()))
        assertFalse(hasLaunchMarker(frame(marker.take(4)).inputStream()))
    }
}
