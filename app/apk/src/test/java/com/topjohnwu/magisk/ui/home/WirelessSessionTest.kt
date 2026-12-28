package com.topjohnwu.magisk.ui.home

import com.topjohnwu.magisk.ui.home.WirelessEndpoint.CONNECT
import com.topjohnwu.magisk.ui.home.WirelessEndpoint.PAIR
import com.topjohnwu.magisk.ui.home.WirelessSession.Search
import com.topjohnwu.magisk.ui.home.WirelessSession.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WirelessSessionTest {
    private val session = WirelessSession(trySavedKey = false)

    @Test fun inAppCodeWaitsForLocalPairingAndConsumesOneSubmission() {
        val ports = mutableListOf<Int>()
        fun submit(id: Int, code: String) {
            assertEquals("000012", code)
            ports += requireNotNull(session.submit(id, code))
        }
        assertNull(session.codeRequest(::submit))
        session.discovered(CONNECT, 41001)
        assertNull(session.codeRequest(::submit))
        session.discovered(PAIR, 41002)
        val answer = requireNotNull(session.codeRequest(::submit))
        for (invalid in listOf("", "00123", "0000123", "1234 a", "１２３４５６")) answer(invalid)
        assertTrue(ports.isEmpty())
        answer("000012")
        answer("000012")
        assertEquals(listOf(41002), ports)
        assertNull(session.codeRequest(::submit))
        session.pairingFinished(true)
        assertEquals(41001, session.beginStart())
    }

    @Test fun closingTheSystemDialogInvalidatesTheFieldEvenWhenThePortIsReused() {
        session.discovered(PAIR, 41002)
        val old = requireNotNull(session.codeRequest { _, _ -> error("stale answer") })
        session.discovered(PAIR, null)
        old("123456")
        session.discovered(PAIR, 41002)
        old("123456")
        assertEquals(Step.CODE, session.step)
        val current = requireNotNull(session.codeRequest { id, code -> session.submit(id, code) })
        current("567890")
        assertEquals(Step.PAIRING, session.step)
        session.pairingFinished(false)
        assertNull(session.codeRequest { _, _ -> error("no prompt") })
        session.discovered(PAIR, 41003)
        current("567890")
        assertEquals(Step.CODE, session.step)
    }

    @Test fun networkDenialStaysActionableWhenNotificationsAreAlsoOff() {
        assertEquals(WirelessFailure.LOCAL_NETWORK,
            wirelessIssue(true, true, true, false, false, WirelessFailure.LOCAL_NETWORK))
        assertEquals(WirelessFailure.WIFI_OFFLINE,
            wirelessIssue(false, true, true, false, false, WirelessFailure.LOCAL_NETWORK))
        assertEquals(WirelessFailure.NOTIFICATIONS,
            wirelessIssue(true, true, true, false, true, WirelessFailure.LOCAL_NETWORK))
    }

    @Test fun inlineOnlySkipsTheNotificationGate() {
        val device = WirelessConditions(true, true, true, notifications = false, local = true)
        assertEquals(WirelessFailure.NOTIFICATIONS, device.issue(null))
        assertEquals(WirelessMode.RECONNECT_IN_APP, WirelessMode.forSavedKey(false))
        assertEquals(WirelessMode.RECONNECT, WirelessMode.forSavedKey(true))
        for (mode in listOf(WirelessMode.IN_APP, WirelessMode.RECONNECT_IN_APP)) {
            assertNull(device.issue(WirelessFailure.NOTIFICATIONS, mode))
            assertEquals(WirelessFailure.LOCAL_NETWORK, device.copy(local = false).issue(null, mode))
            assertEquals(WirelessFailure.WIFI_OFFLINE, device.copy(wifi = false).issue(null, mode))
            assertEquals(WirelessFailure.DEVELOPER_OFF, device.copy(developer = false).issue(null, mode))
            assertEquals(WirelessFailure.DEBUGGING_OFF, device.copy(debugging = false).issue(null, mode))
        }
        assertFalse(WirelessMode.IN_APP.reconnect)
        assertTrue(WirelessMode.RECONNECT_IN_APP.reconnect)
    }

    @Test fun liveConditionsOverrideStaleErrorsAndOfflineIsNotARejectedKey() {
        fun issue(wifi: Boolean?, dev: Boolean?, debug: Boolean?, prompts: Boolean, local: Boolean,
                  previous: WirelessFailure? = null) = wirelessIssue(wifi, dev, debug, prompts, local, previous)
        assertEquals(WirelessFailure.WIFI_OFFLINE, issue(false, true, false, true, true, WirelessFailure.SEARCH_TIMEOUT))
        assertEquals(WirelessFailure.DEVELOPER_OFF, issue(true, false, false, true, true))
        assertEquals(WirelessFailure.DEBUGGING_OFF, issue(true, true, false, true, true))
        assertEquals(WirelessFailure.NOTIFICATIONS, issue(true, true, true, false, true))
        assertEquals(WirelessFailure.LOCAL_NETWORK, issue(true, true, true, true, false))
        assertNull(issue(null, null, null, true, true, WirelessFailure.LOCAL_NETWORK))
        assertTrue(trySavedPairing(true, WirelessFailure.WIFI_OFFLINE))
        assertNull(issue(true, true, true, true, true, WirelessFailure.WIFI_OFFLINE))
        assertEquals(WirelessFailure.DEBUGGING_OFF, issue(true, true, false, true, true, WirelessFailure.WIFI_OFFLINE))
        assertEquals(WirelessFailure.LOCAL_NETWORK, issue(true, true, true, true, false, WirelessFailure.WIFI_OFFLINE))
    }

    @Test
    fun quickStartRequiresALocalKeyAndSkipsRejectedPairing() {
        assertFalse(trySavedPairing(false, null))
        assertTrue(trySavedPairing(true, null))
        for (error in WirelessFailure.entries) {
            assertFalse(trySavedPairing(false, error))
        }
        assertFalse(trySavedPairing(true, WirelessFailure.SAVED_REJECTED))
        assertFalse(trySavedPairing(true, WirelessFailure.SEARCH_TIMEOUT))
        assertFalse(trySavedPairing(true, WirelessFailure.PAIRING))
        assertFalse(trySavedPairing(true, WirelessFailure.CODE_TIMEOUT))
        assertTrue(trySavedPairing(true, WirelessFailure.SAVED_TIMEOUT))
        assertTrue(trySavedPairing(true, WirelessFailure.CONNECT_TIMEOUT))
    }

    @Test
    fun timeoutsIdentifyTheLastUnfinishedStep() {
        assertEquals(Search.PAIR, session.search)
        assertEquals(WirelessFailure.SEARCH_TIMEOUT, session.timeout)
        session.discovered(PAIR, 41002)
        assertEquals(WirelessFailure.CODE_TIMEOUT, session.timeout)
        session.submit(session.promptId, "000012")
        session.discovered(PAIR, null)
        assertEquals(WirelessFailure.PAIRING, session.timeout)
        session.pairingFinished(true)
        assertEquals(WirelessFailure.CONNECT_TIMEOUT, session.timeout)
        session.discovered(CONNECT, 41001)
        assertEquals(WirelessFailure.START, session.timeout)
        session.beginStart()
        assertEquals(WirelessFailure.START, session.timeout)
        session.commandSent()
        session.discovered(CONNECT, 42001)
        assertEquals(Step.CONFIRMING, session.step)
        assertEquals(WirelessFailure.CONFIRMATION, session.timeout)
        assertThrows(IllegalStateException::class.java) { session.beginStart() }
        assertThrows(IllegalStateException::class.java) { session.commandSent() }
    }

    @Test
    fun rejectedSavedKeyWaitsForANewPairingWithoutLooping() {
        val saved = WirelessSession(trySavedKey = true)
        assertEquals(Search.SAVED, saved.search)
        assertEquals(WirelessFailure.SAVED_TIMEOUT, saved.timeout)
        saved.discovered(CONNECT, 41001)
        saved.beginStart()
        saved.savedKeyRejected()
        saved.discovered(CONNECT, null)
        saved.discovered(CONNECT, 42001)
        assertEquals(Step.SEARCH, saved.step)
        assertEquals(Search.SAVED_REJECTED, saved.search)
        assertEquals(WirelessFailure.SAVED_REJECTED, saved.timeout)
        saved.discovered(PAIR, 41002)
        assertEquals(WirelessFailure.CODE_TIMEOUT, saved.timeout)
        saved.submit(saved.promptId, "123456")
        saved.pairingFinished(false)
        assertEquals(Search.PAIR_AGAIN, saved.search)
        assertEquals(WirelessFailure.PAIRING, saved.timeout)
    }

    @Test
    fun persistedFailureIgnoresUnknownValues() {
        assertNull(WirelessFailure.restore(null))
        assertNull(WirelessFailure.restore("unknown"))
        for (error in WirelessFailure.entries) {
            assertEquals(error, WirelessFailure.restore(error.name))
        }
    }

    @Test
    fun earlyConnectPortIsUsedOnlyAfterSuccessfulPairing() {
        session.discovered(CONNECT, 41001)
        assertEquals(Step.SEARCH, session.step)
        session.discovered(PAIR, 41002)
        assertEquals(Step.CODE, session.step)
        assertEquals(41002, session.submit(session.promptId, "012345"))
        assertEquals(Step.PAIRING, session.step)
        session.discovered(PAIR, null)
        session.pairingFinished(true)
        assertTrue(session.paired)
        assertEquals(Step.START, session.step)
        assertEquals(41001, session.beginStart())
        assertEquals(Step.STARTING, session.step)
    }

    @Test
    fun pairingFirstWaitsForConnectEvenIfPairingIsAdvertisedAgain() {
        session.discovered(PAIR, 41002)
        val first = session.promptId
        assertEquals(41002, session.submit(first, "123456"))
        session.pairingFinished(true)
        session.discovered(PAIR, 41003)
        assertNull(session.submit(first, "123456"))
        assertNull(session.submit(session.promptId, "123456"))
        assertEquals(Step.WAIT_CONNECT, session.step)
        session.discovered(CONNECT, 41004)
        assertEquals(41004, session.beginStart())
    }

    @Test
    fun lostConnectPortCannotBeUsedAfterPairing() {
        session.discovered(PAIR, 41002)
        session.submit(session.promptId, "123456")
        session.discovered(CONNECT, 41001)
        session.discovered(CONNECT, null)
        session.pairingFinished(true)
        assertEquals(Step.WAIT_CONNECT, session.step)
        assertThrows(IllegalStateException::class.java) { session.beginStart() }
        session.discovered(CONNECT, 41003)
        assertEquals(41003, session.beginStart())
    }

    @Test
    fun onlyCurrentPromptCanSubmitAndOnlyOnce() {
        session.discovered(PAIR, 41002)
        val first = session.promptId
        session.discovered(PAIR, 41002)
        assertEquals(first, session.promptId)
        session.discovered(PAIR, null)
        assertEquals(Step.SEARCH, session.step)
        assertNull(session.submit(first, "123456"))
        session.discovered(PAIR, 41002)
        val second = session.promptId
        assertNotEquals(first, second)
        assertNull(session.submit(first, "123456"))
        session.discovered(PAIR, 41003)
        assertNull(session.submit(second, "123456"))
        assertEquals(41003, session.submit(session.promptId, "123456"))
        assertNull(session.submit(session.promptId, "123456"))
        assertEquals(Step.PAIRING, session.step)
    }

    @Test
    fun invalidCodeDoesNotConsumePromptAndLeadingZerosAreValid() {
        session.discovered(PAIR, 41002)
        val id = session.promptId
        for (invalid in listOf("", "12345", "1234567", "12345a", "123 56", "１２３４５６", "12345\n")) {
            assertNull(session.submit(id, invalid))
            assertEquals(Step.CODE, session.step)
        }
        assertEquals(41002, session.submit(id, "000012"))
    }

    @Test
    fun failedPairingRequiresNewPromptAndDoesNotUseSavedKey() {
        val saved = WirelessSession(trySavedKey = true)
        saved.discovered(PAIR, 41002)
        saved.discovered(CONNECT, 41001)
        saved.beginStart()
        saved.savedKeyRejected()
        assertEquals(Step.CODE, saved.step)
        val id = saved.promptId
        saved.submit(id, "123456")
        saved.pairingFinished(false)
        assertFalse(saved.paired)
        assertEquals(Step.SEARCH, saved.step)
        saved.discovered(PAIR, 41002)
        assertNull(saved.submit(id, "123456"))
        assertEquals(41002, saved.submit(saved.promptId, "654321"))
        saved.pairingFinished(true)
        assertEquals(41001, saved.beginStart())
    }

    @Test fun leftoverPairingDialogCannotReplaceExplicitReconnect() {
        val saved = WirelessSession(trySavedKey = true)
        saved.discovered(PAIR, 41002)
        assertEquals(Step.SEARCH, saved.step)
        assertNull(saved.codeRequest { _, _ -> error("no prompt during reconnect") })
        saved.discovered(CONNECT, 41001)
        assertEquals(41001, saved.beginStart())
        saved.commandSent()
        assertEquals(Step.CONFIRMING, saved.step)
        assertNull(saved.submit(saved.promptId, "000012"))
    }

    @Test fun onlyAnOperationAlreadyInFlightCanFinishAfterSearchExpires() {
        assertFalse(session.operationInFlight)
        session.discovered(PAIR, 41002)
        assertFalse(session.operationInFlight)
        session.submit(session.promptId, "000012")
        assertTrue(session.operationInFlight)
        session.pairingFinished(true)
        assertFalse(session.operationInFlight)
        session.discovered(CONNECT, 41001)
        session.beginStart()
        assertTrue(session.operationInFlight)
        session.commandSent()
        assertTrue(session.operationInFlight)
    }

    @Test
    fun failureKeepsNewPairingAnnouncementReceivedDuringAttempt() {
        session.discovered(PAIR, 41002)
        val first = session.promptId
        session.submit(first, "123456")
        session.discovered(PAIR, 41003)
        val second = session.promptId
        assertNull(session.submit(second, "654321"))
        session.pairingFinished(false)
        assertEquals(Step.CODE, session.step)
        assertNull(session.submit(first, "123456"))
        assertEquals(41003, session.submit(second, "654321"))
    }

    @Test
    fun failureKeepsNewPromptEvenWhenAndroidReusesThePort() {
        session.discovered(PAIR, 41002)
        val first = session.promptId
        session.submit(first, "123456")
        session.discovered(PAIR, null)
        session.discovered(PAIR, 41002)
        val second = session.promptId
        session.pairingFinished(false)
        assertEquals(Step.CODE, session.step)
        assertNull(session.submit(first, "123456"))
        assertEquals(41002, session.submit(second, "654321"))
    }

    @Test
    fun savedKeyStartsOnceAndRejectionReturnsToDiscovery() {
        val saved = WirelessSession(trySavedKey = true)
        saved.discovered(CONNECT, 41001)
        assertEquals(Step.START, saved.step)
        assertEquals(41001, saved.beginStart())
        saved.discovered(CONNECT, 41003)
        assertEquals(Step.STARTING, saved.step)
        assertThrows(IllegalStateException::class.java) { saved.beginStart() }
        saved.savedKeyRejected()
        assertEquals(Step.SEARCH, saved.step)
        saved.discovered(CONNECT, 41003)
        assertEquals(Step.SEARCH, saved.step)
        saved.discovered(PAIR, 41002)
        assertEquals(Step.CODE, saved.step)
        saved.submit(saved.promptId, "123456")
        saved.pairingFinished(true)
        assertEquals(41003, saved.beginStart())
    }

    @Test
    fun pairingPromptWaitsForSavedKeyAttemptToFinish() {
        val saved = WirelessSession(trySavedKey = true)
        saved.discovered(CONNECT, 41001)
        saved.beginStart()
        saved.discovered(PAIR, 41002)
        assertEquals(Step.STARTING, saved.step)
        saved.savedKeyRejected()
        assertEquals(Step.CODE, saved.step)
        assertEquals(41002, saved.submit(saved.promptId, "000000"))
    }

    @Test
    fun discoveryAcceptsOnlyValidUnprivilegedPorts() {
        for (endpoint in WirelessEndpoint.entries) {
            for (port in listOf(-1, 0, 1023, 65536)) {
                assertThrows(IllegalArgumentException::class.java) { session.discovered(endpoint, port) }
            }
        }
        session.discovered(PAIR, 1024)
        assertEquals(1024, session.submit(session.promptId, "123456"))
        session.discovered(CONNECT, 65535)
        session.pairingFinished(true)
        assertEquals(65535, session.beginStart())
    }
}
