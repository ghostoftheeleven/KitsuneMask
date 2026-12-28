package com.topjohnwu.magisk.ui.home

/** Main-thread state for a single user-initiated launch. Never stores a pairing code. */
internal class WirelessSession(private var trySavedKey: Boolean) {
    private var pairingPort: Int? = null
    private var connectPort: Int? = null
    private var submittedPromptId: Int? = null
    private var starting = false
    var paired = false
        private set
    var promptId = 0
        private set

    enum class Step { SEARCH, CODE, PAIRING, WAIT_CONNECT, START, STARTING }

    val step: Step get() = when {
        submittedPromptId != null -> Step.PAIRING
        starting -> Step.STARTING
        !paired && pairingPort != null -> Step.CODE
        (paired || trySavedKey) && connectPort != null -> Step.START
        paired -> Step.WAIT_CONNECT
        else -> Step.SEARCH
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
        trySavedKey = false
        if (!success && promptId == submittedPromptId) discovered(WirelessEndpoint.PAIR, null)
        submittedPromptId = null
    }

    fun beginStart(): Int {
        check(step == Step.START)
        starting = true
        trySavedKey = false
        return checkNotNull(connectPort)
    }

    fun savedKeyRejected() {
        check(starting && !paired)
        starting = false
    }
}

internal fun validPairingCode(code: String): Boolean =
    code.length == 6 && code.all { it in '0'..'9' }
