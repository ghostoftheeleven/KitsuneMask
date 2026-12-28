package com.topjohnwu.magisk.ui.module

import android.net.Uri
import android.os.Build
import android.text.format.Formatter
import android.view.MotionEvent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.motionEventSpy
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.compose.dropUnlessResumed
import com.topjohnwu.magisk.core.Info
import com.topjohnwu.magisk.core.R
import com.topjohnwu.magisk.ui.home.ModuleZipCheck
import com.topjohnwu.magisk.ui.home.moduleLayoutSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun ModulePreviewDialog(uri: Uri, onDismiss: () -> Unit, onInstall: (Uri) -> Unit) = key(uri) {
    val context = LocalContext.current
    val session = remember { ModuleInspectionSession() }
    var inspection by remember { mutableStateOf<ModuleInspection?>(null) }
    var blocked by remember { mutableStateOf(false) }
    LaunchedEffect(session) {
        try {
            inspection = try {
                withContext(Dispatchers.IO) { session.inspect(context, uri) }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                ModuleInspection(ModuleArchive(ModuleZipCheck.Unreadable))
            }
            awaitCancellation()
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { session.discard() }
        }
    }

    val report = inspection
    AlertDialog(
        modifier = Modifier.motionEventSpy { event ->
            val flags = if (Build.VERSION.SDK_INT >= 29) {
                MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED
            } else MotionEvent.FLAG_WINDOW_IS_OBSCURED
            if (!blocked && event.flags and flags != 0) {
                blocked = true
                onDismiss()
                Toast.makeText(context, R.string.kitsune_obscured, Toast.LENGTH_SHORT).show()
            }
        },
        title = {
            val view = LocalView.current
            DisposableEffect(view) {
                val window = (view.parent as? DialogWindowProvider)?.window
                if (Build.VERSION.SDK_INT >= 31) window?.setHideOverlayWindows(true)
                onDispose {
                    if (Build.VERSION.SDK_INT >= 31) window?.setHideOverlayWindows(false)
                }
            }
            Text(stringResource(R.string.km_modules_preview))
        },
        onDismissRequest = onDismiss,
        text = {
            if (report == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                PreviewBody(report)
            }
        },
        dismissButton = {
            if (report?.canInstall == true || report == null) {
                TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
            }
        },
        confirmButton = {
            if (report?.canInstall == true) {
                Button(
                    enabled = !blocked,
                    onClick = dropUnlessResumed {
                        if (blocked) return@dropUnlessResumed
                        val checked = session.approve(report)
                        if (checked != null) {
                            blocked = true
                            onInstall(checked)
                        } else {
                            Toast.makeText(context, R.string.km_modules_unavailable, Toast.LENGTH_SHORT).show()
                            onDismiss()
                        }
                    },
                ) {
                    Text(stringResource(if (report.change == ModuleChange.UPDATE) R.string.update else R.string.install))
                }
            } else if (report != null) {
                TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.ok)) }
            }
        },
    )
}

@Composable
private fun PreviewBody(report: ModuleInspection) {
    val context = LocalContext.current
    val archive = report.archive
    val module = archive.manifest
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (report.name.isNotEmpty()) {
            Text("${report.name} · ${Formatter.formatFileSize(context, report.size)}",
                style = type.bodySmall, color = colors.onSurfaceVariant)
        }
        if (module != null) {
            Text(module.name, style = type.titleMedium)
            if (module.name != module.id) Text(module.id, style = type.bodySmall)
            if (module.author.isNotBlank()) Text(stringResource(R.string.km_modules_author, module.author))
            if (module.description.isNotBlank()) Text(module.description, style = type.bodyMedium)
            val change = report.change
            if (report.installed == null) {
                Text(stringResource(R.string.km_modules_version, module.displayVersion), color = colors.primary)
            } else {
                val changeLabel = when (change) {
                    ModuleChange.UPDATE -> R.string.km_modules_newer
                    ModuleChange.SAME -> R.string.km_modules_same
                    ModuleChange.DOWNGRADE -> R.string.km_modules_older
                    else -> R.string.km_modules_unknown
                }
                Text(
                    stringResource(changeLabel, report.installed, module.displayVersion),
                    color = if (change == ModuleChange.UPDATE) colors.primary else colors.error,
                )
            }
            HorizontalDivider()
        }
        val layout = archive.layout
        val warning = layout !is ModuleZipCheck.Module ||
            layout.extensions.isNotEmpty() || layout.unconfirmed.isNotEmpty()
        Text(moduleLayoutSummary(layout), color = if (warning) colors.error else colors.onSurfaceVariant)
        if (layout !is ModuleZipCheck.Module) return@Column
        if (module == null) {
            Text(stringResource(R.string.km_modules_bad_prop), color = colors.error)
            return@Column
        }
        if (archive.scripts) Text(stringResource(R.string.km_modules_scripts), color = colors.error)
        if (archive.zygiskAbis.isNotEmpty()) {
            if (Build.SUPPORTED_ABIS.none { it in archive.zygiskAbis }) {
                Text(stringResource(R.string.km_modules_abi), color = colors.error)
            }
            if (report.canInstall && !Info.isZygiskEnabled) {
                Text(stringResource(R.string.km_modules_zygisk), color = colors.error)
            }
        }
        if (report.conflicts.isNotEmpty()) {
            Text(
                stringResource(R.string.km_modules_conflicts, report.conflicts.size,
                    report.conflicts.take(5).joinToString()),
                color = colors.error,
            )
        }
        if (report.incomplete) Text(stringResource(R.string.km_modules_partial), color = colors.error)
        if (report.inventoryError) {
            Text(stringResource(R.string.km7_inventory_conflict), color = colors.error)
        } else if (!report.canInstall) {
            Text(stringResource(R.string.km_modules_unavailable), style = type.bodySmall)
        } else {
            Text(stringResource(R.string.km_modules_warning), style = type.bodySmall)
        }
    }
}
