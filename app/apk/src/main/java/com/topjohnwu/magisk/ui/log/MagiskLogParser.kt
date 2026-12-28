package com.topjohnwu.magisk.ui.log

import com.topjohnwu.magisk.core.repository.LogSnapshot
import com.topjohnwu.magisk.core.repository.LogSource
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class MagiskLogEntry(
    val timestamp: String = "",
    val pid: Int = 0,
    val tid: Int = 0,
    val level: Char = 'I',
    val message: String = "",
    val isParsed: Boolean = false,
) {
    fun matches(query: String): Boolean =
        query.isBlank() || message.contains(query, ignoreCase = true) ||
            isParsed && (timestamp.contains(query) || pid.toString().contains(query) ||
                tid.toString().contains(query) || level.toString().equals(query, ignoreCase = true))

    fun asLogLine(): String =
        if (isParsed) "$timestamp  $pid  $tid $level  $message" else message
}

object MagiskLogParser {
    // Magisk file: MM-DD HH:MM:SS.mmm  PID  TID LEVEL : message
    private val fileLine = Regex(
        """(\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\.\d{3})\s+(\d+)\s+(\d+)\s+([VDIWEF])\s+(?::\s*)?(.*)"""
    )

    // Read logcat in epoch time, so filtering is independent of locale, year and time zone.
    private val bufferLine = Regex(
        """\s*(\d{1,12})\.(\d{3})\s+(\d+)\s+(\d+)\s+([VDIWEFS])\s+(.*)"""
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
                // logcat threadtime prefixes every line, including multiline messages.
                // Don't show an old line if this device didn't supply a usable timestamp.
                val match = bufferLine.matchEntire(line) ?: continue
                hasTimestamps = true
                val (seconds, millis, pid, tid, level, message) = match.destructured
                val time = seconds.toLong() * 1000 + millis.toLong()
                if (time > snapshot.clearedThrough) {
                    add(MagiskLogEntry(
                        display.format(Date(time)), pid.toIntOrNull() ?: 0,
                        tid.toIntOrNull() ?: 0, level.first(), message, true,
                    ))
                }
            }
            check(!hasRows || hasTimestamps)
        }
    }

    fun parse(raw: String): List<MagiskLogEntry> {
        val result = mutableListOf<MagiskLogEntry>()
        for (line in raw.lineSequence()) {
            if (line.isBlank()) continue
            val match = fileLine.matchEntire(line)
            if (match != null) {
                val (time, pid, tid, level, message) = match.destructured
                result.add(MagiskLogEntry(
                    time, pid.toIntOrNull() ?: 0, tid.toIntOrNull() ?: 0, level.first(), message, true,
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
