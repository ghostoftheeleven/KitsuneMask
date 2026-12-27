package com.topjohnwu.magisk.ui.superuser

import com.topjohnwu.magisk.core.model.su.GrantDuration

internal enum class PolicyFilter { ALL, ALLOWED, TEMPORARY }

/** Each package keeps its card, but apps sharing a UID have a single policy. */
internal class PolicyOverview(items: List<PolicyItem>, now: Long) {
    private val all = items.filter { GrantDuration.isActive(it.until, now) }
    private val allowed = all.filter { it.isEnabled }
    private val temporary = allowed.filter { it.until > 0L }.sortedBy { it.until }

    fun rows(filter: PolicyFilter): List<PolicyItem> = when (filter) {
        PolicyFilter.ALL -> all
        PolicyFilter.ALLOWED -> allowed
        PolicyFilter.TEMPORARY -> temporary
    }

    fun count(filter: PolicyFilter) = rows(filter).distinctBy { it.uid }.size
}
