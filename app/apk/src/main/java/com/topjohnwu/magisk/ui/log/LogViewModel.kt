package com.topjohnwu.magisk.ui.log

import androidx.lifecycle.viewModelScope
import com.topjohnwu.magisk.arch.AsyncLoadViewModel
import com.topjohnwu.magisk.core.Info
import com.topjohnwu.magisk.core.R
import com.topjohnwu.magisk.core.ktx.timeFormatStandard
import com.topjohnwu.magisk.core.ktx.toTime
import com.topjohnwu.magisk.core.model.su.SuLog
import com.topjohnwu.magisk.core.repository.LogRepository
import com.topjohnwu.magisk.core.repository.LogSource
import com.topjohnwu.magisk.core.su.SuEvents
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class LogViewModel(
    private val repo: LogRepository
) : AsyncLoadViewModel() {

    init {
        @OptIn(kotlinx.coroutines.FlowPreview::class)
        viewModelScope.launch {
            SuEvents.logUpdated.debounce(500).collect { reload() }
        }
    }

    data class UiState(
        val loading: Boolean = true,
        val hasRoot: Boolean = false,
        val source: LogSource? = null,
        val magiskLogEntries: List<MagiskLogEntry> = emptyList(),
        val suLogs: List<SuLog>? = emptyList(),
    )

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    // A refresh that started before Clear must not restore the old rows afterwards.
    private val logLock = Mutex()

    private suspend fun <T> attempt(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    override suspend fun doLoadWork() = logLock.withLock {
        val hasRoot = Info.env.isActive
        val logs = attempt {
            val snapshot = repo.fetchLogs()
            snapshot.source to withContext(Dispatchers.Default) { MagiskLogParser.parse(snapshot) }
        }
        // A failure in the text source must not hide a readable Superuser history.
        _uiState.value = UiState(
            loading = false,
            hasRoot = hasRoot,
            source = logs?.first,
            magiskLogEntries = logs?.second.orEmpty(),
            suLogs = if (hasRoot) attempt { repo.fetchSuLogs() } else emptyList(),
        )
    }

    fun saveLog(source: LogSource, entries: List<MagiskLogEntry>) {
        if (entries.isEmpty()) return
        val name = if (source == LogSource.MANAGER) "kitsune" else "magisk"
        val stamp = System.currentTimeMillis().toTime(timeFormatStandard)
        // Do not re-read logcat or append environment variables and device properties.
        saveLogFile("${name}_log_$stamp.log") { file ->
            for (entry in entries) {
                file.write(entry.asLogLine())
                file.write("\n")
            }
        }
    }

    fun clearTextLog(source: LogSource) = clear(local = source.cutoffKey != null) {
        check(source == it.source)
        repo.clear(source)
        it.copy(magiskLogEntries = emptyList())
    }

    fun clearSuLog() = clear(local = false) {
        check(it.hasRoot && it.suLogs != null)
        repo.clearLogs()
        it.copy(suLogs = emptyList())
    }

    private fun clear(local: Boolean, action: suspend (UiState) -> UiState) = viewModelScope.launch {
        logLock.withLock {
            val updated = attempt { action(_uiState.value) }
            if (updated == null) {
                showToast(R.string.km_logs_clear_failed)
            } else {
                _uiState.value = updated
                showToast(if (local) R.string.km_logs_hidden else R.string.logs_cleared)
            }
        }
    }
}
