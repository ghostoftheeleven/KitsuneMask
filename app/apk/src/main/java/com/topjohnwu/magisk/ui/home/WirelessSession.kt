package com.topjohnwu.magisk.ui.home

/** The only part of a failed attempt kept across launches. Never persist ports or input. */
internal enum class WirelessFailure {
    NOTIFICATIONS, LOCAL_NETWORK, OPEN_SETTINGS, DISCOVERY, SEARCH_TIMEOUT, SAVED_TIMEOUT,
    SAVED_REJECTED, CODE_TIMEOUT, PAIRING, CONNECT_TIMEOUT, START, CONFIRMATION,
    WIFI_OFFLINE, DEBUGGING_OFF, DEVELOPER_OFF;

    companion object {
        fun restore(name: String?) = entries.firstOrNull { it.name == name }
    }
}

internal fun wirelessIssue(
    wifi: Boolean?, developer: Boolean?, debugging: Boolean?, notifications: Boolean, local: Boolean,
    previous: WirelessFailure?,
): WirelessFailure? = when {
    wifi == false -> WirelessFailure.WIFI_OFFLINE
    !notifications -> WirelessFailure.NOTIFICATIONS
    !local -> WirelessFailure.LOCAL_NETWORK
    developer == false -> WirelessFailure.DEVELOPER_OFF
    debugging == false -> WirelessFailure.DEBUGGING_OFF
    previous in listOf(WirelessFailure.NOTIFICATIONS, WirelessFailure.LOCAL_NETWORK, WirelessFailure.DEBUGGING_OFF,
        WirelessFailure.DEVELOPER_OFF, WirelessFailure.WIFI_OFFLINE) -> null
    else -> previous
}

// A local key can exist after an unsuccessful pairing. In that case the next
// user action should return to pairing, not repeat the rejected connection.
internal fun trySavedPairing(hasLocalKey: Boolean, failure: WirelessFailure?): Boolean =
    hasLocalKey && when (failure) {
        WirelessFailure.SEARCH_TIMEOUT, WirelessFailure.SAVED_REJECTED,
        WirelessFailure.PAIRING, WirelessFailure.CODE_TIMEOUT -> false
        else -> true
    }

/** Main-thread state for a single user-initiated launch. Never stores a pairing code. */
internal class WirelessSession(trySavedKey: Boolean) {
    private var pairingPort: Int? = null
    private var connectPort: Int? = null
    private var submittedPromptId: Int? = null
    private var launchStep: Step? = null
    var paired = false
        private set
    var promptId = 0
        private set

    enum class Step { SEARCH, CODE, PAIRING, WAIT_CONNECT, START, STARTING, CONFIRMING }
    enum class Search { PAIR, SAVED, SAVED_REJECTED, PAIR_AGAIN }

    var search = if (trySavedKey) Search.SAVED else Search.PAIR
        private set

    val step: Step get() = launchStep ?: when {
        submittedPromptId != null -> Step.PAIRING
        !paired && pairingPort != null -> Step.CODE
        (paired || search == Search.SAVED) && connectPort != null -> Step.START
        paired -> Step.WAIT_CONNECT
        else -> Step.SEARCH
    }

    val timeout: WirelessFailure get() = when (step) {
        Step.SEARCH -> when (search) {
            Search.PAIR -> WirelessFailure.SEARCH_TIMEOUT
            Search.SAVED -> WirelessFailure.SAVED_TIMEOUT
            Search.SAVED_REJECTED -> WirelessFailure.SAVED_REJECTED
            Search.PAIR_AGAIN -> WirelessFailure.PAIRING
        }
        Step.CODE -> WirelessFailure.CODE_TIMEOUT
        Step.PAIRING -> WirelessFailure.PAIRING
        Step.WAIT_CONNECT -> WirelessFailure.CONNECT_TIMEOUT
        Step.START, Step.STARTING -> WirelessFailure.START
        Step.CONFIRMING -> WirelessFailure.CONFIRMATION
    }

    fun discovered(endpoint: WirelessEndpoint, port: Int?) {
        require(port == null || port in 1024..65535)
        when (endpoint) {
            WirelessEndpoint.PAIR -> if (pairingPort != port) {
                pairingPort = port
                promptId++
            }
            WirelessEndpoint.CONNECT -> connectPort = port
        }
    }

    fun submit(id: Int, code: String): Int? {
        if (step != Step.CODE || id != promptId || !validPairingCode(code)) return null
        submittedPromptId = id
        return pairingPort
    }

    fun pairingFinished(success: Boolean) {
        check(step == Step.PAIRING)
        paired = success
        if (!success) search = Search.PAIR_AGAIN
        if (!success && promptId == submittedPromptId) discovered(WirelessEndpoint.PAIR, null)
        submittedPromptId = null
    }

    fun beginStart(): Int {
        check(step == Step.START)
        launchStep = Step.STARTING
        return checkNotNull(connectPort)
    }

    fun commandSent() {
        check(step == Step.STARTING)
        launchStep = Step.CONFIRMING
    }

    fun savedKeyRejected() {
        check(step == Step.STARTING && !paired)
        launchStep = null
        search = Search.SAVED_REJECTED
    }
}

internal fun validPairingCode(code: String): Boolean =
    code.length == 6 && code.all { it in '0'..'9' }
