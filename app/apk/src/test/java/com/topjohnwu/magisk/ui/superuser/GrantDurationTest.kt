package com.topjohnwu.magisk.ui.superuser

import com.topjohnwu.magisk.core.model.su.GrantConfirmation
import com.topjohnwu.magisk.core.model.su.GrantDuration
import com.topjohnwu.magisk.core.model.su.SuPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GrantDurationTest {
    private val now = 2_147_483_600L

    @Test
    fun legacyDurationsAndUnix2038() {
        assertEquals(listOf(10, 20, 30, 60, 0), GrantDuration.entries.map { it.minutes })
        assertEquals(2_147_484_200L, GrantDuration.TEN.deadline(now))
        assertEquals(0L, GrantDuration.ALWAYS.deadline(now))
        assertTrue(GrantDuration.isActive(0, now))
    }

    @Test
    fun noAccessAtDeadlineOrWithInvalidTimestamp() {
        assertFalse(GrantDuration.isActive(-1, now))
        assertFalse(GrantDuration.isActive(now, now))
        assertFalse(GrantDuration.isActive(now - 1, now))
        assertFalse(GrantDuration.isActive(Long.MAX_VALUE, now))
        assertTrue(GrantDuration.isActive(now + 1, now))
    }

    @Test
    fun editingPolicyDoesNotMakeItPermanent() {
        val deadline = GrantDuration.TWENTY.deadline(now)
        val policy = SuPolicy(10234, SuPolicy.RESTRICT, until = deadline)
        policy.logging = false
        policy.notification = false
        assertEquals(deadline, policy.toMap()["until"])
        assertEquals(SuPolicy.RESTRICT, policy.toMap()["policy"])
    }

    @Test(expected = ArithmeticException::class)
    fun integerOverflowCannotWrapToPermanent() {
        GrantDuration.TEN.deadline(Long.MAX_VALUE)
    }

    @Test
    fun usesLegacyTimeoutChoicesAndDefault() {
        val choices = listOf(10, 15, 20, 30, 45, 60)
        assertEquals(choices, GrantConfirmation.seconds)
        choices.forEach { assertEquals(it, GrantConfirmation.timeout(it)) }
        assertEquals(10, GrantConfirmation.timeout(0))
        assertEquals(10, GrantConfirmation.timeout(3600))
    }

    @Test
    fun rejectsLateOrObscuredConfirmations() {
        assertTrue(GrantConfirmation.canConfirm(1500L, 1499L, false))
        assertFalse(GrantConfirmation.canConfirm(1500L, 1499L, true))
        assertFalse(GrantConfirmation.canConfirm(1500L, 1500L, false))
        assertEquals(2, GrantConfirmation.secondsLeft(1500L, 499L))
        assertEquals(1, GrantConfirmation.secondsLeft(1500L, 500L))
        assertEquals(0, GrantConfirmation.secondsLeft(1500L, 2600L))
    }
}
