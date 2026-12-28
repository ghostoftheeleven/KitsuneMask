package com.topjohnwu.magisk.ui.home

import android.content.ActivityNotFoundException
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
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

    val release = state.release
    val hasUpdate = state.phase == Phase.AVAILABLE || state.phase == Phase.READY
    val label = when (state.phase) {
        Phase.IDLE -> null
        Phase.CHECKING -> stringResource(R.string.km_update_checking)
        Phase.CURRENT -> stringResource(R.string.km_update_current)
        Phase.AHEAD -> stringResource(R.string.km_update_ahead)
        Phase.AVAILABLE -> stringResource(R.string.km_update_available, release!!.version)
        Phase.DOWNLOADING -> stringResource(R.string.km_update_progress, state.progress)
        Phase.READY -> stringResource(R.string.km_update_verified, release!!.version)
        Phase.VERIFYING -> stringResource(R.string.km_update_verify)
    }
    if (label != null) {
        Text(
            label,
            Modifier.padding(top = 8.dp).semantics {
                if (state.phase != Phase.DOWNLOADING) liveRegion = LiveRegionMode.Polite
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    if (state.busy) {
        val indicator = Modifier.fillMaxWidth().padding(top = 6.dp)
        if (state.phase == Phase.DOWNLOADING) {
            LinearProgressIndicator(progress = { state.progress / 100f }, modifier = indicator)
        } else {
            LinearProgressIndicator(modifier = indicator)
        }
    }
    val error = state.error
    if (error != null) {
        Text(
            stringResource(error),
            Modifier.padding(top = 6.dp).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    } else if (hasUpdate) {
        Text(
            stringResource(R.string.km_update_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
                val size = Formatter.formatShortFileSize(context, release!!.apk.size)
                Text(stringResource(R.string.km_update_size, size))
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
            else -> FilledTonalButton(onClick = updates::check) {
                val description = stringResource(R.string.km_update_check)
                Text(
                    stringResource(R.string.km_update_check_short),
                    Modifier.clearAndSetSemantics { contentDescription = description },
                )
            }
        }
        if (hasUpdate) {
            IconButton(onClick = updates::check) {
                Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.km_update_check))
            }
        }
        TextButton(onClick = { openPage(release?.page ?: KitsuneRelease.releases) }) {
            Icon(
                painterResource(R.drawable.ic_github),
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.IconSize),
            )
            val description = stringResource(R.string.kitsune_releases)
            Text(
                stringResource(R.string.km_update_releases_short),
                Modifier.padding(start = ButtonDefaults.IconSpacing)
                    .clearAndSetSemantics { contentDescription = description },
            )
        }
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(automatic, role = Role.Switch) {
            Config.managerUpdates = it
            automatic = it
            if (it && state.phase == Phase.IDLE) updates.check()
        },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.km_update_at_start),
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Switch(checked = automatic, onCheckedChange = null)
    }
}
