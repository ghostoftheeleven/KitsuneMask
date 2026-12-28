package com.topjohnwu.magisk.ui.settings

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.topjohnwu.magisk.core.Config
import com.topjohnwu.magisk.core.Info
import com.topjohnwu.magisk.core.R
import com.topjohnwu.magisk.core.backup.ModuleRecord
import com.topjohnwu.magisk.core.backup.PortableSettings
import com.topjohnwu.magisk.core.backup.SettingsArchive
import com.topjohnwu.magisk.core.model.module.LocalModule
import com.topjohnwu.magisk.core.utils.LocaleSetting
import com.topjohnwu.magisk.ui.ThemeState
import com.topjohnwu.magisk.ui.component.SettingsSwitch
import com.topjohnwu.magisk.ui.home.ManagerUpdateMonitor
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun portableLanguage() = LocaleSetting.instance.appLocale?.toLanguageTag().orEmpty()

private suspend fun currentSettings(): PortableSettings = withContext(Dispatchers.IO) {
    val modules = if (Info.env.isActive && LocalModule.loaded()) {
        LocalModule.installed().map {
            ModuleRecord(it.id, it.name, it.version, it.versionCode)
        }
    } else emptyList()
    PortableSettings(portableLanguage(), Config.colorMode, Config.managerUpdates, modules)
}

private fun setLanguage(context: Context, value: String) {
    if (Build.VERSION.SDK_INT >= 33 && LocaleSetting.useLocaleManager) {
        val locales = context.getSystemService(LocaleManager::class.java) ?: error("No locale manager")
        locales.applicationLocales = LocaleList.forLanguageTags(value)
    } else {
        LocaleSetting.instance.setLocale(value)
    }
}

private suspend fun writePreferences(settings: PortableSettings) = withContext(Dispatchers.IO) {
    val edit = Config.prefs.edit()
        .putInt(Config.Key.COLOR_MODE, settings.color)
        .putBoolean(Config.Key.MANAGER_UPDATES, settings.checkAtStartup)
    if (!LocaleSetting.useLocaleManager) edit.putString(Config.Key.LOCALE, settings.language)
    check(edit.commit())
}

// Finish the transaction even if applying the language recreates this Activity.
private suspend fun restore(context: Context, old: PortableSettings, next: PortableSettings) =
    withContext(NonCancellable + Dispatchers.Main.immediate) {
        try {
            writePreferences(next)
            ThemeState.colorMode = next.color
            ManagerUpdateMonitor.refreshSettings()
            if (next.language != old.language) setLanguage(context, next.language)
        } catch (e: Exception) {
            writePreferences(old)
            ThemeState.colorMode = old.color
            ManagerUpdateMonitor.refreshSettings()
            if (portableLanguage() != old.language) setLanguage(context, old.language)
            throw e
        }
    }

@Composable
internal fun BackupScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var current by remember { mutableStateOf<PortableSettings?>(null) }
    var preview by remember { mutableStateOf<PortableSettings?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableIntStateOf(0) }
    var reload by remember { mutableIntStateOf(0) }

    fun runTask(success: Int, failure: Int, task: suspend () -> Unit) {
        if (busy) return
        busy = true
        status = 0
        scope.launch {
            status = try {
                task()
                success
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failure
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(reload) {
        runTask(0, R.string.km6_read_failed) { current = currentSettings() }
    }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) runTask(R.string.km6_backup_saved, R.string.km6_save_failed) {
            val settings = currentSettings()
            withContext(Dispatchers.IO) {
                require(uri.scheme == "content")
                val bytes = SettingsArchive.encode(settings)
                requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
            }
            current = settings
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runTask(0, R.string.km6_invalid) {
            preview = null
            val archive = withContext(Dispatchers.IO) {
                require(uri.scheme == "content")
                requireNotNull(context.contentResolver.openInputStream(uri)).use(SettingsArchive::decode)
            }
            val language = SettingsArchive.language(archive.language, LocaleSetting.available.tags.toList())
            val mode = if (Build.VERSION.SDK_INT < 31 && archive.color < 3) archive.color + 3 else archive.color
            current = currentSettings()
            preview = archive.copy(language = language, color = mode)
        }
    }
    val from = current
    val to = preview
    ToolPage(R.string.km6_backup, onBack, if (busy || to != null) null else ({ reload++ })) {
        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        val message = status
        if (message != 0) item {
            val success = message == R.string.km6_backup_saved || message == R.string.km6_applied
            Text(stringResource(message), color = if (success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
        }
        if (to == null) {
            item {
                ToolCard {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(stringResource(R.string.km6_backup_info), style = MaterialTheme.typography.bodyMedium)
                        Text(stringResource(R.string.km6_excluded), style = MaterialTheme.typography.bodySmall)
                        if (!Info.env.isActive) {
                            Text(stringResource(R.string.km6_not_active), style = MaterialTheme.typography.bodySmall)
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(enabled = !busy && from != null, onClick = {
                                runCatching { create.launch("Kitsune-settings.json") }
                                    .onFailure { status = R.string.km6_no_picker }
                            }) { Text(stringResource(R.string.km6_export)) }
                            FilledTonalButton(enabled = !busy, onClick = {
                                runCatching { open.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
                                    .onFailure { status = R.string.km6_no_picker }
                            }) { Text(stringResource(R.string.km6_choose)) }
                        }
                    }
                }
            }
        }
        if (from != null) {
            item {
                key(from, to) {
                    Choices(from, to, busy, onCancel = {
                        preview = null
                        status = 0
                    }) { selected ->
                        runTask(R.string.km6_applied, R.string.km6_restore_failed) {
                            restore(context, from, selected)
                            current = selected
                            preview = null
                        }
                    }
                }
            }
            val inventory = (to ?: from).modules
            if (inventory.isNotEmpty()) {
                item {
                    Text(stringResource(R.string.km6_module_list, inventory.size), style = MaterialTheme.typography.titleMedium)
                    if (to != null) Text(stringResource(R.string.km6_module_note), style = MaterialTheme.typography.bodySmall)
                }
                val installed = from.modules.associateBy { it.id }
                items(inventory) { item ->
                    ToolCard {
                        Column(Modifier.padding(16.dp)) {
                            Text(item.name, style = MaterialTheme.typography.titleSmall)
                            Text("${item.id} · ${item.version} (${item.code})", style = MaterialTheme.typography.bodySmall)
                            if (to != null) {
                                val local = installed[item.id]
                                val comparison = when {
                                    local == null -> stringResource(R.string.km6_not_installed)
                                    local.code == item.code && local.version == item.version -> stringResource(R.string.km6_unchanged)
                                    else -> stringResource(R.string.km6_installed, "${local.version} (${local.code})")
                                }
                                Text(comparison, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Choices(
    current: PortableSettings,
    preview: PortableSettings?,
    busy: Boolean,
    onCancel: () -> Unit,
    onApply: (PortableSettings) -> Unit,
) {
    val next = preview ?: current
    val colors = stringArrayResource(R.array.color_mode)
    val system = stringResource(R.string.system_default)
    fun language(tag: String) = if (tag.isEmpty()) system else Locale.forLanguageTag(tag).let { it.getDisplayName(it) }
    val on = stringResource(R.string.km6_on)
    val off = stringResource(R.string.km6_off)
    val rows = listOf(
        Triple(R.string.language, language(current.language), language(next.language)),
        Triple(R.string.settings_color_mode, colors[current.color], colors[next.color]),
        Triple(R.string.km6_startup, if (current.checkAtStartup) on else off, if (next.checkAtStartup) on else off),
    )
    var checked by remember { mutableStateOf(rows.map { it.second != it.third }) }
    ToolCard {
        Text(
            stringResource(if (preview == null) R.string.km6_export_current else R.string.km6_import_preview),
            modifier = Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium,
        )
        rows.forEachIndexed { index, (title, old, target) ->
            if (preview == null || old == target) {
                Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
                    Text(stringResource(title), style = MaterialTheme.typography.bodyLarge)
                    Text(old, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                SettingsSwitch(
                    title = stringResource(title), summary = stringResource(R.string.km6_change, old, target),
                    checked = checked[index], enabled = !busy,
                ) { enabled -> checked = checked.toMutableList().also { it[index] = enabled } }
            }
        }
        if (preview != null) {
            if (rows.none { it.second != it.third }) {
                Text(stringResource(R.string.km6_same), Modifier.padding(horizontal = 16.dp))
            }
            FlowRow(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !busy && checked.any { it },
                    onClick = { onApply(current.withChoices(next, checked[0], checked[1], checked[2])) },
                ) { Text(stringResource(R.string.km6_apply)) }
                TextButton(enabled = !busy, onClick = onCancel) { Text(stringResource(android.R.string.cancel)) }
            }
        }
    }
}
