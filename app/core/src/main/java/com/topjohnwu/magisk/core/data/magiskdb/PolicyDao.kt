package com.topjohnwu.magisk.core.data.magiskdb

import android.os.Process.FIRST_APPLICATION_UID
import com.topjohnwu.magisk.core.AppContext
import com.topjohnwu.magisk.core.Const
import com.topjohnwu.magisk.core.model.su.GrantDuration
import com.topjohnwu.magisk.core.model.su.SuPolicy

private const val SELECT_QUERY = "SELECT *"

class PolicyDao : MagiskDB() {
    val updates = AppUpdateGuard(this)

    suspend fun deleteOutdated() {
        val query = "DELETE FROM ${Table.POLICY} WHERE " +
            "(until > 0 AND until <= strftime(\"%s\", \"now\")) OR until < 0"
        exec(query)
    }

    suspend fun delete(uid: Int) = updates.delete(uid) {
        val query = "DELETE FROM ${Table.POLICY} WHERE uid=${normalizeUid(uid)}"
        exec(query)
    }

    /** A confirmation for a timed rule must not remove a replacement with a new deadline. */
    suspend fun deleteVerified(uid: Int, expectedUntil: Long) = updates.delete(uid) {
        val target = "${Table.POLICY} WHERE uid=${normalizeUid(uid)}"
        exec("DELETE FROM $target AND until=$expectedUntil")
        // A failed command may return no output. Require exactly one count before reporting success.
        val counts = exec("SELECT count(*) AS remaining FROM $target") { it["remaining"] }
        check(counts.singleOrNull() == "0")
    }

    suspend fun fetch(uid: Int): SuPolicy? {
        val query = "$SELECT_QUERY FROM ${Table.POLICY} WHERE uid=${normalizeUid(uid)} LIMIT 1"
        return exec(query, ::toPolicy).firstOrNull()
    }

    suspend fun update(policy: SuPolicy) = updates.write(policy) {
        policy.uid = normalizeUid(policy.uid)
        val map = policy.toMap()
        if (!Const.Version.atLeast_25_0()) {
            // Put in package_name for old database
            map["package_name"] = AppContext.packageManager.getNameForUid(policy.uid)!!
        }
        val query = "REPLACE INTO ${Table.POLICY} ${map.toQuery()}"
        exec(query)
    }

    // Queued edits must not recreate grants revoked by an update check.
    suspend fun editExisting(policy: SuPolicy, expectedPolicy: Int = policy.policy) = updates.write(policy) {
        val logging = if (policy.logging) 1 else 0
        val notify = if (policy.notification) 1 else 0
        // A logging/notification edit cannot restore an old grant. A switch cannot change
        // the options of a rule that was edited during confirmation.
        val fields = if (policy.policy == expectedPolicy) "logging=$logging,notification=$notify"
        else "policy=${policy.policy}"
        exec("UPDATE ${Table.POLICY} SET $fields " +
            "WHERE uid=${normalizeUid(policy.uid)} AND until=${policy.until} AND policy=$expectedPolicy")
    }

    suspend fun fetchAll(): List<SuPolicy> {
        val query = "$SELECT_QUERY FROM ${Table.POLICY} WHERE uid/100000=${Const.USER_ID} " +
                "OR uid < $FIRST_APPLICATION_UID"
        return exec(query, ::toPolicy).filterNotNull()
    }

    private fun toPolicy(map: Map<String, String>): SuPolicy? {
        val uid = map["uid"]?.toInt() ?: return null
        val deadline = map["until"]?.toLongOrNull() ?: return null
        if (!GrantDuration.isActive(deadline, System.currentTimeMillis() / 1000)) return null
        val policy = SuPolicy(uid, until = deadline)
        map["policy"]?.toInt()?.let { policy.policy = it }
        map["logging"]?.toInt()?.let { policy.logging = it != 0 }
        map["notification"]?.toInt()?.let { policy.notification = it != 0 }
        return policy
    }

    companion object {
        // If appId < FIRST_APPLICATION_UID, use appId as UID
        fun normalizeUid(uid: Int): Int {
            val appId = uid % 100000
            return if (appId < FIRST_APPLICATION_UID) appId else uid
        }

        // Revert normalizeUid
        fun denormalizeUid(uid: Int): Int {
            return if (uid < FIRST_APPLICATION_UID) (uid + Const.USER_ID * 100000) else uid
        }
    }
}
