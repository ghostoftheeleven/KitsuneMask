package com.topjohnwu.magisk.core.model.su

/** Every package sharing the UID participates in the same access decision. */
data class PackageRevision(val name: String, val installed: Long, val updated: Long) {
    companion object {
        fun snapshot(packages: List<PackageRevision>): String {
            require(packages.isNotEmpty())
            return packages.sortedBy { it.name }.joinToString("|") {
                require(it.name.isNotBlank() && it.installed > 0 && it.updated > 0)
                "${it.name}:${it.installed}:${it.updated}"
            }
        }

        fun trackable(uid: Int, policy: Int): Boolean =
            uid in 10000..19999 && (policy == SuPolicy.ALLOW || policy == SuPolicy.RESTRICT)
    }
}
