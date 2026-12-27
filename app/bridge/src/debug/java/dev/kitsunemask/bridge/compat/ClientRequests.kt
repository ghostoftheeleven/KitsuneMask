package dev.kitsunemask.bridge.compat

import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.motionEventSpy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.kitsunemask.bridge.R
import kotlinx.coroutines.delay

@Composable
fun ClientRequests() {
    val clients by ClientService.prompts.collectAsStateWithLifecycle()
    // A queued request gets its own visible interval and cannot reuse a previous tap.
    clients.firstOrNull { !it.granted }?.let { request ->
        key(request) { ClientPrompt(request) }
    }
    for (client in clients.filter { it.granted }) key(client) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.ipc_allowed), style = MaterialTheme.typography.titleLarge)
                ClientIdentity(client, clock(client))
                OutlinedButton(onClick = { ClientService.respond(client, false) }) {
                    Text(stringResource(R.string.ipc_revoke))
                }
            }
        }
    }
}

@Composable
private fun clock(client: Consent): Long {
    var now by remember(client) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(client) {
        while (client.active(now)) {
            delay(250)
            now = SystemClock.elapsedRealtime()
        }
        ClientService.respond(client, false)
    }
    return now
}

@Composable
private fun ClientIdentity(client: Consent, now: Long) {
    Text(client.label, style = MaterialTheme.typography.titleMedium, maxLines = 2)
    Text(stringResource(R.string.ipc_identity, client.name, client.uid))
    Text(stringResource(if (client.granted) R.string.ipc_granted else R.string.ipc_scope))
    Text(stringResource(R.string.ipc_remaining, client.secondsLeft(now)),
        color = MaterialTheme.colorScheme.primary)
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun ClientPrompt(client: Consent) {
    var visibleSince by remember(client) { mutableLongStateOf(-1L) }
    LifecycleResumeEffect(client) {
        visibleSince = SystemClock.elapsedRealtime()
        onPauseOrDispose { visibleSince = -1L }
    }
    val now = clock(client)
    val deny = { ClientService.respond(client, false) }
    AlertDialog(
        modifier = Modifier.motionEventSpy { event ->
            val mask = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED
            } else MotionEvent.FLAG_WINDOW_IS_OBSCURED
            if (event.flags and mask != 0) deny()
        },
        onDismissRequest = deny,
        title = { Text(stringResource(R.string.ipc_request)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ClientIdentity(client, now)
            }
        },
        dismissButton = {
            OutlinedButton(onClick = deny) { Text(stringResource(R.string.ipc_deny)) }
        },
        confirmButton = {
            Button(
                enabled = client.canConfirm(now, visibleSince),
                onClick = { ClientService.respond(client, true, visibleSince) },
            ) {
                Text(stringResource(R.string.ipc_allow))
            }
        },
    )
}
