package com.topjohnwu.magisk.ui.home

import android.content.ActivityNotFoundException
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.topjohnwu.magisk.core.Config
import com.topjohnwu.magisk.core.KitsuneRelease
import com.topjohnwu.magisk.core.R
import com.topjohnwu.magisk.core.utils.RequestInstall
import com.topjohnwu.magisk.ui.home.ManagerUpdates.Phase
import kotlinx.coroutines.launch

@Composable
internal fun ManagerUpdatePanel(updates: ManagerUpdates, openPage: (String) -> Unit) {
    val state by updates.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var automatic by remember { mutableStateOf(Config.managerUpdates) }
    val permission = rememberLauncherForActivityResult(RequestInstall()) {
        // Several ROMs return RESULT_CANCELED even when the setting changed.
        scope.launch {
            val install = updates.installer(context) ?: return@launch
            if (owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                try {
                    context.startActivity(install)
                } catch (_: ActivityNotFoundException) {
                    updates.installError(permission = false)
                } catch (_: SecurityException) {
                    updates.installError(permission = true)
                }
            }
        }
    }

    Row(
        Modifier.fillMaxWidth().toggleable(automatic, role = Role.Switch) {
            Config.managerUpdates = it
            automatic = it
            if (it && state.phase == Phase.IDLE) updates.check()
        },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.km_update_at_start), Modifier.weight(1f))
        Switch(checked = automatic, onCheckedChange = null)
    }

    val release = state.release
    val label = when (state.phase) {
        Phase.IDLE -> null
        Phase.CHECKING -> stringResource(R.string.km_update_checking)
        Phase.CURRENT -> stringResource(R.string.km_update_current)
        Phase.AHEAD -> stringResource(R.string.km_update_ahead)
        Phase.AVAILABLE -> stringResource(R.string.km_update_available, release!!.version)
        Phase.DOWNLOADING -> stringResource(R.string.km_update_progress, state.progress)
        Phase.READY -> stringResource(R.string.km_update_verified) + " · " + release!!.version
        Phase.VERIFYING -> stringResource(R.string.km_update_verify)
    }
    if (label != null) {
        Text(label, Modifier.padding(vertical = 6.dp),
            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    }
    if (state.phase == Phase.DOWNLOADING) {
        LinearProgressIndicator(progress = { state.progress / 100f }, modifier = Modifier.fillMaxWidth())
    } else if (state.busy) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
    if (state.phase == Phase.AVAILABLE || state.phase == Phase.READY) {
        Text(stringResource(R.string.km_update_note),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    state.error?.let {
        Text(stringResource(it), Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
    }
    FlowRow(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (state.phase) {
            Phase.CHECKING, Phase.DOWNLOADING -> TextButton(onClick = updates::cancel) {
                Text(stringResource(android.R.string.cancel))
            }
            Phase.VERIFYING -> Unit
            Phase.AVAILABLE -> FilledTonalButton(onClick = updates::download) {
                Text(stringResource(R.string.km_update_size, Formatter.formatShortFileSize(context, release!!.apk.size)))
            }
            Phase.READY -> FilledTonalButton(onClick = {
                try {
                    permission.launch(Unit)
                } catch (_: ActivityNotFoundException) {
                    updates.installError(permission = false)
                } catch (_: SecurityException) {
                    updates.installError(permission = true)
                }
            }) { Text(stringResource(R.string.km_update_install)) }
            else -> FilledTonalButton(onClick = updates::check) { Text(stringResource(R.string.km_update_check)) }
        }
        if (state.phase == Phase.AVAILABLE || state.phase == Phase.READY) {
            TextButton(onClick = updates::check) { Text(stringResource(R.string.km_update_check)) }
        }
        TextButton(onClick = { openPage(release?.page ?: KitsuneRelease.releases) }) {
            Text(stringResource(R.string.kitsune_releases))
        }
    }
}
