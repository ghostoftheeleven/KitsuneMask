package com.topjohnwu.magisk.ui.home

import android.app.NotificationManager
import com.topjohnwu.magisk.core.R
import dev.kitsunemask.bridge.service.AccessAction
import dev.kitsunemask.bridge.service.GrantBook
import dev.kitsunemask.bridge.service.GrantView
import dev.kitsunemask.bridge.service.PermissionEvent
import dev.kitsunemask.bridge.service.ServiceMode
import dev.kitsunemask.bridge.service.ServiceUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuControlsTest {
    @Test
    fun channelImportanceAndAppPermissionRemainIndependent() {
        assertEquals(PairChannel.DISABLED, PairChannel.classify(false, NotificationManager.IMPORTANCE_HIGH))
        assertEquals(PairChannel.DISABLED, PairChannel.classify(false, null))
        assertFalse(PairChannel.classify(true, NotificationManager.IMPORTANCE_NONE).enabled)
        assertEquals(PairChannel.NOT_CREATED, PairChannel.classify(true, null))
        assertEquals(PairChannel.UNKNOWN, PairChannel.classify(true, NotificationManager.IMPORTANCE_UNSPECIFIED))
        for (level in NotificationManager.IMPORTANCE_MIN..NotificationManager.IMPORTANCE_DEFAULT) {
            val channel = PairChannel.classify(true, level)
            assertTrue(channel.enabled)
            assertEquals(R.string.km8_channel_quiet, pairChannelLabel(channel.name))
        }
        assertEquals(PairChannel.HIGH, PairChannel.classify(true, NotificationManager.IMPORTANCE_HIGH))
        assertEquals(R.string.km7_unknown, pairChannelLabel(null))
    }

    @Test
    fun reportExcludesExpiredDeniedAndStoppedGrants() {
        val grant = GrantView(10001, "test.app", "App", false, 500L, 0)
        val state = ServiceUiState(running = true, mode = ServiceMode.ADB, grants = listOf(
            grant, grant.copy(uid = 10002, deadline = null), grant.copy(uid = 10003, denied = true, deadline = null)
        ))
        assertEquals(2, state.activeGrantCount(499L))
        assertEquals(1, state.activeGrantCount(500L))
        assertEquals(0, state.copy(running = false).activeGrantCount(499L))
    }

    @Test fun accessCardOnlyShowsEventsForThisInstallation() {
        val app = ClientAppInfo("org.test", "Example", 10001, 200L)
        val event = PermissionEvent(201L, app.pkg, ServiceMode.ADB, AccessAction.GRANTED)
        assertTrue(app.includes(event))
        assertFalse(app.includes(event.copy(time = 199L)))
        assertFalse(app.includes(event.copy(pkg = "org.test.other")))
        assertFalse(app.copy(uid = 110001).includes(event))
        assertFalse(app.copy(installedAt = 0L).includes(event))
    }

    @Test
    fun runningLegacyAndMismatchedServicesNeedARestart() {
        val manager = 3110006
        val legacy = ServiceUiState(running = true, mode = ServiceMode.ADB, serverPid = 735)
        assertFalse(ServiceUiState().needsRestart(manager))
        assertTrue(legacy.needsRestart(manager))
        assertTrue(legacy.copy(serverVersion = 3110005).needsRestart(manager))
        assertTrue(legacy.copy(serverVersion = 3110007).needsRestart(manager))
        assertFalse(legacy.copy(serverVersion = manager).needsRestart(manager))
    }

    @Test
    fun restartingCannotChangeTheModeOfTheRunningServer() {
        assertFalse(restartAvailable(ServiceMode.ROOT, rootActive = false, canReconnect = true))
        assertFalse(restartAvailable(ServiceMode.ADB, rootActive = true, canReconnect = false))
        assertFalse(restartAvailable(null, rootActive = true, canReconnect = true))
        assertTrue(restartAvailable(ServiceMode.ROOT, rootActive = true, canReconnect = false))
        assertTrue(restartAvailable(ServiceMode.ADB, rootActive = false, canReconnect = true))
    }

    @Test
    fun tileOnlyStartsOnFreshExplicitClickAndRechecksAvailability() {
        val action = TileAction(time = 15L, reconnect = true)
        assertTrue(action.shouldStart(200L, running = false, ready = true))
        assertFalse(action.shouldStart(14L, running = false, ready = true))
        assertFalse(action.shouldStart(10_016L, running = false, ready = true))
        assertFalse(action.shouldStart(200L, running = true, ready = true))
        assertFalse(action.shouldStart(200L, running = false, ready = false))
        assertFalse(action.copy(reconnect = false).shouldStart(200L, running = false, ready = true))
    }

    @Test
    fun sortingByRecentUsesLastApiUseAndLocalDecisionsOnlyAsDisplayData() {
        val first = ClientAppInfo("test.alpha", "alpha", 10001)
        val next = ClientAppInfo("test.beta", "Beta", 10002, 400L)
        val last = ClientAppInfo("test.gamma", "Gamma", 10003)
        val apps = listOf(last, first, next)
        val grants = listOf(GrantView(last.uid, last.pkg, last.label, false, null, 0, 500L))
        val events = listOf(
            PermissionEvent(600L, next.pkg, ServiceMode.ADB, AccessAction.REVOKED),
            PermissionEvent(300L, next.pkg, ServiceMode.ADB, AccessAction.GRANTED),
            PermissionEvent(100L, last.pkg, ServiceMode.ROOT, AccessAction.REVOKED),
        )
        fun order(sort: ClientSort) = clientAccess(apps, grants, sort, events).map { it.app }
        assertEquals(listOf(first, next, last), order(ClientSort.NAME))
        assertEquals(listOf(last, first, next), order(ClientSort.ACCESS))
        assertEquals(listOf(next, last, first), order(ClientSort.RECENT))
        val sorted = clientAccess(apps, grants, ClientSort.RECENT, events)
        assertFalse(sorted.first().allowed)
        assertEquals(listOf(600L, 500L, 0L), sorted.map { it.activity })
        val reinstalled = next.copy(installedAt = 700L)
        assertEquals(0L, clientAccess(listOf(reinstalled), emptyList(), ClientSort.RECENT, events).single().activity)
        assertEquals(listOf(last), sorted.filter { it.matches("", AccessFilter.ALLOWED) }.map { it.app })
    }

    @Test
    fun activityIsBoundToCurrentGrantAndNeverExtendsIt() {
        val book = GrantBook()
        fun activity() = book.snapshot(502L) { 0 }.single().lastActiveAt
        book.allow(10001, "test.app", "App", 500L, 300_000L, 44L)
        book.recordUse(10001, "test.other", 501L, 44L, 1000L)
        book.recordUse(10001, "test.app", 501L, 45L, 1000L)
        assertEquals(0L, activity())
        book.recordUse(10001, "test.app", 502L, 44L, 1200L)
        assertEquals(1200L, activity())
        book.recordUse(10001, "test.app", 300_500L, 44L, 1500L)
        assertEquals(1200L, activity())
        assertFalse(book.isAllowed(10001, "test.app", 300_500L, 44L))
        book.revoke(10001)
        book.deny(10001, "test.app", "App", 502L, 44L)
        book.recordUse(10001, "test.app", 502L, 44L, 1600L)
        assertEquals(0L, activity())
    }
}
