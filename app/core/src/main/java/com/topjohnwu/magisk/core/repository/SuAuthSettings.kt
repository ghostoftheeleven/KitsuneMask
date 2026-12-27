package com.topjohnwu.magisk.core.repository

import com.topjohnwu.magisk.core.data.magiskdb.SettingsDao
import com.topjohnwu.magisk.core.model.SuAuthMode
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal class SuAuthSettings(private val db: SettingsDao, private val key: String) {
    @Volatile
    var mode = SuAuthMode.UNAVAILABLE
        private set

    // On a fresh install the aggregate returns one row with 0. No result means
    // the database could not be read, which must never disable authentication.
    private suspend fun read(): SuAuthMode {
        val sql = "SELECT CASE WHEN count(*)=0 THEN 0 ELSE max(value) END AS value " +
            "FROM settings WHERE key=\"$key\""
        val raw = db.exec(sql) { it["value"]?.toIntOrNull() }.singleOrNull()
        return if (raw != null) SuAuthMode.fromStored(raw) else SuAuthMode.UNAVAILABLE
    }

    suspend fun load(legacyFingerprint: Boolean): Boolean {
        mode = runCatching { read() }.getOrDefault(SuAuthMode.UNAVAILABLE)
        if (legacyFingerprint && mode == SuAuthMode.DISABLED) {
            return save(SuAuthMode.SYSTEM)
        }
        return mode != SuAuthMode.UNAVAILABLE
    }

    // Verify even if the screen closes while saving. Block protected actions
    // until the stored value is known, including when a migration fails.
    suspend fun save(target: SuAuthMode): Boolean = withContext(NonCancellable) {
        if (mode == SuAuthMode.UNAVAILABLE || target == SuAuthMode.UNAVAILABLE) {
            return@withContext false
        }
        mode = SuAuthMode.UNAVAILABLE
        val saved = try {
            db.put(key, target.value)
            read()
        } catch (_: Exception) {
            SuAuthMode.UNAVAILABLE
        }
        if (saved != target) return@withContext false
        mode = target
        true
    }
}
