package com.topjohnwu.magisk.ui.superuser

import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.widget.Toast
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.motionEventSpy
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import com.topjohnwu.magisk.core.Config
import com.topjohnwu.magisk.core.R
import com.topjohnwu.magisk.core.model.su.GrantConfirmation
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

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun KitsuneGrantDialog(
    app: SuGrantAppInfo,
    onDismiss: () -> Unit,
    onConfirm: (GrantDuration, Long) -> Unit
) {
    var duration by remember(app) { mutableStateOf(GrantDuration.TEN) }
    val context = LocalContext.current
    val timeout = remember(app) { GrantConfirmation.timeout(Config.confirmationTimeout) }
    val expires = remember(app) { SystemClock.elapsedRealtime() + timeout * 1000L }
    var remaining by remember(app) { mutableIntStateOf(timeout) }
    var obscured by remember(app) { mutableStateOf(false) }
    LaunchedEffect(expires) {
        while (true) {
            val now = SystemClock.elapsedRealtime()
            remaining = GrantConfirmation.secondsLeft(expires, now)
            if (remaining == 0) break
            delay(minOf(1000L, expires - now))
        }
        onDismiss()
    }
    AlertDialog(
        modifier = Modifier.motionEventSpy { event ->
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED
            } else {
                MotionEvent.FLAG_WINDOW_IS_OBSCURED
            }
            if (!obscured && event.flags and flags != 0) {
                obscured = true
                Toast.makeText(context, R.string.kitsune_obscured, Toast.LENGTH_SHORT).show()
                onDismiss()
            }
        },
        onDismissRequest = onDismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = {
            val view = LocalView.current
            DisposableEffect(view) {
                val window = (view.parent as? DialogWindowProvider)?.window
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) window?.setHideOverlayWindows(true)
                onDispose {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) window?.setHideOverlayWindows(false)
                }
            }
            Column {
                Text(stringResource(R.string.kitsune_grant_title))
                Text(
                    stringResource(R.string.kitsune_expiring, remaining),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        },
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
                if (GrantConfirmation.canConfirm(expires, SystemClock.elapsedRealtime(), obscured)) {
                    onConfirm(duration, expires)
                } else onDismiss()
            }) {
                Text(stringResource(R.string.kitsune_grant_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        }
    )
}
