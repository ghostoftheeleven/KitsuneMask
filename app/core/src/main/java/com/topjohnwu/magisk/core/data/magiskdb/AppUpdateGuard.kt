package com.topjohnwu.magisk.core.data.magiskdb

import android.content.Context
import androidx.core.content.edit
import com.topjohnwu.magisk.core.AppContext
import com.topjohnwu.magisk.core.Const
import com.topjohnwu.magisk.core.Info
import com.topjohnwu.magisk.core.di.ServiceLocator
import com.topjohnwu.magisk.core.model.su.PackageRevision
import com.topjohnwu.magisk.core.model.su.SuPolicy
import com.topjohnwu.magisk.core.su.SuEvents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Android may omit package replacement broadcasts while the app is stopped.
 * Reconcile on manager entry. This does not enforce an update boundary while
 * the manager is closed. Store snapshots locally, outside the upstream DB.
 */
class AppUpdateGuard internal constructor(private val db: PolicyDao) {
    private val lock = Mutex()
    private val prefs by lazy {
        ServiceLocator.deContext.getSharedPreferences("kitsune_versions", Context.MODE_PRIVATE)
    }

    val available get() = Const.USER_ID == 0 && !Info.isHeadlessSystemUser && Info.env.isActive
    val enabled get() = available && prefs.getBoolean("su_reauth", false)

    private fun snapshot(uid: Int): String? {
        val pm = AppContext.packageManager
        val names = pm.getPackagesForUid(uid)
        if (names.isNullOrEmpty()) return null
        val packages = names.map { name ->
            val info = pm.getPackageInfo(name, 0)
            check(info.applicationInfo?.uid == uid)
            PackageRevision(name, info.firstInstallTime, info.lastUpdateTime)
        }
        return PackageRevision.snapshot(packages)
    }

    // MagiskDB can return an empty list for both an empty DB and a failed
    // command. Require a sentinel row before accepting an empty baseline.
    private suspend fun grants(): List<Int> {
        val rows = db.exec(
            "SELECT -1 AS uid UNION ALL SELECT uid FROM policies WHERE uid BETWEEN 10000 AND 19999 " +
                "AND policy IN (${SuPolicy.ALLOW},${SuPolicy.RESTRICT}) " +
                "AND (until=0 OR until>strftime(\"%s\",\"now\"))"
        ) { it.getValue("uid").toInt() }
        check(rows.firstOrNull() == -1)
        return rows.drop(1).onEach { check(it in 10000..19999) }
    }

    suspend fun configure(value: Boolean) = withContext(Dispatchers.IO) {
        lock.withLock {
            check(available)
            // Check the synchronous commit result before enabling the switch.
            val edit = prefs.edit().clear()
            if (value) {
                for (uid in grants()) edit.putString(uid.toString(), checkNotNull(snapshot(uid)))
                edit.putBoolean("su_reauth", true)
            }
            check(edit.commit())
        }
    }

    internal suspend fun write(policy: SuPolicy, action: suspend () -> Unit) = withContext(Dispatchers.IO) {
        lock.withLock {
            if (enabled && PackageRevision.trackable(policy.uid, policy.policy)) {
                val key = policy.uid.toString()
                val current = checkNotNull(snapshot(policy.uid))
                val previous = prefs.getString(key, null)
                // A notification or logging edit must not renew a stale grant.
                if (previous != null && previous != current) {
                    revoke(policy.uid)
                    return@withLock
                }
                if (previous == null) check(prefs.edit().putString(key, current).commit())
            }
            action()
            if (enabled && policy.policy == SuPolicy.DENY) prefs.edit { remove(policy.uid.toString()) }
        }
    }

    internal suspend fun delete(uid: Int, action: suspend () -> Unit) = lock.withLock {
        action()
        if (enabled) prefs.edit { remove(uid.toString()) }
    }

    private suspend fun revoke(uid: Int) {
        check(uid in 10000..19999)
        db.exec("DELETE FROM policies WHERE uid=$uid AND policy IN (${SuPolicy.ALLOW},${SuPolicy.RESTRICT})")
        val remaining = db.exec(
            "SELECT count(*) AS n FROM policies WHERE uid=$uid AND policy IN (${SuPolicy.ALLOW},${SuPolicy.RESTRICT})"
        ) { it["n"] }
        check(remaining.singleOrNull() == "0")
        prefs.edit { remove(uid.toString()) }
        SuEvents.notifyPolicyChanged()
    }

    suspend fun reconcile() = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!enabled) return@withLock
            var failed = false
            for (uid in grants()) {
                val key = uid.toString()
                val before = prefs.getString(key, null)
                val current = try {
                    snapshot(uid)
                } catch (_: Exception) {
                    // A transient PackageManager error is not proof of an
                    // update. Retain the previous snapshot and warn the user.
                    failed = true
                    continue
                }
                if (before == null || before != current) revoke(uid)
            }
            check(!failed)
        }
    }
}
