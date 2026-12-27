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
        assertEquals(listOf(1, 5, 10, 20, 30, 60, 0), GrantDuration.entries.map { it.minutes })
        assertEquals(2_147_484_200L, GrantDuration.TEN.deadline(now))
        assertEquals(0L, GrantDuration.ALWAYS.deadline(now))
        assertTrue(GrantDuration.isActive(0, now))
    }

    @Test
    fun shortDurationsPreserveTheTenMinuteDefault() {
        assertEquals(GrantDuration.TEN, GrantDuration.default)
        assertEquals(now + 60L, GrantDuration.ONE.deadline(now))
        assertEquals(now + 300L, GrantDuration.FIVE.deadline(now))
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
    fun rejectsEarlyLateOrObscuredConfirmations() {
        assertFalse(GrantConfirmation.canConfirm(-1L, 1500L, 1400L, false))
        assertFalse(GrantConfirmation.canConfirm(250L, 1500L, 249L, false))
        assertFalse(GrantConfirmation.canConfirm(250L, 1500L, 1249L, false))
        assertTrue(GrantConfirmation.canConfirm(250L, 1500L, 1250L, false))
        assertTrue(GrantConfirmation.canConfirm(250L, 1500L, 1499L, false))
        assertFalse(GrantConfirmation.canConfirm(250L, 1500L, 1499L, true))
        assertFalse(GrantConfirmation.canConfirm(250L, 1500L, 1500L, false))
        assertEquals(2, GrantConfirmation.secondsLeft(1500L, 499L))
        assertEquals(1, GrantConfirmation.secondsLeft(1500L, 500L))
        assertEquals(0, GrantConfirmation.secondsLeft(1500L, 2600L))
    }

    @Test
    fun requiresExactlyOneMatchingUidOwner() {
        val name = "test.owner"
        assertTrue(GrantConfirmation.isSolePackage(name, arrayOf(name)))
        assertFalse(GrantConfirmation.isSolePackage(name, arrayOf(name, "test.second")))
        assertFalse(GrantConfirmation.isSolePackage(name, arrayOf("test.replacement")))
        assertFalse(GrantConfirmation.isSolePackage(name, emptyArray()))
        assertFalse(GrantConfirmation.isSolePackage(name, null))
        assertFalse(GrantConfirmation.isSolePackage("", arrayOf("")))
    }

    @Test
    fun switchDirectionAndStaleCallbacks() {
        val restricted = PolicyItem(10081, "test.owner", "Owner", true, SuPolicy.RESTRICT, true, true, now)
        val full = restricted.copy(policyValue = SuPolicy.ALLOW)
        val denied = restricted.copy(policyValue = SuPolicy.DENY)
        assertEquals(SuPolicy.DENY, PolicyToggle.ACCESS.target(restricted))
        assertEquals(SuPolicy.DENY, PolicyToggle.ACCESS.target(full))
        assertEquals(SuPolicy.RESTRICT, PolicyToggle.RESTRICTION.target(full))
        assertEquals(SuPolicy.ALLOW, PolicyToggle.RESTRICTION.target(restricted))
        assertEquals(SuPolicy.ALLOW, PolicyToggle.ACCESS.target(denied))
        assertEquals(SuPolicy.ALLOW, PolicyToggle.ACCESS.target(denied.copy(policyValue = SuPolicy.QUERY)))
        assertEquals(null, PolicyToggle.RESTRICTION.target(denied))
        assertEquals(null, PolicyToggle.ACCESS.target(full.copy(policyValue = 99)))
        assertFalse(restricted.matchesRule(denied))
        assertFalse(restricted.matchesRule(restricted.copy(until = 0)))
        assertFalse(restricted.matchesRule(restricted.copy(packageName = "test.second")))
        assertFalse(restricted.matchesRule(restricted.copy(uid = 10082)))
        assertTrue(restricted.matchesRule(restricted.copy(logging = false)))
    }
}
