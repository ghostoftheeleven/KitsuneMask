package com.topjohnwu.magisk.core.model.su

/** Time to decide, independent of how long a policy lasts. */
object GrantConfirmation {
    val seconds = listOf(10, 15, 20, 30, 45, 60)
    const val DEFAULT = 10

    fun timeout(stored: Int): Int = if (stored in seconds) stored else DEFAULT

    fun secondsLeft(deadline: Long, now: Long): Int =
        if (deadline <= now) 0 else ((deadline - now + 999L) / 1000L).toInt()

    fun canConfirm(shownAt: Long, deadline: Long, now: Long, obscured: Boolean): Boolean =
        !obscured && shownAt >= 0L && now >= shownAt && now - shownAt >= 1000L && now < deadline

    // A manifest may declare sharedUserId even when just one package currently owns the UID.
    fun isSolePackage(expected: String, packages: Array<out String>?): Boolean =
        expected.isNotBlank() && packages?.singleOrNull() == expected
}
