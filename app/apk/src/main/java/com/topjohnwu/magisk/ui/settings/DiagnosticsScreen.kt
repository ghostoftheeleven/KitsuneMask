package com.topjohnwu.magisk.ui.settings

import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.topjohnwu.magisk.core.BuildConfig
import com.topjohnwu.magisk.core.Info
import com.topjohnwu.magisk.core.R
import com.topjohnwu.magisk.core.model.module.LocalModule
import com.topjohnwu.magisk.ui.home.ManagerUpdateMonitor
import com.topjohnwu.magisk.ui.home.WirelessFailure
import com.topjohnwu.magisk.ui.home.message
import com.topjohnwu.magisk.ui.home.pairChannelLabel
import com.topjohnwu.magisk.ui.home.shizukuAvailable
import com.topjohnwu.magisk.ui.home.shizukuDiagnostics
import com.topjohnwu.magisk.ui.home.updateDiagnostics
import com.topjohnwu.magisk.ui.module.ModuleHistory
import com.topjohnwu.magisk.ui.module.labelResource
import dev.kitsunemask.bridge.service.HistoryState
import dev.kitsunemask.bridge.service.ServiceClient
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Never concatenate system properties, exception messages or logs into a shared report. */
internal object DiagnosticsPolicy {
    private val version = Regex("""^\d{1,3}(?:\.\d{1,4}){0,2}(?=$|[-+._ ])""")
    private val time = Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z""")
    private val abis = setOf("arm64-v8a", "armeabi-v7a", "armeabi", "x86", "x86_64", "riscv64")
    fun version(raw: String): String? = version.find(raw)?.value
    fun abi(raw: List<String>) = raw.filter { it in abis }.distinct().joinToString(", ").ifEmpty { "—" }
    fun timestamp(raw: String?) = raw?.takeIf { time.matches(it) }

    data class AccessRecord(val action: String, val time: Long? = null, val beforeInstall: Boolean = false)

    fun lastAccessEvent(history: HistoryState, installedAt: Long?): AccessRecord {
        if (history.failed) return AccessRecord("unknown")
        val last = history.events.firstOrNull() ?: return AccessRecord("none")
        return AccessRecord(last.action.wire, last.time, installedAt != null && last.time < installedAt)
    }
}

private data class Section(val title: String, val values: List<Pair<String, String>>)

private fun List<Section>.report() = joinToString("\n\n") { group ->
    group.title + "\n" + group.values.joinToString("\n") { (label, value) -> "$label · $value" }
}

private fun Context.status(code: String?): String = when (code) {
    "adb" -> getString(R.string.km_service_mode_adb)
    "root" -> getString(R.string.km_service_mode_root)
    "on" -> getString(R.string.km6_on)
    "off" -> getString(R.string.km6_off)
    "none" -> getString(R.string.km6_none)
    "legacy" -> getString(R.string.km6_legacy)
    "stopped" -> getString(R.string.km6_stopped)
    "unsupported" -> getString(R.string.km6_unsupported)
    "not_required" -> getString(R.string.km6_not_required)
    "granted" -> getString(R.string.km6_granted)
    "denied" -> getString(R.string.km6_denied)
    "idle" -> getString(R.string.km6_idle)
    "searching" -> getString(R.string.km6_searching)
    "found" -> getString(R.string.km6_found)
    "timeout" -> getString(R.string.km6_timeout)
    "offline" -> getString(R.string.km7_wifi_offline)
    "failed" -> getString(R.string.km6_failed)
    "success" -> getString(R.string.km6_success)
    "available" -> getString(R.string.km6_available)
    "current" -> getString(R.string.km6_current)
    "ahead" -> getString(R.string.km6_ahead)
    "network" -> getString(R.string.km6_network)
    "limited" -> getString(R.string.km6_limited)
    "invalid" -> getString(R.string.km6_bad_release)
    "install" -> getString(R.string.km6_install)
    "update" -> getString(R.string.km6_update)
    "remove" -> getString(R.string.km6_remove)
    "restore" -> getString(R.string.km6_restore)
    "disable_all" -> getString(R.string.km6_disable_all)
    "enable" -> getString(R.string.km7_enable)
    "disable" -> getString(R.string.km7_disable)
    "request" -> getString(R.string.km6_request)
    "allow" -> getString(R.string.km6_allow)
    "decline" -> getString(R.string.km_history_declined)
    "block" -> getString(R.string.km_history_blocked)
    "unblock" -> getString(R.string.km_history_unblocked)
    "revoke" -> getString(R.string.km_history_revoked)
    "expire" -> getString(R.string.km_history_expired)
    "invalidate" -> getString(R.string.km_history_invalidated)
    else -> getString(R.string.km6_unknown)
}

private suspend fun Context.snapshot(): List<Section> = withContext(Dispatchers.IO) {
    val result = mutableListOf<Section>()
    val unknown = getString(R.string.km6_unknown)
    fun section(label: Int, block: MutableList<Pair<String, String>>.() -> Unit) {
        result.add(Section(getString(label), buildList(block)))
    }
    fun MutableList<Pair<String, String>>.row(label: Int, value: String?) {
        add(getString(label) to (value ?: unknown))
    }
    val date = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    val service = if (shizukuAvailable) shizukuDiagnostics(this@snapshot) else emptyMap()
    val updates = updateDiagnostics(this@snapshot)
    val modules = ModuleHistory.summary(this@snapshot)
    val installedAt = ManagerUpdateMonitor.history(this@snapshot).firstOrNull()?.installedAt
    val access = DiagnosticsPolicy.lastAccessEvent(ServiceClient.historyState.value, installedAt)
    val installed = (LocalModule.inventory() as? LocalModule.Inventory.Read)?.modules
    section(R.string.km6_device) {
        row(R.string.km6_system, "${DiagnosticsPolicy.version(Build.VERSION.RELEASE) ?: "—"} (API ${Build.VERSION.SDK_INT})")
        row(R.string.km6_kernel, kernelVersion)
        row(R.string.km6_abi, DiagnosticsPolicy.abi(Build.SUPPORTED_ABIS.toList()))
        row(R.string.km6_runtime, getString(if (Info.isEmulator) R.string.km6_emulator else R.string.km6_hardware))
    }
    section(R.string.km6_services) {
        row(R.string.km6_manager, "${BuildConfig.APP_VERSION_NAME} (${BuildConfig.MANAGER_VERSION_CODE})")
        val magisk = Info.env
        row(R.string.magisk, if (magisk.isActive) {
            DiagnosticsPolicy.version(magisk.versionString)?.let { "$it (${magisk.versionCode})" }
                ?: magisk.versionCode.toString()
        } else getString(R.string.km6_inactive))
        row(R.string.km6_available_modules, installed?.size?.toString())
        row(R.string.km6_active_modules, installed?.count { it.enable && !it.remove }?.toString())
        if (Info.env.isActive) row(R.string.zygisk, status(if (Info.isZygiskEnabled) "on" else "off"))
    }
    if (service.isNotEmpty()) section(R.string.km8_shizuku_now) {
        row(R.string.km_shizuku_service, status(service["service"]))
        val version = service["version"]
        row(R.string.km6_service_version, version?.toIntOrNull()?.toString() ?: status(version))
        row(R.string.km6_grants, service["accessCount"]?.toIntOrNull()?.toString())
        if (Build.VERSION.SDK_INT >= 30) {
            row(R.string.km6_notifications, getString(pairChannelLabel(service["pairNotifications"])))
        }
        row(R.string.km6_shz_notifications, status(service["promptNotifications"]))
        row(R.string.km6_local_network, status(service["localNetwork"]))
        row(R.string.km6_debugging, status(service["wirelessDebugging"]))
        if (Build.VERSION.SDK_INT >= 30) row(R.string.km7_wifi_label, status(service["wifi"]))
        row(R.string.km6_discovery, status(service["discovery"]))
        val failure = WirelessFailure.restore(service["lastFailure"])
        if (failure != null) row(R.string.km6_failure, getString(failure.message))
    }
    if (service.isNotEmpty()) section(R.string.km8_access_history) {
        row(R.string.km8_last_event, status(access.action))
        access.time?.let { row(R.string.km6_permission_time, date.format(Date(it))) }
        if (access.beforeInstall) row(R.string.km8_event_period, getString(R.string.km8_before_install))
    }
    section(R.string.km6_recent) {
        row(R.string.km8_installed_at, installedAt?.let { date.format(Date(it)) })
        row(R.string.km6_last_check, status(updates["manager.lastCheck"]))
        row(R.string.km6_last_check_time, DiagnosticsPolicy.timestamp(updates["manager.lastCheckAt"]))
        row(R.string.km6_background, status(updates["manager.backgroundChecks"]))
        row(R.string.km6_module_action, status(modules.latest ?: "none"))
        modules.success?.let { success ->
            val result = modules.outcome?.labelResource()?.let { getString(it) }
            row(R.string.km6_module_result, result ?: status(if (success) "success" else "failed"))
        }
        modules.timeMs?.let { row(R.string.km6_module_time, date.format(Date(it))) }
    }
    result
}

@Composable
internal fun DiagnosticsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val stackValues = LocalWindowInfo.current.containerDpSize.width < 80.dp + 200.dp * LocalDensity.current.fontScale
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var sections by remember { mutableStateOf<List<Section>>(emptyList()) }
    var status by remember { mutableIntStateOf(0) }
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        tick++
        onPauseOrDispose {}
    }
    LaunchedEffect(tick) {
        if (pending != null) return@LaunchedEffect
        try {
            sections = context.snapshot()
            if (status == R.string.km6_read_failed) status = 0
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            status = R.string.km6_read_failed
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val text = pending
        pending = null
        if (uri != null && text != null) {
            saving = true
            scope.launch {
                status = try {
                    withContext(Dispatchers.IO) {
                        require(uri.scheme == "content")
                        requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use {
                            it.write(text)
                        }
                    }
                    R.string.km6_report_saved
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    R.string.km6_save_failed
                } finally {
                    saving = false
                }
            }
        }
    }
    ToolPage(R.string.km6_diagnostics, onBack, refresh = {
        status = 0
        tick++
    }) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.km6_privacy), style = MaterialTheme.typography.bodyMedium)
                FilledTonalButton(
                    enabled = sections.isNotEmpty() && pending == null && !saving && status != R.string.km6_read_failed,
                    onClick = {
                        pending = sections.report()
                        runCatching { save.launch("Kitsune-report.txt") }.onFailure {
                            status = R.string.km6_no_picker
                            pending = null
                        }
                    },
                ) { Text(stringResource(R.string.km6_save_report)) }
                if (status != 0) Text(stringResource(status), color = MaterialTheme.colorScheme.primary)
                if (saving || (sections.isEmpty() && status == 0)) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        sections.forEach { section ->
            item {
                ToolCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(section.title, style = MaterialTheme.typography.titleMedium)
                        for ((label, value) in section.values) {
                            if (stackValues) {
                                Column {
                                    Text(label, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(value, style = MaterialTheme.typography.bodyMedium)
                                }
                            } else {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                                        textAlign = TextAlign.End)
                                }
                            }
                        }
                    }
                }
            }
        }
        item { dev.kitsunemask.bridge.DebugAccessCard() }
    }
}
