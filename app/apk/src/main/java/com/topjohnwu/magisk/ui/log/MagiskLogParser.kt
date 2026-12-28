package com.topjohnwu.magisk.ui.log

import com.topjohnwu.magisk.core.repository.LogSnapshot
import com.topjohnwu.magisk.core.repository.LogSource
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Calendar
import java.util.Locale

data class MagiskLogEntry(
    val timestamp: String = "",
    val pid: Int = 0,
    val tid: Int = 0,
    val level: Char = 'I',
    val message: String = "",
    val isParsed: Boolean = false,
    val timeMs: Long? = null,
) {
    fun matches(query: String): Boolean =
        query.isBlank() || message.contains(query, ignoreCase = true) ||
            isParsed && (timestamp.contains(query) || pid.toString().contains(query) ||
                tid.toString().contains(query) || level.toString().equals(query, ignoreCase = true))

    fun asLogLine(): String =
        if (isParsed) "$timestamp  $pid  $tid $level  $message" else message
}

internal enum class LogLevel(val levels: String = "") {
    ALL, ERROR("EF"), WARNING("W"), INFO("I"), DEBUG("VD"), UNKNOWN;

    fun accepts(row: MagiskLogEntry): Boolean = when (this) {
        ALL -> true
        UNKNOWN -> !row.isParsed || row.level !in "VDIWEF"
        else -> row.isParsed && row.level in levels
    }
}

internal enum class LogPeriod(val minutes: Long = 0) {
    ALL, QUARTER(15), HOUR(60), DAY(1440), UNKNOWN;

    fun accepts(row: MagiskLogEntry, now: Long) = when (this) {
        ALL -> true
        UNKNOWN -> row.timeMs == null
        else -> row.timeMs != null && row.timeMs in (now - minutes * 60_000)..now
    }
}

object MagiskLogParser {
    // Magisk file: MM-DD HH:MM:SS.mmm  PID  TID LEVEL : message
    private val fileLine = Regex(
        """(\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\.\d{3})\s+(\d+)\s+(\d+)\s+([A-Z?])\s+(?::\s*)?(.*)"""
    )

    // Read logcat in epoch time, so filtering is independent of locale, year and time zone.
    private val bufferLine = Regex(
        """\s*(\d{1,12})\.(\d{3})\s+(\d+)\s+(\d+)\s+([A-Z?])\s+(.*)"""
    )

    fun parse(snapshot: LogSnapshot): List<MagiskLogEntry> {
        if (snapshot.source == LogSource.MAGISK_FILE) return parse(snapshot.text)
        val display = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT)
        return buildList {
            var hasRows = false
            var hasTimestamps = false
            for (line in snapshot.text.lineSequence()) {
                if (line.isBlank() || line.startsWith("--------- ")) continue
                hasRows = true
                // Without a timestamp a row cannot be proven newer than a local clear.
                val match = bufferLine.matchEntire(line)
                if (match == null) {
                    if (snapshot.clearedThrough == 0L) add(MagiskLogEntry(message = line))
                    continue
                }
                hasTimestamps = true
                val (seconds, millis, pid, tid, level, message) = match.destructured
                val time = seconds.toLong() * 1000 + millis.toLong()
                if (time > snapshot.clearedThrough) {
                    add(MagiskLogEntry(
                        display.format(Date(time)), pid.toIntOrNull() ?: 0,
                        tid.toIntOrNull() ?: 0, level.first(), message, true, time,
                    ))
                }
            }
            check(!hasRows || hasTimestamps)
        }
    }

    fun parse(raw: String, now: Long = System.currentTimeMillis()): List<MagiskLogEntry> {
        val result = mutableListOf<MagiskLogEntry>()
        // The text file omits the year. In January, December entries belong to the previous year.
        val year = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.YEAR)
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT).apply { isLenient = false }
        fun epoch(time: String): Long? = try {
            val stamp = format.parse("$year-$time")?.time
            if (stamp != null && stamp > now + 86_400_000L) format.parse("${year - 1}-$time")?.time else stamp
        } catch (_: java.text.ParseException) {
            null
        }
        for (line in raw.lineSequence()) {
            if (line.isBlank()) continue
            val match = fileLine.matchEntire(line)
            if (match != null) {
                val (time, pid, tid, level, message) = match.destructured
                result.add(MagiskLogEntry(
                    time, pid.toIntOrNull() ?: 0, tid.toIntOrNull() ?: 0, level.first(), message, true, epoch(time),
                ))
            } else if (result.lastOrNull()?.isParsed == true) {
                val prev = result.last()
                result[result.lastIndex] = prev.copy(message = prev.message + "\n" + line.trimEnd())
            } else {
                result.add(MagiskLogEntry(message = line.trimEnd()))
            }
        }
        return result
    }
}
