package dev.kitsunemask.bridge.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionEventsTest {
    private val pkg = "test.app"
    private val uid = 10123
    private val events = PermissionEvents(ServiceMode.ADB)

    @Test fun coalescedRequestsHaveOnePromptAndOneTimeout() {
        val prompts = PromptBook(events)
        val id = prompts.add(uid, pkg, "Label", 100, 11, 0)
        assertEquals(id, prompts.add(uid, pkg, "Label", 101, 12, 100))
        val deadline = ServicePolicy.PROMPT_TIMEOUT_MS
        assertTrue(prompts.expire(deadline - 1).isEmpty())
        assertEquals(2, prompts.expire(deadline).single().requesters.size)
        assertTrue(prompts.expire(deadline + 1).isEmpty())
        assertEquals(
            listOf(AccessAction.REQUESTED, AccessAction.TIMED_OUT),
            events.pendingAfter(null)!!.rows.map { it.action },
        )
    }

    @Test fun fullPromptQueueDoesNotInventUserDenial() {
        val prompts = PromptBook(events)
        repeat(ServicePolicy.MAX_PROMPTS) {
            prompts.add(uid + it, "test.app$it", "App", it + 1, 1, 0L)
        }
        assertEquals(-1, prompts.add(uid + ServicePolicy.MAX_PROMPTS, pkg, "App", 1, 1, 0L))
        assertEquals(AccessAction.NOT_GRANTED, events.pendingAfter(null)!!.rows.last().action)
    }

    @Test fun timedGrantRecordsDurationAndExactlyOneExpiryWithoutLabel() {
        val grants = GrantBook(events)
        val duration = 300_000L
        grants.allow(uid, pkg, "Label\nprivate", 15L, duration, 123L)
        assertTrue(grants.expire(14 + duration).isEmpty())
        assertEquals(listOf(uid), grants.expire(15 + duration))
        assertTrue(grants.expire(16 + duration).isEmpty())
        assertFalse(grants.revoke(uid))
        val rows = events.pendingAfter(null)!!.rows
        assertEquals(listOf(AccessAction.GRANTED, AccessAction.EXPIRED), rows.map { it.action })
        assertEquals(duration, rows.first().durationMs)
        assertTrue(rows.all { it.mode == ServiceMode.ADB && it.pkg == pkg })
        assertTrue(rows.none { it.encode().contains("private") })
        assertEquals(rows, rows.map { PermissionEvent.decode(it.encode()) })
    }

    @Test fun missingGrantDoesNotRecordARevocationAndDenialsCanBeRemoved() {
        val grants = GrantBook(events)
        assertFalse(grants.revoke(uid))
        assertNull(events.pendingAfter(null))
        grants.allow(uid, pkg, "Label", 10L, 0L, 123L)
        grants.revoke(uid)
        grants.deny(uid, pkg, "Label", 20L, 123L)
        grants.revoke(uid)
        grants.allow(uid, pkg, "Label", 30L, 0L, 123L)
        grants.revoke(uid, invalidated = true)
        assertEquals(
            listOf(
                AccessAction.GRANTED, AccessAction.REVOKED,
                AccessAction.BLOCKED, AccessAction.UNBLOCKED,
                AccessAction.GRANTED, AccessAction.INVALIDATED,
            ),
            events.pendingAfter(null)!!.rows.map { it.action },
        )
    }

    @Test fun clearSurvivesManagerRestartWithoutReplayingUnacknowledgedBatch() {
        val grants = GrantBook(events)
        grants.allow(uid, pkg, "App", 10L, 0L, 123L)
        val batch = events.pendingAfter(null)!!
        val saved = PermissionBatch().append(batch)
        assertSame(saved, saved.append(batch))
        val cleared = saved.cleared()
        assertTrue(cleared.rows.isEmpty())
        assertTrue(grants.isAllowed(uid, pkg, 11L, 123L))
        assertFalse(GrantBook().isAllowed(uid, pkg, 11L, 123L))
        val loaded = PermissionBatch.decode(cleared.cursor, emptyList(), fromDisk = true)!!
        assertSame(loaded, loaded.append(batch))
        grants.revoke(uid)
        val next = events.pendingAfter(loaded.cursor)!!
        assertEquals(AccessAction.REVOKED, loaded.append(next).rows.single().action)
        assertNull(events.pendingAfter(next.cursor))
    }

    @Test fun switchingServiceInstancesDoesNotBringBackClearedEvents() {
        events.record(AccessAction.REQUESTED, pkg)
        val other = PermissionEvents(ServiceMode.ROOT)
        other.record(AccessAction.REQUESTED, "other.app")
        val saved = PermissionBatch().append(events.pendingAfter(null)!!)
        val cleared = saved.append(other.pendingAfter(saved.cursor)!!).cleared()
        val loaded = PermissionBatch.decode(cleared.cursor, emptyList(), fromDisk = true)!!
        assertNull(events.pendingAfter(loaded.cursor))
        assertNull(other.pendingAfter(loaded.cursor))
        other.record(AccessAction.DECLINED, "other.app")
        val resumed = loaded.append(other.pendingAfter(loaded.cursor)!!)
        assertEquals(ServiceMode.ROOT, resumed.rows.single().mode)
        assertEquals(AccessAction.DECLINED, resumed.rows.single().action)
    }

    @Test fun serviceAndLocalHistoryBothDropOnlyTheOldestRowsAtCapacity() {
        repeat(HISTORY_LIMIT + 5) { events.record(AccessAction.REQUESTED, "test.app$it") }
        val batch = events.pendingAfter(null)!!
        assertEquals(HISTORY_LIMIT, batch.rows.size)
        assertEquals("test.app5", batch.rows.first().pkg)
        events.record(AccessAction.DECLINED, pkg)
        val saved = batch.append(events.pendingAfter(batch.cursor)!!)
        assertEquals(HISTORY_LIMIT, saved.rows.size)
        assertEquals("test.app6", saved.rows.first().pkg)
        assertEquals(AccessAction.DECLINED, saved.rows.last().action)
    }

    @Test fun codecRejectsInvalidActionsModesDurationsAndUnexpectedFields() {
        val row = PermissionEvent(1L, pkg, ServiceMode.ADB, AccessAction.REQUESTED)
        val badRows = listOf(
            row.copy(time = 0L), row.copy(pkg = "invalid"), row.copy(pkg = "$pkg\nsecret"),
            row.copy(durationMs = 300_000L), row.copy(action = AccessAction.GRANTED, durationMs = -1),
        )
        for (invalid in badRows) assertNull(PermissionEvent.decode(invalid.encode()))
        assertNull(PermissionEvent.decode(row.encode().replace("adb", "unknown")))
        assertNull(PermissionEvent.decode(row.encode().replace("request", "unknown")))
        assertNull(PermissionEvent.decode(row.encode() + "\textra"))
        assertNull(PermissionBatch.decode(null, emptyList()))
        assertNull(PermissionBatch.decode("not-a-cursor", listOf(row.encode())))
        events.record(row.action, pkg)
        val cursor = events.pendingAfter(null)!!.cursor
        assertNull(PermissionBatch.decode(cursor, List(HISTORY_LIMIT + 1) { row.encode() }))
    }

    @Test fun promptTargetIsBoundToCurrentServiceAndDeadline() {
        val snapshot = ServiceUiState(
            running = true,
            mode = ServiceMode.ADB,
            serverPid = 7,
            prompts = listOf(PromptView(1, uid, pkg, "App", 20L)),
        )
        assertTrue(snapshot.matchesServer(7))
        assertFalse(snapshot.matchesServer(0))
        assertFalse(snapshot.copy(running = false).matchesServer(7))
        assertTrue(snapshot.matchesPrompt(1, 7, 19L))
        assertFalse(snapshot.matchesPrompt(1, 7, 20L))
        assertFalse(snapshot.matchesPrompt(2, 7, 19L))
        assertFalse(snapshot.copy(serverPid = 8).matchesPrompt(1, 7, 19L))
    }
}
