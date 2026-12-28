package com.topjohnwu.magisk.ui.home

import com.topjohnwu.magisk.ui.Tab
import com.topjohnwu.magisk.ui.mainTabs
import dev.kitsunemask.bridge.service.GrantView
import dev.kitsunemask.bridge.service.PromptView
import dev.kitsunemask.bridge.service.ServiceMode
import dev.kitsunemask.bridge.service.ServiceUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuNavigationTest {
    @Test
    fun sectionsRespectCapabilitiesAndProfile() {
        assertEquals(listOf(Tab.HOME, Tab.SHIZUKU, Tab.MODULES, Tab.LOG, Tab.SETTINGS), mainTabs(true, false))
        assertEquals(Tab.entries, mainTabs(true, true))
        assertEquals(listOf(Tab.HOME, Tab.MODULES, Tab.SUPERUSER, Tab.LOG, Tab.SETTINGS), mainTabs(false, true))
    }

    @Test
    fun notificationSelectsExactlyOneRequestFromTheSameService() {
        val first = PromptView(5, 10001, "test.first", "First", 5100L)
        val second = PromptView(6, 10002, "test.second", "Second", 6100L)
        val state = ServiceUiState(true, ServiceMode.ADB, 500, prompts = listOf(first, second))
        assertEquals(first, state.promptFor(null))
        assertEquals(second, state.promptFor(PromptTarget(6, 500)))
        assertNull(state.promptFor(PromptTarget(7, 500)))
        assertNull(state.promptFor(PromptTarget(5, 499)))
        assertNull(state.copy(running = false).promptFor(null))
    }

    @Test
    fun filtersIncludeDeniedAndUnlistedAppsWithoutTransferringGrants() {
        val one = ClientAppInfo("test.alpha", "Client One", 10001)
        val two = ClientAppInfo("test.beta", "Client Two", 10002)
        val grant = GrantView(one.uid, one.pkg, one.label, false, null, 0)
        val stale = GrantView(two.uid, "test.old", "Old Name", true, null, 0)
        val entries = clientAccess(listOf(two, one), listOf(stale, grant))
        assertEquals(3, entries.size)
        assertTrue(entries.first().matches(" client ONE ", AccessFilter.ALLOWED))
        assertFalse(entries.first().matches("alpha", AccessFilter.OTHER))
        assertTrue(entries.single { it.app.pkg == stale.pkg }.matches("OLD", AccessFilter.OTHER))
        assertNull(entries.single { it.app.pkg == two.pkg }.grant)
        assertEquals(3, entries.count { it.matches("test.", AccessFilter.ALL) })
    }
}
