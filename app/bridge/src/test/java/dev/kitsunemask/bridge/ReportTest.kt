package dev.kitsunemask.bridge

import org.junit.Assert.*
import org.junit.Test

class ReportTest {
    @Test fun noPortOrCodeCanSupplyAnEndpointOrCommand() {
        for (port in listOf("127.0.0.1:4567", "1234 ", "-1080", "5555\n", "65536", "123", "٨٠٨٠"))
            assertNull(wirelessPort(port))
        assertEquals(1024, wirelessPort("1024"))
        assertEquals(65535, wirelessPort("65535"))
        assertTrue(validPairingCode("012345"))
        assertFalse(validPairingCode("1234567"))
        assertFalse(validPairingCode("12345;"))
    }

    @Test fun oneReportFromShellPerVisibleRequest() {
        val window = ReceiptWindow()
        assertFalse(window.consume(1000, 2000))
        window.open(1000)
        assertFalse(window.consume(2000, 0))
        assertFalse(window.consume(2000, 10101))
        assertTrue(window.consume(60999, 2000))
        assertFalse(window.consume(60999, 2000))
        window.open(1000)
        assertFalse(window.consume(61000, 2000))
        window.open(9000)
        assertFalse(window.consume(8999, 2000))
        window.close()
        assertFalse(window.consume(9001, 2000))
    }

    @Test fun reportsHandleCrLfAndMissingProperties() {
        val fields = parseShellReport("1\r\ngreen\r\ntrue\r\nfalse\r\n\r\n_a\r\nerofs\r\nKITSUNE_END\r\n")
        assertEquals(Report(true, "green", "erofs", true, false, null, "_a"), fields)
    }

    @Test fun dropUnrecognizedValues() {
        val fields = parseShellReport("2\nprivate\n-\nunknown\nX\n_b;\nunsafe\nKITSUNE_END\n")
        assertEquals(Report(null, null, null, null, null, null, null), fields)
    }

    @Test(expected = IllegalArgumentException::class)
    fun refuseTruncation() { parseShellReport("1\ngreen\n") }

    @Test(expected = IllegalArgumentException::class)
    fun refuseExtraFields() { parseShellReport("1\ngreen\n1\ntrue\nfalse\n_b\next4\nextra\nKITSUNE_END\n") }
}
