package com.topjohnwu.magisk.core

/** A local fork must never offer an upstream APK as an update to its manager. */
object KitsuneRelease {
    // Set only when there is a release repository and a stable signing identity.
    val owner = ""
    val repository = ""
    val hasFeed: Boolean
        get() = owner.isNotBlank() && repository.isNotBlank() &&
            !owner.equals("topjohnwu", ignoreCase = true)
}
