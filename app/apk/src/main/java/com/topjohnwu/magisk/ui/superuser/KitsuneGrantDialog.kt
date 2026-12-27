package com.topjohnwu.magisk.ui.superuser

import android.os.SystemClock
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.topjohnwu.magisk.core.R
import com.topjohnwu.magisk.core.model.su.GrantDuration
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.util.Date

internal suspend fun waitForPolicyExpiry(until: Long) {
    // Recheck the wall clock periodically in case the time changed while asleep.
    while (true) {
        val remaining = until * 1000L - System.currentTimeMillis()
        if (remaining <= 0) return
        delay(minOf(remaining, 30_000L))
    }
}

@Composable
internal fun grantExpiry(until: Long): String {
    val date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
    return stringResource(R.string.kitsune_until, date.format(Date(until * 1000L)))
}

@Composable
internal fun KitsuneGrantDialog(
    app: SuGrantAppInfo,
    onDismiss: () -> Unit,
    onConfirm: (GrantDuration) -> Unit
) {
    var duration by remember(app) { mutableStateOf(GrantDuration.TEN) }
    val expires = remember(app) { SystemClock.elapsedRealtime() + 30_000L }
    LaunchedEffect(app) {
        delay(30_000L)
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(stringResource(R.string.kitsune_grant_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(app.label, style = MaterialTheme.typography.titleMedium, maxLines = 2)
                Text(app.packageName)
                Text("UID ${app.uid}", style = MaterialTheme.typography.labelLarge)
                if (app.isSharedUid) {
                    Text(stringResource(R.string.kitsune_shared_grant), color = MaterialTheme.colorScheme.error)
                }
                Text(
                    stringResource(R.string.kitsune_grant_scope),
                    modifier = Modifier.padding(vertical = 8.dp)
                )
                Column(Modifier.selectableGroup()) {
                    GrantDuration.entries.forEach { option ->
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .selectable(
                                    selected = duration == option,
                                    role = Role.RadioButton,
                                    onClick = { duration = option }
                                ),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(selected = duration == option, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Text(
                                if (option == GrantDuration.ALWAYS) stringResource(R.string.kitsune_forever)
                                else stringResource(R.string.kitsune_minutes, option.minutes)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (SystemClock.elapsedRealtime() < expires) onConfirm(duration) else onDismiss()
            }) {
                Text(stringResource(R.string.kitsune_grant_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        }
    )
}
