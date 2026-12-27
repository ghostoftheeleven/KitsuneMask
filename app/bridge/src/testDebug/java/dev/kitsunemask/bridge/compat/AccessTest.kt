package dev.kitsunemask.bridge.compat

import org.junit.Assert.*
import org.junit.Test

class AccessTest {
    private val access = Access("example.client", 10087)

    @Test fun queuedRequestStartsItsOwnDelayAndRetainsOriginalExpiry() {
        val request = access.request(1, 200)!!
        assertFalse(request.canConfirm(10_000, -1))
        assertFalse(request.canConfirm(10_000, 199))
        assertFalse(request.canConfirm(10_999, 10_000))
        assertTrue(request.canConfirm(11_000, 10_000))
        assertFalse(request.canConfirm(60_200, 10_000))
        assertEquals(60, request.secondsLeft(200))
        assertEquals(1, request.secondsLeft(60_199))
        assertEquals(0, request.secondsLeft(60_200))
    }

    @Test fun separateDecisionsForTwoClients() {
        val other = Access("other.client", 10088)
        val first = access.request(3, 10)!!
        val second = other.request(3, 10)!!
        assertTrue(access.decide(first, true, 1100))
        assertFalse(other.decide(second, false, 1100))
        assertTrue(access.allowed(1200))
        assertFalse(other.allowed(1200))
        assertFalse(access.current!!.canConfirm(2200, 1100))
    }

    @Test fun requiresDecisionAndExpiresAtDeadline() {
        val request = access.request(37, 100)!!
        assertFalse(access.allowed(100))
        assertTrue(access.decide(request, true, 250))
        assertTrue(access.allowed(300249))
        assertFalse(access.allowed(300250))
        assertFalse(access.allowed(249))
    }

    @Test fun sameNumberDoesNotMakeOldPromptValid() {
        val old = access.request(42, 0)!!
        assertNull(access.request(44, 1))
        assertFalse(access.decide(old, false, 1))
        val next = access.request(42, 2)!!
        assertFalse(access.decide(old, true, 3))
        assertSame(next, access.current)
        assertFalse(access.allowed(3))
    }

    @Test fun expiredOrRevokedCannotBeReplayed() {
        val expired = access.request(5, 0)!!
        assertFalse(access.decide(expired, true, 60_000))
        assertNull(access.current)
        val current = access.request(5, 60_001)!!
        assertTrue(access.decide(current, true, 60_002))
        val grant = access.current!!
        access.revoke(grant)
        assertFalse(access.allowed(60_003))
        assertFalse(access.decide(current, true, 60_004))
        assertFalse(access.decide(grant, true, 60_004))
    }

    @Test fun anotherClientCannotAffectThePrompt() {
        val first = access.request(1, 0)!!
        val other = Access("other.client", 10088)
        val second = other.request(1, 0)!!
        assertFalse(other.decide(first, true, 1))
        assertTrue(access.decide(first, true, 1))
        assertFalse(other.allowed(2))
        assertSame(second, other.current)
        assertTrue(other.decide(second, true, 3))
        access.revoke(other.current!!)
        assertTrue(access.allowed(4))
    }
}
