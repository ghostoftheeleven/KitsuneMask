package com.topjohnwu.magisk.core.repository

import android.content.Context
import android.os.Process
import com.topjohnwu.magisk.core.Const
import com.topjohnwu.magisk.core.Info
import com.topjohnwu.magisk.core.data.SuLogDao
import com.topjohnwu.magisk.core.di.ServiceLocator
import com.topjohnwu.magisk.core.ktx.await
import com.topjohnwu.magisk.core.model.su.SuLog
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

enum class LogSource(val cutoffKey: String?) {
    MANAGER("manager"),
    MAGISK_BUFFER("magisk_buffer"),
    MAGISK_FILE(null),
}

data class LogSnapshot(val source: LogSource, val text: String, val clearedThrough: Long = 0)

class LogRepository(
    private val logDao: SuLogDao
) {
    private val cutoffs by lazy {
        ServiceLocator.deContext.getSharedPreferences("kitsune_log_cutoffs", Context.MODE_PRIVATE)
    }

    suspend fun fetchSuLogs() = logDao.fetchAll()

    suspend fun fetchLogs(): LogSnapshot = withContext(Dispatchers.IO) {
        if (Info.env.isActive) {
            val file = Shell.cmd("cat ${Const.MAGISK_LOG} 2>/dev/null").await()
            if (file.isSuccess) {
                return@withContext LogSnapshot(LogSource.MAGISK_FILE, file.out.joinToString("\n"))
            }

            // Keep the tag-filtered fallback distinct from the writable Magisk file.
            val buffer = Shell.cmd("logcat -d -t 2000 -v threadtime -v epoch -s Magisk").await()
            check(buffer.isSuccess)
            snapshot(LogSource.MAGISK_BUFFER, buffer.out.joinToString("\n"))
        } else {
            // Always read as this app, even if libsu has retained a privileged shell.
            val process = ProcessBuilder(
                "/system/bin/logcat", "-d", "-t", "2000", "-v", "threadtime", "-v", "epoch",
                "--pid=${Process.myPid()}",
            ).redirectErrorStream(true).start()
            try {
                val text = process.inputStream.bufferedReader().use { it.readText() }
                check(process.waitFor() == 0)
                snapshot(LogSource.MANAGER, text)
            } finally {
                process.destroy()
            }
        }
    }

    private fun snapshot(source: LogSource, text: String) =
        LogSnapshot(source, text, cutoffs.getLong(checkNotNull(source.cutoffKey), 0L))

    suspend fun clearLogs() = logDao.deleteAll()

    suspend fun clear(source: LogSource) = withContext(Dispatchers.IO) {
        // Act on the source the user actually saw. Never clear Android's shared buffers.
        val key = source.cutoffKey
        if (key != null) {
            check(cutoffs.edit().putLong(key, System.currentTimeMillis()).commit())
        } else {
            check(Info.env.isActive)
            check(Shell.cmd("test -f ${Const.MAGISK_LOG} && echo -n > ${Const.MAGISK_LOG}").await().isSuccess)
        }
    }

    suspend fun insert(log: SuLog) = logDao.insert(log)
}
