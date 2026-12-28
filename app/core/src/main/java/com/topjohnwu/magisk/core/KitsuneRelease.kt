package com.topjohnwu.magisk.core

/** The public pre-releases use Kitsune revision numbers, not Magisk's update feed. */
object KitsuneRelease {
    const val owner = "ghostoftheeleven"
    const val repository = "KitsuneMask"
    const val source = "https://github.com/$owner/$repository"
    const val releases = "$source/releases"
    const val avdGuide = "https://github.com/$owner/$repository/blob/main/kitsune/AVD.md"
    // The upstream Magisk feed remains disabled. ManagerUpdater reads our releases separately.
    val hasFeed: Boolean = false
}
