package com.topjohnwu.magisk.ui.superuser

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
}
