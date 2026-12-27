package com.topjohnwu.magisk.ui.component

import com.topjohnwu.magisk.core.model.SuAuthMode
import com.topjohnwu.magisk.core.model.SuAuthMode.BIOMETRIC
import com.topjohnwu.magisk.core.model.SuAuthMode.DISABLED
import com.topjohnwu.magisk.core.model.SuAuthMode.SYSTEM
import com.topjohnwu.magisk.core.model.SuAuthMode.UNAVAILABLE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BiometricAuthTest {
    private var mode = SYSTEM
    private val checks = mutableListOf<SuAuthMode>()
    private val callbacks = mutableListOf<(Boolean) -> Unit>()
    private val auth = BiometricAuth({ mode }) { requested, result ->
        checks.add(requested)
        callbacks.add(result)
    }

    @Test
    fun storedValuesPreserveBothHistoricalFormats() {
        assertEquals(DISABLED, SuAuthMode.fromStored(0))
        assertEquals(SYSTEM, SuAuthMode.fromStored(1))
        assertEquals(BIOMETRIC, SuAuthMode.fromStored(2))
        assertEquals(UNAVAILABLE, SuAuthMode.fromStored(-1))
        assertEquals(UNAVAILABLE, SuAuthMode.fromStored(3))
    }

    @Test
    fun disabledOnlySkipsPromptsForOrdinaryActions() {
        mode = DISABLED
        var actions = 0
        auth { actions++ }
        assertEquals(1, actions)
        assertTrue(checks.isEmpty())
        auth.changeMode(BIOMETRIC) { mode = BIOMETRIC }
        assertEquals(listOf(BIOMETRIC), checks)
        callbacks.single()(false)
        assertEquals(DISABLED, mode)
    }

    @Test
    fun biometricCannotBeDisabledByFallbackOrCancellation() {
        mode = BIOMETRIC
        auth.changeMode(DISABLED) { mode = DISABLED }
        assertEquals(listOf(BIOMETRIC), checks)
        callbacks.single()(false)
        callbacks.single()(true)
        assertEquals(BIOMETRIC, mode)
    }

    @Test
    fun changingMethodsVerifiesBothWithoutReusingAnEarlierCallback() {
        auth.changeMode(BIOMETRIC) { mode = BIOMETRIC }
        assertEquals(listOf(SYSTEM), checks)
        callbacks[0](true)
        callbacks[0](true)
        assertEquals(listOf(SYSTEM, BIOMETRIC), checks)
        assertEquals(SYSTEM, mode)
        callbacks[1](true)
        assertEquals(BIOMETRIC, mode)
    }

    @Test
    fun overlappingTapsDoNotReplaceThePendingAction() {
        var actions = 0
        auth { actions++ }
        auth { actions += 100 }
        callbacks.single()(true)
        callbacks.single()(true)
        assertEquals(1, actions)
    }

    @Test
    fun cancelledOrOutdatedActionsNeverRun() {
        var actions = 0
        auth { actions++ }
        auth.cancel()
        auth { actions++ }
        callbacks.first()(true)
        mode = BIOMETRIC
        callbacks.last()(true)
        assertEquals(0, actions)
    }

    @Test
    fun unreadableSettingsNeverDefaultToUnprotectedActions() {
        mode = UNAVAILABLE
        var actions = 0
        auth { actions++ }
        callbacks.single()(true)
        auth.changeMode(DISABLED) { mode = DISABLED }
        callbacks.last()(true)
        assertEquals(UNAVAILABLE, mode)
        assertEquals(0, actions)
    }
}
