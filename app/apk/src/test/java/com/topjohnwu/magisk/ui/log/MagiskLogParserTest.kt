package com.topjohnwu.magisk.ui.log

import com.topjohnwu.magisk.core.repository.LogSnapshot
import com.topjohnwu.magisk.core.repository.LogSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MagiskLogParserTest {
    @Test fun combineTextLevelAndTimeAndKeepUnknownRowsSeparate() {
        val rows = MagiskLogParser.parse(LogSnapshot(LogSource.MANAGER, buffer))
        val now = 1798761600001L
        val errors = rows.filter { it.matches("kitsune") && LogLevel.ERROR.accepts(it) && LogPeriod.HOUR.accepts(it, now) }
        assertEquals("Kitsune: after", errors.single().message)
        assertFalse(LogPeriod.QUARTER.accepts(errors.single(), now + 900_001))
        assertTrue(LogPeriod.HOUR.accepts(errors.single(), now + 900_001))
        val unknown = MagiskLogParser.parse("banner\n13-45 01:02:03.004 1 1 X : unknown")
        assertTrue(unknown.all { LogLevel.UNKNOWN.accepts(it) && LogPeriod.UNKNOWN.accepts(it, now) })
        assertFalse(unknown.any(LogLevel.INFO::accepts))
    }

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
        val rows = MagiskLogParser.parse(snapshot)
        assertEquals(4, rows.size)
        assertEquals("unrecognised continuation", rows.single(LogLevel.UNKNOWN::accepts).asLogLine())
        assertEquals(3, MagiskLogParser.parse(snapshot.copy(clearedThrough = 1L)).size)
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
