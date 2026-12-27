package com.topjohnwu.magisk.ui.superuser

import android.content.pm.PackageManager
import android.content.pm.PackageManager.MATCH_UNINSTALLED_PACKAGES
import android.os.Process
import android.os.SystemClock
import androidx.annotation.MainThread
import androidx.compose.runtime.Immutable
import androidx.lifecycle.viewModelScope
import com.topjohnwu.magisk.arch.AsyncLoadViewModel
import com.topjohnwu.magisk.core.AppContext
import com.topjohnwu.magisk.core.Config
import com.topjohnwu.magisk.core.Info
import com.topjohnwu.magisk.core.R
import com.topjohnwu.magisk.core.data.magiskdb.PolicyDao
import com.topjohnwu.magisk.core.ktx.getLabel
import com.topjohnwu.magisk.core.model.su.GrantDuration
import com.topjohnwu.magisk.core.model.su.SuPolicy
import com.topjohnwu.magisk.core.su.SuEvents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

@Immutable
data class PolicyItem(
    val uid: Int,
    val packageName: String,
    val appName: String,
    val isSharedUid: Boolean,
    val policyValue: Int,
    val notification: Boolean,
    val logging: Boolean,
    val until: Long = 0L,
) {
    val title: String get() = appName
    val isEnabled: Boolean get() = policyValue == SuPolicy.ALLOW || policyValue == SuPolicy.RESTRICT
    val isKnown: Boolean get() = isEnabled || policyValue == SuPolicy.DENY || policyValue == SuPolicy.QUERY
    val isRestricted: Boolean get() = policyValue == SuPolicy.RESTRICT

    fun matchesRule(other: PolicyItem) = uid == other.uid && packageName == other.packageName &&
        policyValue == other.policyValue && until == other.until
}

internal enum class PolicyToggle {
    ACCESS, RESTRICTION;

    fun target(item: PolicyItem): Int? = when (this) {
        ACCESS -> when {
            !item.isKnown -> null
            item.isEnabled -> SuPolicy.DENY
            else -> SuPolicy.ALLOW
        }
        RESTRICTION -> when {
            !item.isEnabled -> null
            item.isRestricted -> SuPolicy.ALLOW
            else -> SuPolicy.RESTRICT
        }
    }
}

class SuperuserViewModel(
    private val db: PolicyDao
) : AsyncLoadViewModel() {

    // Serializes database access so writes land in the same order as the UI changes,
    // and reloads never interleave with them
    private val writeLock = Mutex()
    // Edits already applied to the UI state but not yet written to the database
    private val pendingWrites = ConcurrentHashMap<Int, SuPolicy>()

    init {
        @OptIn(FlowPreview::class)
        viewModelScope.launch {
            SuEvents.policyChanged.debounce(500).collect { reload() }
        }
    }

    data class UiState(
        val loading: Boolean = true,
        val policies: List<PolicyItem> = emptyList(),
        val suRestrict: Boolean = Config.suRestrict,
    )

    private var expiryJob: Job? = null
    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    override suspend fun doLoadWork() {
        if (!Info.showSuperUser) {
            _uiState.update { it.copy(loading = false) }
            return
        }
        // Keep showing the current list while refreshing: loading is only true until the first
        // load finishes, so a refresh doesn't swap the list for a spinner and lose its scroll
        writeLock.withLock {
            val loaded = withContext(Dispatchers.IO) {
                db.deleteOutdated()
                db.delete(AppContext.applicationInfo.uid)
                val policies = ArrayList<PolicyItem>()
                val pm = AppContext.packageManager
                for (policy in db.fetchAll()) {
                    val pkgs =
                        if (policy.uid == Process.SYSTEM_UID) arrayOf("android")
                        else pm.getPackagesForUid(PolicyDao.denormalizeUid(policy.uid))
                    if (pkgs == null) {
                        db.delete(policy.uid)
                        continue
                    }
                    val map = pkgs.mapNotNull { pkg ->
                        try {
                            val info = pm.getPackageInfo(pkg, MATCH_UNINSTALLED_PACKAGES)
                            PolicyItem(
                                uid = policy.uid,
                                packageName = info.packageName,
                                appName = info.applicationInfo?.getLabel(pm) ?: info.packageName,
                                isSharedUid = info.sharedUserId != null,
                                policyValue = policy.policy,
                                notification = policy.notification,
                                logging = policy.logging,
                                until = policy.until,
                            )
                        } catch (_: PackageManager.NameNotFoundException) {
                            null
                        }
                    }
                    if (map.isEmpty()) {
                        db.delete(policy.uid)
                        continue
                    }
                    policies.addAll(map)
                }
                policies.sortWith(compareBy(
                    { it.appName.lowercase(Locale.ROOT) },
                    { it.packageName }
                ))
                policies
            }
            // Publish on the main thread, where all edits are applied, so the update below
            // never races with them. Keep edits queued behind this reload so they don't revert.
            _uiState.update { state ->
                val merged = loaded.map { item ->
                    pendingWrites[item.uid]?.takeIf { it.until == item.until }?.let {
                        item.copy(notification = it.notification, logging = it.logging)
                    } ?: item
                }
                state.copy(loading = false, policies = merged, suRestrict = Config.suRestrict)
            }
            expiryJob?.cancel()
            val next = loaded.asSequence().map { it.until }.filter { it > 0L }.minOrNull()
            if (next != null) {
                expiryJob = viewModelScope.launch {
                    waitForPolicyExpiry(next)
                    reload()
                }
            }
        }
    }

    fun refreshSuRestrict() {
        _uiState.update { it.copy(suRestrict = Config.suRestrict) }
    }

    fun performDelete(item: PolicyItem) {
        viewModelScope.launch {
            try {
                writeLock.withLock {
                    if (_uiState.value.policies.none { it.uid == item.uid && it.until == item.until }) {
                        return@withLock
                    }
                    db.deleteVerified(item.uid, item.until)
                    pendingWrites.remove(item.uid)
                    _uiState.update { state ->
                        state.copy(policies = state.policies.filter { it.uid != item.uid })
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                showToast(R.string.kitsune_policy_write_failed)
                reload()
            }
        }
    }

    /**
     * Apply [transform] to the latest state of every item with [uid], then persist the result.
     * Deriving each change from the current state (instead of the item captured by the UI) and
     * writing in order ensures quick consecutive edits cannot overwrite each other.
     */
    @MainThread
    private fun updateItem(uid: Int, transform: (PolicyItem) -> PolicyItem): PolicyItem? {
        // All state updates happen on the main thread, so this update is never retried
        var updated: PolicyItem? = null
        _uiState.update { state ->
            state.copy(
                policies = state.policies.map {
                    if (it.uid == uid) transform(it).also { new -> updated = new } else it
                }
            )
        }
        val item = updated ?: return null
        val policy = SuPolicy(
            uid = item.uid,
            policy = item.policyValue,
            notification = item.notification,
            logging = item.logging,
            until = item.until,
        )
        pendingWrites[uid] = policy
        viewModelScope.launch {
            try {
                writeLock.withLock {
                    // Coalesce only preferences. A confirmed switch may have completed
                    // while this edit was queued, or the rule may have been replaced.
                    val current = _uiState.value.policies.firstOrNull {
                        it.uid == uid && it.until == policy.until
                    } ?: return@withLock
                    policy.policy = current.policyValue
                    db.editExisting(policy)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                showToast(R.string.kitsune_policy_write_failed)
                SuEvents.notifyPolicyChanged()
            } finally {
                pendingWrites.remove(uid, policy)
            }
        }
        return item
    }

    fun updateNotify(item: PolicyItem) {
        val updated = updateItem(item.uid) { it.copy(notification = !it.notification) } ?: return
        val res = if (updated.notification) R.string.su_snack_notif_on else R.string.su_snack_notif_off
        showToast(AppContext.getString(res, item.appName))
    }

    fun updateLogging(item: PolicyItem) {
        val updated = updateItem(item.uid) { it.copy(logging = !it.logging) } ?: return
        val res = if (updated.logging) R.string.su_snack_log_on else R.string.su_snack_log_off
        showToast(AppContext.getString(res, item.appName))
    }

    /** A delayed biometric result must never invert the meaning of the switch. */
    internal fun changePolicy(item: PolicyItem, toggle: PolicyToggle, confirmedUntil: Long?) {
        val target = toggle.target(item) ?: return
        viewModelScope.launch {
            try {
                writeLock.withLock {
                    if (_uiState.value.policies.none(item::matchesRule)) return@withLock
                    if (!GrantDuration.isActive(item.until, System.currentTimeMillis() / 1000L)) return@withLock
                    if (target == SuPolicy.ALLOW) {
                        if (confirmedUntil == null) return@withLock
                        val exclusive = withContext(Dispatchers.IO) {
                            AppContext.packageManager.soleOwner(PolicyDao.denormalizeUid(item.uid), item.packageName)
                        }
                        if (!exclusive) {
                            showToast(R.string.kitsune_grant_uid_blocked)
                            return@withLock
                        }
                        if (SystemClock.elapsedRealtime() >= confirmedUntil) return@withLock
                    }
                    val policy = SuPolicy(item.uid, target, item.logging, item.notification, item.until)
                    db.editExisting(policy, item.policyValue)
                    val stored = db.fetch(item.uid)
                    check(stored?.policy == target && stored.until == item.until)
                    _uiState.update { state ->
                        state.copy(policies = state.policies.map {
                            if (it.uid == item.uid) it.copy(policyValue = target) else it
                        })
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                showToast(R.string.kitsune_policy_write_failed)
                SuEvents.notifyPolicyChanged()
            }
        }
    }
}
