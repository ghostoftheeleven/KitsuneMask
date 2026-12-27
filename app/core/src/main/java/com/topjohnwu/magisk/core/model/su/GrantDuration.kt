package com.topjohnwu.magisk.core.model.su

/** Compatible with the Unix seconds stored by Magisk. Zero means no expiry. */
enum class GrantDuration(val minutes: Int) {
    ONE(1), FIVE(5), TEN(10), TWENTY(20), THIRTY(30), SIXTY(60), ALWAYS(0);

    fun deadline(now: Long): Long {
        require(now > 0)
        return if (this == ALWAYS) 0L else Math.addExact(now, minutes * 60L)
    }

    companion object {
        val default = TEN

        fun isActive(until: Long, now: Long) =
            until == 0L || (until > now && until <= Long.MAX_VALUE / 1000L)
    }
}
