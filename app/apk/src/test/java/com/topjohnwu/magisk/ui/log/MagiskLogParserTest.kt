package com.topjohnwu.magisk.ui.log

import com.topjohnwu.magisk.core.repository.LogSnapshot
import com.topjohnwu.magisk.core.repository.LogSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MagiskLogParserTest {
    private val buffer = """
        --------- beginning of main
          1798761599.999  101  102 I Kitsune: before
        1798761600.000  101  103 W Kitsune: at cutoff
        unrecognised continuation
        1798761600.001  101  104 E Kitsune: after
    """.trimIndent()

    @Test
    fun clearIsInclusiveAndStillAppliesToReloadedRowsAcrossNewYear() {
        val snapshot = LogSnapshot(LogSource.MANAGER, buffer, 1798761600000L)
        val entry = MagiskLogParser.parse(snapshot).single()
        assertEquals("Kitsune: after", entry.message)
        assertEquals(101, entry.pid)
        assertEquals(104, entry.tid)
        assertEquals('E', entry.level)
        assertEquals(entry, MagiskLogParser.parse(snapshot.copy()).single())
        assertTrue(MagiskLogParser.parse(snapshot.copy(clearedThrough = 1798761600001L)).isEmpty())
    }

    @Test
    fun buffersHaveSeparateLocalCutoffsAndFileUsesNeither() {
        assertTrue(LogSource.MANAGER.cutoffKey != LogSource.MAGISK_BUFFER.cutoffKey)
        val snapshot = LogSnapshot(LogSource.MAGISK_BUFFER, buffer)
        assertEquals(3, MagiskLogParser.parse(snapshot).size)
        assertTrue(MagiskLogParser.parse(snapshot.copy(clearedThrough = Long.MAX_VALUE)).isEmpty())
        val file = LogSnapshot(LogSource.MAGISK_FILE, "12-31 23:59:59.999  8  9 I : started", Long.MAX_VALUE)
        assertEquals("started", MagiskLogParser.parse(file).single().message)
    }

    @Test
    fun emptyBuffersAndSeparatorsDoNotBecomeLogRows() {
        for (text in listOf("", " \n ", "--------- beginning of main\n--------- beginning of system")) {
            assertTrue(MagiskLogParser.parse(LogSnapshot(LogSource.MANAGER, text)).isEmpty())
        }
    }

    @Test(expected = IllegalStateException::class)
    fun anUnreadableBufferIsNotReportedAsAnEmptyLog() {
        MagiskLogParser.parse(LogSnapshot(LogSource.MANAGER, "logcat: permission denied"))
    }

    @Test
    fun searchAndExportUseOnlyMatchingEntriesIncludingTheirContinuations() {
        val entries = MagiskLogParser.parse(
            "banner\n01-01 01:02:03.004  32  33 W : Пример\n    details\n" +
                "01-01 01:02:03.005  42  43 I : unrelated\n"
        )
        assertEquals("banner", entries.first().asLogLine())
        assertFalse(entries.first().matches("0"))
        val match = entries.single { it.matches("приМЕР") }
        assertTrue(match.matches("DETAILS"))
        assertTrue(match.matches("01:02"))
        assertTrue(match.matches("32"))
        assertTrue(match.matches("33"))
        assertTrue(match.matches("w"))
        assertEquals("01-01 01:02:03.004  32  33 W  Пример\n    details", match.asLogLine())
    }
}
