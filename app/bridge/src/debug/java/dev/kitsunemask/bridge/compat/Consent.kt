package dev.kitsunemask.bridge.compat

/** Identity, not the client-supplied request number, distinguishes two prompts. */
internal class Consent(
    val name: String,
    val uid: Int,
    val requestCode: Int,
    val granted: Boolean,
    private val started: Long,
    val label: String,
) {
    val lifetime = if (granted) 300_000L else 60_000L

    fun active(now: Long) = now >= started && now - started < lifetime

    fun secondsLeft(now: Long) =
        if (active(now)) ((lifetime - (now - started) + 999) / 1000).toInt() else 0

    fun canConfirm(now: Long, visibleSince: Long) =
        !granted && active(now) && visibleSince >= started &&
            now >= visibleSince && now - visibleSince >= 1_000L
}

/** Serialized by the service. A UI decision is valid for exactly one prompt. */
internal class Access(private val name: String, private val uid: Int, private val label: String = name) {
    var current: Consent? = null
        private set

    fun allowed(now: Long) = current?.let { it.granted && it.active(now) } == true

    fun request(code: Int, now: Long): Consent? {
        if (current != null) return null
        return Consent(name, uid, code, false, now, label).also { current = it }
    }

    fun decide(prompt: Consent, allow: Boolean, now: Long): Boolean {
        if (prompt !== current || prompt.granted) return false
        current = if (allow && prompt.active(now)) {
            Consent(name, uid, prompt.requestCode, true, now, label)
        } else null
        return current != null
    }

    fun revoke(grant: Consent) {
        if (grant === current && grant.granted) current = null
    }
}
