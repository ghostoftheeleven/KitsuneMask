package com.topjohnwu.magisk.ui.flash

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.topjohnwu.magisk.arch.BaseViewModel
import com.topjohnwu.magisk.core.AppContext
import com.topjohnwu.magisk.core.Const
import com.topjohnwu.magisk.core.Info
import com.topjohnwu.magisk.core.ktx.reboot
import com.topjohnwu.magisk.core.ktx.synchronized
import com.topjohnwu.magisk.core.ktx.timeFormatStandard
import com.topjohnwu.magisk.core.ktx.toTime
import com.topjohnwu.magisk.core.ktx.writeTo
import com.topjohnwu.magisk.core.tasks.MagiskInstaller
import com.topjohnwu.magisk.terminal.TerminalEmulator
import com.topjohnwu.magisk.terminal.appendLineOnMain
import com.topjohnwu.magisk.terminal.runSuCommand
import com.topjohnwu.magisk.terminal.shellQuoted
import com.topjohnwu.magisk.ui.module.ApprovedModule
import com.topjohnwu.magisk.ui.module.ModuleHistory
import com.topjohnwu.magisk.ui.module.ModuleInspectionSession
import com.topjohnwu.superuser.CallbackList
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.IOException
import com.topjohnwu.magisk.core.R as CoreR

class FlashViewModel(private val savedState: SavedStateHandle) : BaseViewModel() {

    enum class State {
        FLASHING, SUCCESS, FAILED
    }

    /**
     * Whether the job was started before the process died. The job and its output only lived
     * in memory and are gone, so it must never run again: repeating it may not be safe.
     */
    val isInterrupted = savedState.get<Boolean>(KEY_STARTED) == true

    private val _flashState = MutableStateFlow(State.FLASHING)
    val flashState: StateFlow<State> = _flashState.asStateFlow()

    private val _showReboot = MutableStateFlow(Info.isRooted)
    val showReboot: StateFlow<Boolean> = _showReboot.asStateFlow()

    var flashAction: String = ""
    var flashUri: Uri? = null
    var usbDevice: String? = null

    val emulator = TerminalEmulator(
        columns = 256,
        rows = 40,
        cellWidthPixels = 0,
        cellHeightPixels = 0,
        transcriptRows = null,
    )

    private val terminalReady = CompletableDeferred<Unit>()

    /** Called by the UI once the terminal has been sized to its viewport. */
    fun onTerminalResized() {
        terminalReady.complete(Unit)
    }

    private val logItems = mutableListOf<String>().synchronized()
    private val outItems = object : CallbackList<String>() {
        override fun onAddElement(e: String?) {
            e ?: return
            emulator.appendLineOnMain(e)
            if (!e.startsWith('\r')) {
                logItems.add(e)
            }
        }
    }

    // --- Actions ---

    fun startFlashing() {
        savedState[KEY_STARTED] = true
        val action = flashAction
        val uri = flashUri
        val usb = usbDevice

        viewModelScope.launch {
            when (action) {
                Const.Value.FLASH_ZIP -> {
                    uri ?: return@launch
                    flashZip(emulator, uri)
                }
                Const.Value.UNINSTALL -> {
                    _showReboot.value = false
                    onResult(withContext(Dispatchers.IO) {
                        MagiskInstaller.Uninstall(outItems, logItems).exec()
                    })
                }
                Const.Value.FLASH_MAGISK -> {
                    onResult(withContext(Dispatchers.IO) {
                        if (Info.isEmulator)
                            MagiskInstaller.Emulator(outItems, logItems).exec()
                        else
                            MagiskInstaller.Direct(outItems, logItems).exec()
                    })
                }
                Const.Value.FLASH_INACTIVE_SLOT -> {
                    _showReboot.value = false
                    onResult(withContext(Dispatchers.IO) {
                        MagiskInstaller.SecondSlot(outItems, logItems).exec()
                    })
                }
                Const.Value.PATCH_FILE -> {
                    uri ?: return@launch
                    _showReboot.value = false
                    onResult(withContext(Dispatchers.IO) {
                        MagiskInstaller.Patch(uri, usb, outItems, logItems).exec()
                    })
                }
            }
        }
    }

    private fun onResult(success: Boolean) {
        _flashState.value = if (success) State.SUCCESS else State.FAILED
    }

    private suspend fun flashZip(emu: TerminalEmulator, uri: Uri) {
        val approved = ModuleInspectionSession.take(uri)
        if (approved == null) {
            showToast(CoreR.string.km_modules_preview_again)
            return onResult(false)
        }
        var success = false
        try {
            success = installApproved(emu, approved)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Timber.w(error)
            emu.appendLineOnMain("! Installation failed")
        } finally {
            withContext(NonCancellable + Dispatchers.IO) {
                approved.file.delete()
                val event = approved.event.copy(success = success, timeMs = System.currentTimeMillis())
                if (!ModuleHistory.add(AppContext, event)) showToast(CoreR.string.km_modules_history_failed)
            }
        }
        onResult(success)
    }

    private suspend fun installApproved(emu: TerminalEmulator, approved: ApprovedModule): Boolean {
        val dir = File(AppContext.cacheDir, "flash")
        val zipFile = approved.file
        withContext(Dispatchers.IO) {
            if (!zipFile.isFile) throw IOException("Preview expired")
            dir.deleteRecursively()
            dir.mkdirs()
            val binary = File(dir, "update-binary")
            AppContext.assets.open("module_installer.sh").use { it.writeTo(binary) }
        }

        // Start the installer with the real terminal size
        terminalReady.await()
        val columns = emu.mColumns
        val rows = emu.mRows
        emu.appendLineOnMain("- Installing ${approved.event.name}")
        val success = withContext(Dispatchers.IO) {
            runSuCommand(
                emu, columns, rows,
                "sh ${File(dir, "update-binary").path.shellQuoted()} dummy 1 " +
                "${zipFile.absolutePath.shellQuoted()}; " +
                "EXIT=\$?; " +
                "if [ \$EXIT -ne 0 ]; then echo '! Installation failed'; fi; " +
                "exit \$EXIT"
            )
        }

        Shell.cmd("cd /", "rm -rf $dir ${Const.TMPDIR}").submit()
        return success
    }

    fun saveLog() {
        val name = "magisk_install_log_%s.log".format(
            System.currentTimeMillis().toTime(timeFormatStandard)
        )
        saveLogFile(name) { writer ->
            if (flashAction == Const.Value.FLASH_ZIP) {
                writer.write(emulator.screen.transcriptText)
            } else {
                synchronized(logItems) {
                    logItems.forEach {
                        writer.write(it)
                        writer.write("\n")
                    }
                }
            }
        }
    }

    fun restartPressed() = reboot()

    companion object {
        private const val KEY_STARTED = "started"
    }
}
