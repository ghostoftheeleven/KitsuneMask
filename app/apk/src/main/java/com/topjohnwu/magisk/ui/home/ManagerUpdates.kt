package com.topjohnwu.magisk.ui.home

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import com.topjohnwu.magisk.core.AppContext
import com.topjohnwu.magisk.core.BuildConfig
import com.topjohnwu.magisk.core.Config
import com.topjohnwu.magisk.core.R
import com.topjohnwu.magisk.core.update.ManagerRelease
import com.topjohnwu.magisk.core.update.ManagerUpdater
import com.topjohnwu.magisk.core.update.SavedDownload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.IOException

class UpdateFileProvider : FileProvider()

class ManagerUpdates(private val scope: CoroutineScope) {
    enum class Phase { IDLE, SAVED, CHECKING, CURRENT, AHEAD, AVAILABLE, DOWNLOADING, READY, VERIFYING }

    data class State(
        val phase: Phase = Phase.IDLE,
        val release: ManagerRelease? = null,
        val progress: Int = 0,
        val error: Int? = null,
        val saved: SavedDownload? = null,
        val bytes: Long = 0L,
        val notice: Int? = null,
    ) {
        val partial get() = saved != null && (phase == Phase.AVAILABLE || phase == Phase.SAVED)
        val busy get() = phase == Phase.CHECKING || phase == Phase.DOWNLOADING || phase == Phase.VERIFYING
    }

    private val source = ManagerUpdater(AppContext)
    private val current = MutableStateFlow(State())
    val state = current.asStateFlow()
    private var work: Job? = null
    private var beforeCheck = State()

    init {
        scope.launch {
            val saved = try {
                source.pending()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (current.value.phase != Phase.IDLE) return@launch
            if (saved != null) {
                current.value = if (saved.bytes > 0) State(Phase.SAVED, progress = saved.percent, saved = saved)
                else State(notice = R.string.km7_cache_cleared)
            }
            if (Config.managerUpdates) check()
        }
    }

    fun checkNotification() {
        if (ManagerUpdateMonitor.pending(AppContext) && current.value.phase in
            setOf(Phase.IDLE, Phase.AHEAD, Phase.CURRENT)
        ) check()
    }

    fun check() = check(resume = false)

    private fun check(resume: Boolean) {
        val previous = current.value
        if (previous.busy) return
        beforeCheck = previous
        current.value = State(Phase.CHECKING)
        work = scope.launch {
            val release = try {
                source.check()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                ManagerUpdateMonitor.failed(AppContext, e)
                current.value = previous.copy(error = when (e) {
                    is ManagerUpdater.RateLimit -> R.string.km_update_limit
                    is ManagerUpdater.NoRelease -> R.string.km_update_empty
                    is IOException -> R.string.km_update_network
                    else -> R.string.km_update_invalid
                })
                return@launch
            }
            ManagerUpdateMonitor.checked(AppContext, release)
            try {
                val cache = source.cache(release)
                val phase = when {
                    cache.ready -> Phase.READY
                    release.code > BuildConfig.MANAGER_VERSION_CODE -> Phase.AVAILABLE
                    release.code == BuildConfig.MANAGER_VERSION_CODE -> Phase.CURRENT
                    else -> Phase.AHEAD
                }
                val old = previous.saved
                val notice = when {
                    old != null && !old.matches(release) -> R.string.km7_new_release
                    old != null && !cache.ready && cache.saved == null -> R.string.km7_cache_cleared
                    previous.notice == R.string.km7_cache_cleared && cache.saved == null && !cache.ready -> previous.notice
                    else -> null
                }
                current.value = State(phase, release, cache.saved?.percent ?: 0, saved = cache.saved, notice = notice)
                if (resume && phase == Phase.AVAILABLE && old?.matches(release) == true && cache.saved != null) {
                    transfer(current.value, release)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                current.value = State(Phase.AVAILABLE, release, error = R.string.km_update_rejected)
            }
        }
    }

    fun download() {
        val state = current.value
        if (state.partial) return check(resume = true)
        val release = state.release ?: return
        if (state.phase != Phase.AVAILABLE) return
        transfer(state, release)
    }

    private fun transfer(state: State, release: ManagerRelease) {
        current.value = state.copy(phase = Phase.DOWNLOADING, error = null, bytes = state.saved?.bytes ?: 0L)
        work = scope.launch {
            try {
                source.download(release) { bytes, restarted ->
                    current.update {
                        if (it.phase == Phase.DOWNLOADING) it.copy(
                            progress = (bytes * 100 / release.apk.size).toInt(), bytes = bytes,
                            notice = if (restarted) R.string.km7_full_response else it.notice,
                        ) else it
                    }
                }
                current.value = State(Phase.READY, release, notice = current.value.notice)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                val error = when (e) {
                    is ManagerUpdater.RateLimit -> R.string.km_update_limit
                    is IOException -> R.string.km_update_download_error
                    else -> R.string.km_update_rejected
                }
                val cache = try {
                    source.cache(release)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    ManagerUpdater.Cache()
                }
                current.value = State(Phase.AVAILABLE, release, cache.saved?.percent ?: 0, error, cache.saved,
                    notice = current.value.notice)
            }
        }
    }

    fun cancel() {
        val state = current.value
        if (state.phase != Phase.CHECKING && state.phase != Phase.DOWNLOADING) return
        val cancelled = work
        cancelled?.cancel()
        source.cancelRequest()
        if (state.phase == Phase.CHECKING) {
            current.value = beforeCheck
            return
        }
        val release = state.release ?: return
        current.value = State(Phase.VERIFYING, release)
        work = scope.launch {
            cancelled?.join()
            current.value = try {
                val cache = source.cache(release)
                State(if (cache.ready) Phase.READY else Phase.AVAILABLE, release,
                    cache.saved?.percent ?: 0, saved = cache.saved, notice = state.notice)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                State(Phase.AVAILABLE, release, error = R.string.km_update_rejected)
            }
        }
    }

    fun discard() {
        val state = current.value
        val saved = state.saved ?: return
        val release = state.release
        if (!state.partial) return
        current.value = state.copy(phase = Phase.VERIFYING, error = null)
        work = scope.launch {
            current.value = try {
                source.discard(saved)
                if (release != null) State(Phase.AVAILABLE, release) else State()
            } catch (_: IOException) {
                state.copy(error = R.string.km6_update_discard_error)
            }
        }
    }

    fun installError(permission: Boolean) {
        current.update { it.copy(error = if (permission) R.string.km_update_permission else R.string.km_update_installer) }
    }

    // Called only by the visible screen after a user action. No background installation.
    suspend fun installer(context: Context): Intent? {
        val state = current.value
        val release = state.release ?: return null
        if (state.phase != Phase.READY) return null
        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
            installError(permission = true)
            return null
        }
        current.value = State(Phase.VERIFYING, release)
        return try {
            val file = source.verifiedApk(release)
            val uri = FileProvider.getUriForFile(context, context.packageName + ".updates", file)
            Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            current.value = State(Phase.AVAILABLE, release, error = R.string.km_update_rejected)
            null
        } finally {
            if (current.value.phase == Phase.VERIFYING) current.value = State(Phase.READY, release)
        }
    }
}
