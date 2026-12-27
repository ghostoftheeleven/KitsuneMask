package com.topjohnwu.magisk.ui.home

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.core.net.toUri
import androidx.lifecycle.viewModelScope
import com.topjohnwu.magisk.arch.AsyncLoadViewModel
import com.topjohnwu.magisk.core.AppContext
import com.topjohnwu.magisk.core.BuildConfig
import com.topjohnwu.magisk.core.Config
import com.topjohnwu.magisk.core.Info
import com.topjohnwu.magisk.core.ktx.await
import com.topjohnwu.magisk.core.ktx.reboot
import com.topjohnwu.magisk.core.ktx.toast
import com.topjohnwu.magisk.core.tasks.MagiskInstaller
import com.topjohnwu.magisk.utils.asFlow
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.topjohnwu.magisk.core.R as CoreR

class HomeViewModel : AsyncLoadViewModel() {

    val managerUpdates = ManagerUpdates(viewModelScope)

    enum class State {
        LOADING, INVALID, OUTDATED, UP_TO_DATE
    }

    data class UiState(
        val isNoticeVisible: Boolean = Config.safetyNotice,
        val showUninstall: Boolean = false,
        val envFixCode: Int = 0,
        val showLoading: Boolean = false,
        val magiskState: State = computeMagiskState(),
        val magiskInstalledVersion: String = computeMagiskInstalledVersion(),
        val managerInstalledVersion: String = computeManagerInstalledVersion(),
    )

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    val magiskState get() = _uiState.value.magiskState
    val magiskInstalledVersion get() = _uiState.value.magiskInstalledVersion
    val managerInstalledVersion get() = _uiState.value.managerInstalledVersion

    companion object {
        private var checkedEnv = false

        // Two Kitsune builds can share the Magisk API code. An APK update
        // alone cannot replace the ramdisk passed to the SDK emulator.
        fun needsAvdUpdate() = Info.isEmulator && Info.env.isActive &&
            (Info.env.versionCode != BuildConfig.APP_VERSION_CODE ||
                Info.env.versionString != BuildConfig.APP_VERSION_NAME)

        fun computeMagiskState() = when {
            Info.isRooted && Info.env.isUnsupported -> State.OUTDATED
            !Info.env.isActive -> State.INVALID
            needsAvdUpdate() -> State.OUTDATED
            Info.env.versionCode < BuildConfig.APP_VERSION_CODE -> State.OUTDATED
            else -> State.UP_TO_DATE
        }

        fun computeMagiskInstalledVersion() = Info.env.run {
            if (isActive)
                "$versionString ($versionCode)" + if (isDebug) " (D)" else ""
            else
                ""
        }

        fun computeManagerInstalledVersion() =
            "${BuildConfig.APP_VERSION_NAME} (${BuildConfig.MANAGER_VERSION_CODE})" +
                if (BuildConfig.DEBUG) " (D)" else ""
    }

    init {
        viewModelScope.launch {
            Info.isConnected.asFlow().collect {
                startLoading()
            }
        }
    }

    override suspend fun doLoadWork() {
        _uiState.update {
            it.copy(
                magiskState = computeMagiskState(),
                magiskInstalledVersion = computeMagiskInstalledVersion(),
                managerInstalledVersion = computeManagerInstalledVersion(),
            )
        }
        ensureEnv()
    }

    fun onLinkPressed(link: String) {
        openExternal(Intent(Intent.ACTION_VIEW, link.toUri()))
    }

    fun onAppDetailsPressed() {
        openExternal(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${AppContext.packageName}".toUri()))
    }

    private fun openExternal(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            AppContext.startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            AppContext.toast(CoreR.string.open_link_failed_toast, Toast.LENGTH_SHORT)
        }
    }

    fun onDeletePressed() {
        _uiState.update { it.copy(showUninstall = true) }
    }

    fun onUninstallConsumed() {
        _uiState.update { it.copy(showUninstall = false) }
    }

    fun onEnvFixConsumed() {
        _uiState.update { it.copy(envFixCode = 0) }
    }

    // Root operations run in the ViewModel, so a configuration change can't cancel them halfway
    // and lose their result

    fun restoreImages() {
        viewModelScope.launch {
            val success = withLoading { MagiskInstaller.Restore().exec() }
            showToast(if (success) CoreR.string.restore_done else CoreR.string.restore_fail)
        }
    }

    fun fixEnv() {
        viewModelScope.launch {
            val success = withLoading { MagiskInstaller.FixEnv().exec() }
            AppContext.toast(
                if (success) CoreR.string.reboot_delay_toast else CoreR.string.setup_fail,
                Toast.LENGTH_LONG
            )
            if (success) {
                // The reboot toast has been shown; don't let leaving the app cancel it
                withContext(NonCancellable) {
                    delay(5000)
                    reboot()
                }
            }
        }
    }

    private suspend fun <R> withLoading(block: suspend () -> R): R {
        _uiState.update { it.copy(showLoading = true) }
        try {
            return block()
        } finally {
            _uiState.update { it.copy(showLoading = false) }
        }
    }

    fun hideNotice() {
        Config.safetyNotice = false
        _uiState.update { it.copy(isNoticeVisible = false) }
    }

    private suspend fun ensureEnv() {
        if (magiskState == State.INVALID || checkedEnv) return
        if (needsAvdUpdate()) {
            _uiState.update { it.copy(envFixCode = 2) }
            checkedEnv = true
            return
        }
        val cmd = "env_check ${Info.env.versionString} ${Info.env.versionCode}"
        val code = Shell.cmd(cmd).await().code
        if (code != 0) {
            _uiState.update { it.copy(envFixCode = code) }
        }
        checkedEnv = true
    }
}
