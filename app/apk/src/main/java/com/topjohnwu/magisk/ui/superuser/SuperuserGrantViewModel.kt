package com.topjohnwu.magisk.ui.superuser

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.PackageManager.MATCH_UNINSTALLED_PACKAGES
import android.os.Process
import androidx.compose.runtime.Immutable
import androidx.lifecycle.viewModelScope
import com.topjohnwu.magisk.arch.AsyncLoadViewModel
import com.topjohnwu.magisk.core.AppContext
import com.topjohnwu.magisk.core.BuildConfig
import com.topjohnwu.magisk.core.Config
import com.topjohnwu.magisk.core.data.magiskdb.PolicyDao
import com.topjohnwu.magisk.core.ktx.concurrentMap
import com.topjohnwu.magisk.core.ktx.getLabel
import com.topjohnwu.magisk.core.model.su.GrantConfirmation
import com.topjohnwu.magisk.core.model.su.GrantDuration
import com.topjohnwu.magisk.core.model.su.SuPolicy
import com.topjohnwu.magisk.core.R as CoreR
import com.topjohnwu.magisk.core.su.SuEvents
import com.topjohnwu.magisk.ui.component.AppSortBy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.toCollection
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.Locale

internal fun PackageManager.soleOwner(uid: Int, name: String): Boolean = try {
    GrantConfirmation.isSolePackage(name, getPackagesForUid(uid))
} catch (e: RuntimeException) {
    Timber.w(e)
    false
}

@Immutable
data class SuGrantAppInfo(
    val label: String,
    val packageName: String,
    val uid: Int,
    val isSystemApp: Boolean,
    val isApp: Boolean,
    val isSharedUid: Boolean,
    val firstInstallTime: Long,
    val lastUpdateTime: Long,
) {
    val isShell: Boolean
        get() = packageName == SHELL_PACKAGE || uid == SHELL_UID

    companion object {
        const val SHELL_PACKAGE = "com.android.shell"
        const val SHELL_UID = 2000
    }
}

@Immutable
data class SuGrantAppState(
    val info: SuGrantAppInfo,
    val isGranted: Boolean,
    val initiallyGranted: Boolean = isGranted,
    val until: Long = 0L,
)

class SuperuserGrantViewModel(
    private val policyDB: PolicyDao
) : AsyncLoadViewModel() {

    private val writeLock = Mutex()

    private val _loading = MutableStateFlow(true)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _allApps = MutableStateFlow<List<SuGrantAppState>>(emptyList())

    init {
        // A package check can revoke access while this picker is in the
        // back stack. Refresh the switches without moving rows mid-gesture.
        viewModelScope.launch {
            SuEvents.policyChanged.collect {
                if (_allApps.value.isEmpty()) return@collect
                writeLock.withLock {
                    val rules = policyDB.fetchAll().associateBy { it.uid }
                    _allApps.update { apps ->
                        apps.map { app ->
                            val policy = rules[PolicyDao.normalizeUid(app.info.uid)]
                            app.copy(
                                isGranted = policy != null && policy.policy >= SuPolicy.ALLOW,
                                until = policy?.until ?: 0L,
                            )
                        }
                    }
                    observeNextExpiry()
                }
            }
        }
    }

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _showSystem = MutableStateFlow(false)
    val showSystem: StateFlow<Boolean> = _showSystem.asStateFlow()

    private val _showOS = MutableStateFlow(false)
    val showOS: StateFlow<Boolean> = _showOS.asStateFlow()

    private val _sortBy = MutableStateFlow(AppSortBy.NAME)
    val sortBy: StateFlow<AppSortBy> = _sortBy.asStateFlow()

    private val _sortReverse = MutableStateFlow(false)
    val sortReverse: StateFlow<Boolean> = _sortReverse.asStateFlow()

    val filteredApps: StateFlow<List<SuGrantAppState>> = combine(
        _allApps, _query, _showSystem, _showOS, _sortBy, _sortReverse
    ) { args ->
        @Suppress("UNCHECKED_CAST")
        val apps = args[0] as List<SuGrantAppState>
        val q = args[1] as String
        val showSys = args[2] as Boolean
        val showOS = args[3] as Boolean
        val sort = args[4] as AppSortBy
        val reverse = args[5] as Boolean

        val filtered = apps.filter { app ->
            val passFilter = app.isGranted ||
                app.initiallyGranted ||
                app.info.isShell ||
                ((showSys || !app.info.isSystemApp) &&
                ((showSys && showOS) || app.info.isApp))
            val passQuery = q.isBlank() ||
                app.info.label.contains(q, true) ||
                app.info.packageName.contains(q, true) ||
                (app.info.isShell && ("adb".startsWith(q.trim(), true) || q.trim().contains("adb", true)))
            passFilter && passQuery
        }

        val secondary: Comparator<SuGrantAppState> = when (sort) {
            AppSortBy.NAME -> compareBy<SuGrantAppState, String>(String.CASE_INSENSITIVE_ORDER) { it.info.label }
                .thenBy { it.info.packageName }
            AppSortBy.PACKAGE_NAME -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.info.packageName }
            AppSortBy.INSTALL_TIME -> compareByDescending<SuGrantAppState> { it.info.firstInstallTime }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.info.label }
                .thenBy { it.info.packageName }
            AppSortBy.UPDATE_TIME -> compareByDescending<SuGrantAppState> { it.info.lastUpdateTime }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.info.label }
                .thenBy { it.info.packageName }
        }
        val comparator = compareBy<SuGrantAppState> { !it.initiallyGranted }
            .then(if (reverse) secondary.reversed() else secondary)
        filtered.sortedWith(comparator)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun setQuery(q: String) { _query.value = q }
    fun setShowSystem(v: Boolean) {
        _showSystem.value = v
        if (!v) _showOS.value = false
    }
    fun setShowOS(v: Boolean) { _showOS.value = v }
    fun setSortBy(s: AppSortBy) { _sortBy.value = s }
    fun toggleSortReverse() { _sortReverse.value = !_sortReverse.value }

    private val writing = mutableSetOf<Int>()

    // An old callback must never turn a revocation into a grant. A concrete
    // duration is required for every grant, including an explicit "always".
    fun setGrant(app: SuGrantAppState, duration: GrantDuration?) {
        val uid = app.info.uid
        val current = _allApps.value.firstOrNull { it.info == app.info } ?: return
        val willGrant = duration != null
        if (current.isGranted == willGrant || !writing.add(uid)) return
        viewModelScope.launch {
            try {
                writeLock.withLock {
                    val deadline = withContext(Dispatchers.IO) {
                        if (duration != null) {
                            val policy = policyDB.fetch(uid) ?: SuPolicy(uid)
                            val pm = AppContext.packageManager
                            val pkg = pm.getPackageInfo(app.info.packageName, 0)
                            check(pkg.applicationInfo?.uid == uid && pkg.firstInstallTime == app.info.firstInstallTime)
                            check(pkg.lastUpdateTime == app.info.lastUpdateTime)
                            if (!pm.soleOwner(uid, app.info.packageName)) return@withContext null
                            val now = System.currentTimeMillis() / 1000L
                            policy.policy = if (Config.suRestrict) SuPolicy.RESTRICT else SuPolicy.ALLOW
                            policy.until = duration.deadline(now)
                            policyDB.update(policy)
                            val stored = policyDB.fetch(uid)
                            check(stored?.policy == policy.policy && stored.until == policy.until)
                            policy.until
                        } else {
                            policyDB.delete(uid)
                            check(policyDB.fetch(uid) == null)
                            0L
                        }
                    }
                    if (deadline == null) {
                        showToast(CoreR.string.kitsune_grant_uid_blocked)
                        return@withLock
                    }
                    _allApps.update { apps ->
                        apps.map {
                            if (it.info.uid == uid) it.copy(isGranted = willGrant, until = deadline)
                            else it
                        }
                    }
                    observeNextExpiry()
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Timber.e(e)
                showToast(CoreR.string.kitsune_policy_write_failed)
            } finally {
                writing.remove(uid)
                SuEvents.notifyPolicyChanged()
            }
        }
    }

    private var expiryJob: kotlinx.coroutines.Job? = null

    private fun observeNextExpiry() {
        expiryJob?.cancel()
        val next = _allApps.value.asSequence().map { it.until }.filter { it > 0L }.minOrNull() ?: return
        expiryJob = viewModelScope.launch {
            waitForPolicyExpiry(next)
            val now = System.currentTimeMillis() / 1000L
            _allApps.update { apps ->
                apps.map {
                    if (GrantDuration.isActive(it.until, now)) it else it.copy(isGranted = false, until = 0L)
                }
            }
            SuEvents.notifyPolicyChanged()
            observeNextExpiry()
        }
    }

    override suspend fun doLoadWork() {
        if (_allApps.value.isNotEmpty()) return
        _loading.value = true
        val apps = withContext(Dispatchers.Default) {
            val pm = AppContext.packageManager
            withContext(Dispatchers.IO) {
                policyDB.deleteOutdated()
            }
            val policies = withContext(Dispatchers.IO) {
                policyDB.fetchAll()
            }.associateBy { it.uid }

            val myUid = AppContext.applicationInfo.uid
            val myPackage = AppContext.packageName

            val installed = runCatching {
                pm.getInstalledApplications(MATCH_UNINSTALLED_PACKAGES)
            }.getOrElse { emptyList() }.toMutableList()

            if (installed.none { it.packageName == SuGrantAppInfo.SHELL_PACKAGE }) {
                runCatching {
                    pm.getApplicationInfo(SuGrantAppInfo.SHELL_PACKAGE, MATCH_UNINSTALLED_PACKAGES)
                }.recoverCatching {
                    pm.getApplicationInfo(SuGrantAppInfo.SHELL_PACKAGE, 0)
                }.recoverCatching {
                    pm.getPackageInfo(SuGrantAppInfo.SHELL_PACKAGE, MATCH_UNINSTALLED_PACKAGES).applicationInfo!!
                }.getOrNull()?.let { installed.add(it) }
            }

            installed
                .distinctBy { it.packageName }
                .asFlow()
                .filter {
                    it.packageName != myPackage &&
                    it.packageName != BuildConfig.APP_PACKAGE_NAME &&
                    it.uid != myUid
                }
                .concurrentMap { appInfo ->
                    val pkg = try {
                        pm.getPackageInfo(appInfo.packageName, MATCH_UNINSTALLED_PACKAGES)
                    } catch (_: Exception) {
                        null
                    }
                    val isSharedUid = pkg?.sharedUserId != null
                    val label = appInfo.getLabel(pm)
                    val isSystemApp = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                    val isApp = Process.isApplicationUid(appInfo.uid)
                    val suAppInfo = SuGrantAppInfo(
                        label = label,
                        packageName = appInfo.packageName,
                        uid = appInfo.uid,
                        isSystemApp = isSystemApp,
                        isApp = isApp,
                        isSharedUid = isSharedUid,
                        firstInstallTime = pkg?.firstInstallTime ?: 0L,
                        lastUpdateTime = pkg?.lastUpdateTime ?: 0L,
                    )
                    val policy = policies[PolicyDao.normalizeUid(appInfo.uid)]
                    val isGranted = policy != null && policy.policy >= SuPolicy.ALLOW
                    SuGrantAppState(
                        info = suAppInfo,
                        isGranted = isGranted,
                        initiallyGranted = isGranted,
                        until = policy?.until ?: 0L,
                    )
                }
                .toCollection(ArrayList(installed.size))
                .apply {
                    sortWith(compareBy(
                        { !it.initiallyGranted },
                        { it.info.label.lowercase(Locale.ROOT) },
                        { it.info.packageName }
                    ))
                }
        }
        _allApps.value = apps
        observeNextExpiry()
        _loading.value = false
    }
}
