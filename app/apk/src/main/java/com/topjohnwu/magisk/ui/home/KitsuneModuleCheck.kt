package com.topjohnwu.magisk.ui.home

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.topjohnwu.magisk.core.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

private object LocalZip : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private fun isDirectory(path: String) = try {
    OsConstants.S_ISDIR(Os.lstat(path).st_mode)
} catch (_: ErrnoException) {
    false
}

@Composable
fun KitsuneModuleCheck(modifier: Modifier = Modifier) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var check by remember { mutableStateOf<Job?>(null) }
    var result by remember { mutableStateOf<ModuleZipCheck?>(null) }
    val picker = rememberLauncherForActivityResult(LocalZip) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        check?.cancel()
        result = null
        check = scope.launch {
            val report = try {
                runInterruptible(Dispatchers.IO) {
                    if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
                        return@runInterruptible ModuleZipCheck.Unreadable
                    }
                    val fd = resolver.openFileDescriptor(uri, "r")
                        ?: return@runInterruptible ModuleZipCheck.Unreadable
                    ParcelFileDescriptor.AutoCloseInputStream(fd).use {
                        val layout = ModuleZipCheck.inspect(it.channel)
                        if (layout is ModuleZipCheck.Module) layout.checkDevice(::isDirectory) else layout
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ModuleZipCheck.Unreadable
            }
            ensureActive()
            result = report
            check = null
        }
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.kitsune_check_title), style = MaterialTheme.typography.titleLarge)
            Text(
                stringResource(R.string.kitsune_check_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (check != null) LinearProgressIndicator(Modifier.fillMaxWidth())
            result?.let { report ->
                val ordinary = report is ModuleZipCheck.Module &&
                    report.extensions.isEmpty() && report.unconfirmed.isEmpty()
                val message = when (report) {
                    is ModuleZipCheck.Module -> {
                        val notes = mutableListOf<String>()
                        if (report.skipMount) {
                            notes.add(stringResource(R.string.kitsune_check_skip))
                        } else if (report.assets.isNotEmpty()) {
                            val visible = report.assets - report.unconfirmed
                            if (visible.isNotEmpty()) {
                                notes.add(stringResource(R.string.kitsune_check_assets, visible.sorted().joinToString()))
                            }
                            if (report.unconfirmed.isNotEmpty()) {
                                notes.add(stringResource(R.string.kitsune_check_unconfirmed, report.unconfirmed.sorted().joinToString()))
                            }
                        }
                        if (report.extensions.isNotEmpty()) {
                            notes.add(stringResource(R.string.kitsune_check_unsupported, report.extensions.joinToString()))
                        }
                        if (notes.isEmpty()) stringResource(R.string.kitsune_check_standard)
                        else notes.joinToString("\n")
                    }
                    ModuleZipCheck.Invalid -> stringResource(R.string.kitsune_check_invalid)
                    ModuleZipCheck.Unreadable -> stringResource(R.string.kitsune_check_unreadable)
                    ModuleZipCheck.MissingManifest -> stringResource(R.string.kitsune_check_missing)
                    ModuleZipCheck.TooLarge -> stringResource(R.string.kitsune_check_limit)
                }
                Text(
                    message,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (ordinary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                )
            }
            FilledTonalButton(onClick = {
                if (check == null) {
                    try {
                        picker.launch(arrayOf("application/zip", "application/x-zip-compressed"))
                    } catch (_: android.content.ActivityNotFoundException) {
                        result = ModuleZipCheck.Unreadable
                    }
                } else {
                    check?.cancel()
                    check = null
                }
            }) {
                Text(stringResource(if (check == null) R.string.kitsune_check_pick else android.R.string.cancel))
            }
        }
    }
}
