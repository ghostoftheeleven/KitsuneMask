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
    enum class Phase { IDLE, CHECKING, CURRENT, AHEAD, AVAILABLE, DOWNLOADING, READY, VERIFYING }

    data class State(
        val phase: Phase = Phase.IDLE,
        val release: ManagerRelease? = null,
        val progress: Int = 0,
        val error: Int? = null,
        val partial: Boolean = false,
    ) {
        val busy get() = phase == Phase.CHECKING || phase == Phase.DOWNLOADING || phase == Phase.VERIFYING
    }

    private val source = ManagerUpdater(AppContext)
    private val current = MutableStateFlow(State())
    val state = current.asStateFlow()
    private var work: Job? = null
    private var beforeCheck = State()

    init {
        if (Config.managerUpdates) check()
    }

    fun checkNotification() {
        if (ManagerUpdateMonitor.pending(AppContext) && current.value.phase in
            setOf(Phase.IDLE, Phase.AHEAD, Phase.CURRENT)
        ) check()
    }

    fun check() {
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
                current.value = State(phase, release, cache.percent, partial = cache.partial)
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
        val release = state.release ?: return
        if (state.phase != Phase.AVAILABLE) return
        current.value = state.copy(phase = Phase.DOWNLOADING, error = null)
        work = scope.launch {
            try {
                source.download(release) { percent ->
                    current.update { if (it.phase == Phase.DOWNLOADING) it.copy(progress = percent) else it }
                }
                current.value = State(Phase.READY, release)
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
                current.value = State(Phase.AVAILABLE, release, cache.percent, error, cache.partial)
            }
        }
    }

    fun cancel() {
        val state = current.value
        if (state.phase != Phase.CHECKING && state.phase != Phase.DOWNLOADING) return
        work?.cancel()
        source.cancelRequest()
        current.value = if (state.phase == Phase.CHECKING) beforeCheck else state.copy(
            phase = Phase.AVAILABLE,
            partial = state.progress > 0 || state.partial,
        )
    }

    fun discard() {
        val state = current.value
        val release = state.release ?: return
        if (!state.partial || state.phase != Phase.AVAILABLE) return
        current.value = state.copy(phase = Phase.VERIFYING, error = null)
        work = scope.launch {
            current.value = try {
                source.discard(release)
                State(Phase.AVAILABLE, release)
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
