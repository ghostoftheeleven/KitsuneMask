package com.topjohnwu.magisk.ui.module

import android.content.Context
import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.topjohnwu.magisk.arch.AsyncLoadViewModel
import com.topjohnwu.magisk.core.AppContext
import com.topjohnwu.magisk.core.Const
import com.topjohnwu.magisk.core.Info
import com.topjohnwu.magisk.core.download.Subject
import com.topjohnwu.magisk.core.model.module.LocalModule
import com.topjohnwu.magisk.core.model.module.OnlineModule
import com.topjohnwu.magisk.core.utils.TextHolder
import com.topjohnwu.magisk.core.utils.asText
import com.topjohnwu.magisk.ui.flash.FlashUtils
import com.topjohnwu.magisk.ui.navigation.Route
import com.topjohnwu.magisk.utils.asFlow
import com.topjohnwu.magisk.view.Notifications
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.parcelize.Parcelize
import com.topjohnwu.magisk.core.R as CoreR

data class ModuleItem(
    val module: LocalModule,
    val isEnabled: Boolean = module.enable,
    val isRemoved: Boolean = module.remove,
    val showUpdate: Boolean = module.updateInfo != null,
) {
    internal val target = ModuleTarget(module.base.name, module.id, module.version.label(), module.versionCode)
    val showNotice: Boolean
    val showAction: Boolean
    val noticeText: TextHolder
    val isUpdated = module.updated
    val updateReady get() = module.outdated && !isRemoved && isEnabled

    init {
        val isZygisk = module.isZygisk
        val isRiru = module.isRiru
        val zygiskUnloaded = isZygisk && module.zygiskUnloaded

        showNotice = zygiskUnloaded ||
            (Info.isZygiskEnabled && isRiru) ||
            (!Info.isZygiskEnabled && isZygisk)
        showAction = module.hasAction && !showNotice
        noticeText =
            when {
                zygiskUnloaded -> CoreR.string.zygisk_module_unloaded.asText()
                isRiru -> CoreR.string.suspend_text_riru.asText(CoreR.string.zygisk.asText())
                else -> CoreR.string.suspend_text_zygisk.asText(CoreR.string.zygisk.asText())
            }
    }
}

@Parcelize
class OnlineModuleSubject(
    override val module: OnlineModule,
    override val autoLaunch: Boolean,
    override val notifyId: Int = Notifications.nextId(),
) : Subject.Module() {
    override fun pendingIntent(context: Context) = FlashUtils.installIntent(context, file, notifyId)
}

class ModuleViewModel : AsyncLoadViewModel() {

    data class UiState(
        val loading: Boolean = true,
        val available: Boolean = false,
        val failed: Boolean = false,
        val failures: List<String> = emptyList(),
        val changing: Boolean = false,
        val modules: List<ModuleItem> = emptyList(),
    )

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            Info.isConnected.asFlow().collect {
                startLoading()
            }
        }
    }

    override suspend fun doLoadWork() {
        // Keep showing the current list while refreshing: loading is only true until the first
        // load finishes, so a refresh doesn't swap the list for a spinner and lose its scroll
        val inventory = LocalModule.inventory()
        val installed = (inventory as? LocalModule.Inventory.Read)?.modules
        if (installed != null) {
            val previous = _uiState.value.modules.associateBy { it.module.base.name }
            val modules = withContext(Dispatchers.IO) {
                installed.map { module ->
                    // Keep the update info of the same module version until it is fetched
                    // again, so update buttons don't disappear on every refresh
                    previous[module.base.name]?.module
                        ?.takeIf { it.id == module.id && it.versionCode == module.versionCode && it.version == module.version }
                        ?.let {
                            module.updateInfo = it.updateInfo
                            module.outdated = it.outdated
                        }
                    ModuleItem(module)
                }.also { items ->
                    val observed = items.associate {
                        it.target.directory to ObservedModule(it.target, it.isEnabled, it.module.metadataRead)
                    }
                    if (!ModuleHistory.reconcile(AppContext, observed)) showToast(CoreR.string.km_modules_history_failed)
                }
            }
            _uiState.update { it.copy(loading = false, available = true, failed = false, modules = modules) }
            loadUpdateInfo()
        } else {
            withContext(Dispatchers.IO) { ModuleHistory.reconcile(AppContext, null) }
            _uiState.update { it.copy(loading = false, available = false, modules = emptyList(),
                failed = inventory == LocalModule.Inventory.Failed) }
        }
    }

    private suspend fun loadUpdateInfo() {
        withContext(Dispatchers.IO) {
            // Never repeat network calls inside the retrying StateFlow update lambda.
            val fetched = _uiState.value.modules.map { it.module }.filter { it.fetch() }
            _uiState.update { state ->
                state.copy(modules = state.modules.map { item ->
                    if (fetched.any { it === item.module }) item.copy(showUpdate = item.module.updateInfo != null)
                    else item
                })
            }
        }
    }

    fun confirmLocalInstall(uri: Uri) {
        navigateTo(Route.Flash(Const.Value.FLASH_ZIP, uri.toString()))
    }

    fun runAction(dir: String, name: String) {
        navigateTo(Route.Action(dir, name))
    }

    private fun change(block: suspend () -> Boolean) {
        val state = _uiState.value
        if (state.changing || !state.available || !Info.env.isActive) return
        _uiState.update { it.copy(changing = true) }
        viewModelScope.launch {
            try {
                val success = withContext(Dispatchers.IO) { block() }
                if (!success) showToast(CoreR.string.km_modules_change_failed)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                showToast(CoreR.string.km_modules_change_failed)
                reload()
            } finally {
                _uiState.update { it.copy(changing = false) }
            }
        }
    }

    private fun record(event: ModuleEvent) {
        if (!ModuleHistory.add(AppContext, event)) showToast(CoreR.string.km_modules_history_failed)
    }

    // The selection or confirmation may predate an external replacement at this path.
    private fun ModuleItem.stillInstalled(): Boolean {
        if (!module.base.isDirectory) return false
        val current = LocalModule(module.base)
        return current.metadataRead && module.metadataRead && current.id == target.id &&
            current.versionCode == target.code && current.version == module.version && current.remove == isRemoved
    }

    private fun setEnabled(item: ModuleItem, enabled: Boolean): Boolean {
        val module = item.module
        val actual = try {
            if (!item.stillInstalled() || item.isRemoved) null
            else {
                module.enable = enabled
                module.enable
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val action = if (enabled) ModuleOperation.ENABLE else ModuleOperation.DISABLE
        record(ModuleEvent(action, actual == enabled, module.name, versionLabel(module.version, module.versionCode),
            target = item.target))
        if (actual == null) return false
        _uiState.update { state ->
            state.copy(modules = state.modules.map {
                if (it.target == item.target) it.copy(isEnabled = actual) else it
            })
        }
        return actual == enabled
    }

    fun toggleEnabled(item: ModuleItem) = change {
        setEnabled(item, !item.isEnabled).also { if (!it) reload() }
    }

    fun toggleRemove(item: ModuleItem) = change {
        val module = item.module
        val requested = !item.isRemoved
        val action = if (requested) ModuleOperation.REMOVE else ModuleOperation.RESTORE
        val event = ModuleEvent(action, false, module.name, versionLabel(module.version, module.versionCode),
            target = item.target)
        val actual = try {
            if (!item.stillInstalled()) null else {
                module.remove = requested
                module.remove
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (actual == null) {
            record(event)
            reload()
            return@change false
        }
        _uiState.update { state ->
            state.copy(modules = state.modules.map {
                if (it.target == item.target) it.copy(isRemoved = actual) else it
            })
        }
        val success = requested == actual
        record(event.copy(success = success))
        success
    }

    fun dismissFailures() = _uiState.update { it.copy(failures = emptyList()) }

    fun disable(selection: List<ModuleItem>) = change {
        val failures = mutableListOf<String>()
        for (item in selection) {
            if (!setEnabled(item, false)) failures += "${item.module.name.label()} · ${item.target.directory}"
        }
        _uiState.update { it.copy(failures = failures) }
        val success = failures.isEmpty()
        if (success) showToast(CoreR.string.km_modules_disabled)
        else reload()
        success
    }
}
