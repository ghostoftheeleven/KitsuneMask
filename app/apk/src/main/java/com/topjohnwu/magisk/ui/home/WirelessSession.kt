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

internal enum class WirelessMode(val inApp: Boolean, val reconnect: Boolean) {
    NOTIFICATION(false, false), IN_APP(true, false),
    RECONNECT(false, true), RECONNECT_IN_APP(true, true);

    companion object {
        fun forSavedKey(notifications: Boolean) = if (notifications) RECONNECT else RECONNECT_IN_APP
    }
}

internal fun wirelessIssue(
    wifi: Boolean?, developer: Boolean?, debugging: Boolean?, notifications: Boolean, local: Boolean,
    previous: WirelessFailure?,
): WirelessFailure? = when {
    wifi == false -> WirelessFailure.WIFI_OFFLINE
    developer == false -> WirelessFailure.DEVELOPER_OFF
    !local && previous == WirelessFailure.LOCAL_NETWORK -> WirelessFailure.LOCAL_NETWORK
    !notifications -> WirelessFailure.NOTIFICATIONS
    !local -> WirelessFailure.LOCAL_NETWORK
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
        // An Android pairing dialog may outlive a cancelled attempt. An explicit
        // reconnect should still try the saved key before asking for another code.
        search == Search.SAVED -> if (connectPort != null) Step.START else Step.SEARCH
        !paired && pairingPort != null -> Step.CODE
        paired && connectPort != null -> Step.START
        paired -> Step.WAIT_CONNECT
        else -> Step.SEARCH
    }

    val operationInFlight: Boolean
        get() = when (step) {
            Step.PAIRING, Step.STARTING, Step.CONFIRMING -> true
            else -> false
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

    /** A UI callback belongs to one advertisement, even if Android later reuses the port. */
    fun codeRequest(onSubmit: (Int, String) -> Unit): ((String) -> Unit)? {
        if (step != Step.CODE) return null
        val id = promptId
        return { input ->
            if (step == Step.CODE && promptId == id && validPairingCode(input)) onSubmit(id, input)
        }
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
