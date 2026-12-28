package com.topjohnwu.magisk.ui.home

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import androidx.core.service.quicksettings.TileServiceCompat
import com.topjohnwu.magisk.core.BuildConfig
import com.topjohnwu.magisk.core.Const
import com.topjohnwu.magisk.core.R
import com.topjohnwu.magisk.ui.MainActivity
import dev.kitsunemask.bridge.service.ServiceClient
import dev.kitsunemask.bridge.service.ServiceUiState
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

// A launcher Intent can only navigate. A launch request must originate from
// an unlocked tile click, be in the same process and be consumed once.
internal data class TileAction(val time: Long, val reconnect: Boolean) {
    fun shouldStart(now: Long, running: Boolean, ready: Boolean) =
        reconnect && !running && ready && now - time in 0L..10_000L
}

internal class ShizukuTileService : TileService() {
    companion object {
        private val requests = MutableStateFlow<TileAction?>(null)
        val clicks = requests.asStateFlow()

        fun take(action: TileAction) = requests.compareAndSet(action, null)
    }

    private val scope = MainScope()
    private var listening: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        listening?.cancel()
        if (!shizukuAvailable) {
            qsTile?.apply {
                state = Tile.STATE_UNAVAILABLE
                updateTile()
            }
            return
        }
        ServiceClient.start(this)
        listening = scope.launch {
            val progress = if (Build.VERSION.SDK_INT >= 30) ShizukuWirelessPair.progress else flowOf(null)
            combine(ServiceClient.state, progress) { state, message -> state to (message != null) }
                .collect { (state, launching) -> render(state, launching) }
        }
    }

    private fun render(snapshot: ServiceUiState, launching: Boolean) {
        val target = qsTile ?: return
        val title = getString(R.string.km_shizuku_tab)
        val status = getString(when {
            snapshot.needsRestart(BuildConfig.MANAGER_VERSION_CODE) -> R.string.km6_shz_tile_old
            snapshot.running -> R.string.km6_shz_tile_running
            launching -> R.string.km_service_starting
            canReconnect() -> R.string.km_wifi_start
            else -> R.string.km_shizuku_stopped
        })
        target.state = if (snapshot.running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        target.label = title
        if (Build.VERSION.SDK_INT >= 29) target.subtitle = status
        target.contentDescription = "$title · $status"
        target.updateTile()
    }

    override fun onStopListening() {
        listening?.cancel()
        listening = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (!shizukuAvailable) return
        if (isLocked) unlockAndRun { openService() } else openService()
    }

    private fun openService() {
        if (isLocked) return
        val launch = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(Const.Key.OPEN_SECTION, Const.Nav.SHIZUKU)
        val action = TileAction(SystemClock.elapsedRealtime(), !ServiceClient.state.value.running && canReconnect())
        requests.value = action
        try {
            // AndroidX uses a PendingIntent on API 34+ and the legacy Intent
            // overload exclusively on API 24–33. Never expose a mutable intent.
            val wrapped = PendingIntentActivityWrapper(
                this, 0x4B37, launch, PendingIntent.FLAG_UPDATE_CURRENT, false,
            )
            TileServiceCompat.startActivityAndCollapse(this, wrapped)
        } catch (_: RuntimeException) {
            take(action)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
