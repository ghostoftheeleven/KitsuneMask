package dev.kitsunemask.bridge.service

import java.util.UUID

internal const val HISTORY_LIMIT = 128
private const val CURSOR_LIMIT = 8

/** Public facts about an access decision, never an input to GrantBook. */
internal enum class AccessAction(val wire: String) {
    REQUESTED("request"),
    GRANTED("allow"),
    DECLINED("decline"),
    BLOCKED("block"),
    REVOKED("revoke"),
    UNBLOCKED("unblock"),
    EXPIRED("expire"),
    TIMED_OUT("timeout"),
    INVALIDATED("invalidate"),
    NOT_GRANTED("failed"),
}

internal data class PermissionEvent(
    val time: Long,
    val pkg: String,
    val mode: ServiceMode,
    val action: AccessAction,
    val durationMs: Long = 0L,
) {
    // All fields have restricted alphabets. Neither caller-supplied labels nor command data
    // are serialized. Use stable keys so a new release can still read previous decisions.
    fun encode(): String = listOf(time, pkg, mode.wire, action.wire, durationMs).joinToString("\t")

    companion object {
        fun decode(line: String): PermissionEvent? {
            if (line.length > 330) return null
            val parts = line.split('\t')
            if (parts.size != 5) return null
            val time = parts[0].toLongOrNull()?.takeIf { it > 0 } ?: return null
            val pkg = parts[1].takeIf(ServicePolicy::validPackageName) ?: return null
            val mode = ServiceMode.entries.find { it.wire == parts[2] } ?: return null
            val action = AccessAction.entries.find { it.wire == parts[3] } ?: return null
            val duration = parts[4].toLongOrNull() ?: return null
            if (duration != 0L && (action != AccessAction.GRANTED || !ServicePolicy.validDuration(duration))) {
                return null
            }
            return PermissionEvent(time, pkg, mode, action, duration)
        }
    }
}

/**
 * The standalone service buffers decisions until the manager has durably saved them.
 * Accessed under ShizukuServiceCore's existing lock. Each prompt produces one event even
 * when several client processes share it. The cursor identifies only a batch position.
 */
internal class PermissionEvents(private val mode: ServiceMode) {
    private val instance = UUID.randomUUID().toString()
    private var sequence = 0L
    private val pending = ArrayDeque<Pair<String, PermissionEvent>>()

    fun record(action: AccessAction, pkg: String, durationMs: Long = 0L) {
        if (pending.size == HISTORY_LIMIT) pending.removeFirst()
        val event = PermissionEvent(System.currentTimeMillis(), pkg, mode, action, durationMs)
        pending.addLast("$instance:${++sequence}" to event)
    }

    fun pendingAfter(cursor: String?): PermissionBatch? {
        if (pending.isEmpty()) return null
        val own = cursor?.split(',')?.firstOrNull { it.startsWith("$instance:") }
        val acknowledged = pending.indexOfFirst { it.first == own }
        repeat(acknowledged + 1) { pending.removeFirst() }
        val last = pending.lastOrNull() ?: return null
        return PermissionBatch(last.first, pending.map { it.second })
    }
}

/** Chronological order is independent of changes to the device's wall clock. */
internal data class PermissionBatch(
    val cursor: String = "",
    val rows: List<PermissionEvent> = emptyList(),
) {
    fun append(next: PermissionBatch): PermissionBatch {
        val known = cursor.split(',')
        if (next.cursor in known || next.rows.isEmpty()) return this
        // A service may reconnect after a switch, before receiving its last acknowledgment.
        // Keep only its latest position and bound the number of remembered service processes.
        val instance = next.cursor.substringBefore(':')
        val retained = known.filter { it.isNotEmpty() && it.substringBefore(':') != instance }
        val positions = (retained + next.cursor).takeLast(CURSOR_LIMIT).joinToString(",")
        return PermissionBatch(positions, (rows + next.rows).takeLast(HISTORY_LIMIT))
    }

    // Retain the acknowledged position on clear, including across a manager restart.
    fun cleared() = copy(rows = emptyList())

    companion object {
        private val cursorPattern = Regex("[0-9a-f-]{36}:[0-9]{1,19}")

        fun decode(cursor: String?, lines: List<String>, fromDisk: Boolean = false): PermissionBatch? {
            if (cursor == null || cursor.length > 57 * CURSOR_LIMIT || lines.size > HISTORY_LIMIT) return null
            val positions = cursor.split(',')
            if (positions.size > (if (fromDisk) CURSOR_LIMIT else 1) || positions.any { !cursorPattern.matches(it) }) {
                return null
            }
            val rows = lines.map { PermissionEvent.decode(it) ?: return null }
            return PermissionBatch(cursor, rows)
        }
    }
}
