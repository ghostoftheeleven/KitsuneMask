package com.topjohnwu.magisk.ui.superuser

import com.topjohnwu.magisk.core.model.su.SuPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PolicyOverviewTest {
    private val now = 2_147_483_600L

    private fun policy(uid: Int, decision: Int = SuPolicy.ALLOW, until: Long = 0L) =
        PolicyItem(uid, "test.pkg$uid", "Test $uid", false, decision, true, true, until)

    @Test
    fun duplicateUidCountsOnceButShowsEveryPackage() {
        val first = policy(10010, until = now + 60).copy(isSharedUid = true)
        val second = first.copy(packageName = "test.other")
        val overview = PolicyOverview(listOf(first, second), now)
        PolicyFilter.entries.forEach { filter ->
            assertEquals(1, overview.count(filter))
            assertEquals(listOf(first, second), overview.rows(filter))
        }
    }

    @Test
    fun onlyKnownGrantsAppearAsAllowed() {
        val permanent = policy(10001)
        val temporary = policy(10002, SuPolicy.RESTRICT, now + 300)
        val rows = listOf(
            permanent, temporary, policy(10003, SuPolicy.DENY, now + 300),
            policy(10004, SuPolicy.QUERY), policy(10005, 42, now + 60)
        )
        val overview = PolicyOverview(rows, now)
        assertTrue(rows.dropLast(1).all { it.isKnown })
        assertFalse(rows.last().isKnown)
        assertEquals(rows, overview.rows(PolicyFilter.ALL))
        assertEquals(listOf(permanent, temporary), overview.rows(PolicyFilter.ALLOWED))
        assertEquals(listOf(temporary), overview.rows(PolicyFilter.TEMPORARY))
    }

    @Test
    fun temporaryShowsNearestDeadlineFirstAndLeavesAllInOriginalOrder() {
        val later = policy(10001, until = now + 300)
        val soon = policy(10002, until = now + 60)
        val overview = PolicyOverview(listOf(later, soon), now)
        assertEquals(listOf(soon, later), overview.rows(PolicyFilter.TEMPORARY))
        assertEquals(listOf(later, soon), overview.rows(PolicyFilter.ALL))
    }

    @Test
    fun expiredAndMalformedRulesDisappearButAllStillShowsOtherPolicies() {
        val permanent = policy(10001)
        val rows = listOf(
            permanent, policy(10002, until = now), policy(10003, until = now - 1),
            policy(10004, until = -1), policy(10005, until = Long.MAX_VALUE)
        )
        val overview = PolicyOverview(rows, now)
        assertEquals(0, overview.count(PolicyFilter.TEMPORARY))
        assertEquals(listOf(permanent), overview.rows(PolicyFilter.ALL))
        assertEquals(listOf(permanent), overview.rows(PolicyFilter.ALLOWED))
    }

    @Test
    fun noPoliciesLeavesAllFiltersEmpty() {
        val overview = PolicyOverview(emptyList(), now)
        PolicyFilter.entries.forEach { filter ->
            assertEquals(0, overview.count(filter))
            assertTrue(overview.rows(filter).isEmpty())
        }
    }
}
