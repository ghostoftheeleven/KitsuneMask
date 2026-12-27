package com.topjohnwu.magisk.core

/** The public pre-releases use Kitsune revision numbers, not Magisk's update feed. */
object KitsuneRelease {
    const val owner = "ghostoftheeleven"
    const val repository = "KitsuneMask"
    const val releases = "https://github.com/$owner/$repository/releases"
    const val avdGuide = "https://github.com/$owner/$repository/blob/kitsune/kitsune/AVD.md"
    val hasFeed: Boolean = false
}
