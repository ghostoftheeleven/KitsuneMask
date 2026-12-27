package com.topjohnwu.magisk.ui.home

import android.content.ActivityNotFoundException
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.motionEventSpy
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import com.topjohnwu.magisk.core.Const
import com.topjohnwu.magisk.core.Info
import com.topjohnwu.magisk.core.R
import com.topjohnwu.magisk.core.model.su.GrantConfirmation
import dev.kitsunemask.bridge.packages.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class Choice(val client: PackageClient, val mode: AccessMode)

private fun PackageClient.scopeText(): Int? = when (name) {
    "io.github.samolego.canta" -> R.string.km_packages_remove
    "dev.zwander.installwithoptions" -> R.string.km_packages_install
    else -> null
}

private fun AccessMode.title() = when (this) {
    AccessMode.ADB -> R.string.km_packages_adb
    AccessMode.ROOT -> R.string.km_packages_root
}

@Composable
internal fun PackageAccessCard() {
    if (Build.VERSION.SDK_INT < 28 || Const.USER_ID != 0 || Info.isHeadlessSystemUser) return
    val state by PackageAccess.state.collectAsStateWithLifecycle()
    var expanded by rememberSaveable { mutableStateOf(false) }
    val idle = state.stage == Stage.IDLE
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    )) {
        Row(
            Modifier.fillMaxWidth()
                .clickable(enabled = idle, role = Role.Button) { expanded = !expanded }
                .padding(18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.km_packages_title), style = MaterialTheme.typography.titleLarge)
                if (idle && !expanded) {
                    Text(stringResource(R.string.km_packages_summary), style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (idle) {
                Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
            }
        }
        if (expanded || !idle) {
            Column(
                Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (idle) PackageChoices() else PackageSession(state)
            }
        }
    }
}

@Composable
private fun PackageChoices() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var clients by remember { mutableStateOf<List<PackageClient>?>(null) }
    // Never restore a pending decision after leaving Kitsune, even for the same UID.
    var pending by remember { mutableStateOf<Choice?>(null) }
    LifecycleResumeEffect(context) {
        val work = scope.launch {
            clients = withContext(Dispatchers.IO) {
                PackageAccess.clients(context).filter { it.scopeText() != null }
            }
        }
        onPauseOrDispose {
            pending = null
            work.cancel()
            clients = null
        }
    }
    val available = clients
    if (available == null) {
        Text(stringResource(R.string.loading))
        return
    }
    if (available.isEmpty()) Text(stringResource(R.string.km_packages_empty))
    available.forEach { client ->
        val scopeText = client.scopeText() ?: return@forEach
        key(client) {
            Text(client.label, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(scopeText), style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AccessMode.entries.forEach { mode ->
                    FilledTonalButton(
                        enabled = mode == AccessMode.ADB || Info.env.isActive,
                        onClick = dropUnlessResumed {
                            if (pending == null) pending = Choice(client, mode)
                        }
                    ) { Text(stringResource(mode.title())) }
                }
            }
        }
    }
    Text(
        stringResource(if (Info.env.isActive) R.string.km_packages_su else R.string.km_packages_no_root),
        style = MaterialTheme.typography.bodySmall,
    )
    pending?.let { choice ->
        key(choice) {
            PackageConfirmation(
                choice,
                dismiss = { if (pending === choice) pending = null },
                approve = dropUnlessResumed {
                    if (pending !== choice || PackageAccess.state.value.stage != Stage.IDLE) return@dropUnlessResumed
                    pending = null
                    if (choice.client !in available || (choice.mode == AccessMode.ROOT && !Info.env.isActive) ||
                        !PackageAccess.allow(context, choice.client, choice.mode)
                    ) {
                        Toast.makeText(context, R.string.km_packages_changed, Toast.LENGTH_SHORT).show()
                    } else if (choice.mode == AccessMode.ROOT) {
                        connectRoot(context, choice.client)
                    }
                },
            )
        }
    }
}

@Composable
private fun PackageSession(state: AccessState) {
    val context = LocalContext.current
    val client = state.client
    val mode = state.mode
    if (state.stage == Stage.ERROR || client == null || mode == null) {
        Text(stringResource(R.string.km_packages_error), color = MaterialTheme.colorScheme.error)
        OutlinedButton(onClick = {
            if (PackageAccess.state.value === state) PackageAccess.revoke()
        }) { Text(stringResource(R.string.km_packages_back)) }
        return
    }
    val status = when {
        state.stage == Stage.ACTIVE -> R.string.km_packages_active
        mode == AccessMode.ADB -> R.string.km_packages_waiting
        else -> R.string.km_packages_connecting
    }
    Text(stringResource(status), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.km_packages_session, client.label, stringResource(mode.title())))
    var now by remember(state) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(state) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            if (now >= state.expiresAt) break
            delay(minOf(state.expiresAt - now, 1000L))
        }
        if (PackageAccess.state.value === state) PackageAccess.revoke()
    }
    val remaining = GrantConfirmation.secondsLeft(state.expiresAt, now)
    Text(stringResource(R.string.km_packages_remaining, remaining / 60, remaining % 60))
    if (state.stage == Stage.WAITING && mode == AccessMode.ADB) Text(stringResource(R.string.km_packages_usb))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.stage == Stage.ACTIVE) {
            FilledTonalButton(onClick = dropUnlessResumed {
                if (PackageAccess.state.value === state && SystemClock.elapsedRealtime() < state.expiresAt) {
                    openClient(context, client)
                }
            }) { Text(stringResource(R.string.km_packages_open)) }
        }
        OutlinedButton(onClick = {
            if (PackageAccess.state.value === state) PackageAccess.revoke()
        }) { Text(stringResource(R.string.km_packages_revoke)) }
    }
}

private fun openClient(context: Context, client: PackageClient) {
    try {
        val intent = context.packageManager.getLaunchIntentForPackage(client.name)
        if (intent != null && intent.component?.packageName == client.name) {
            context.startActivity(intent)
            return
        }
    } catch (_: ActivityNotFoundException) {
        // The app may have changed after the session started.
    } catch (_: SecurityException) {
        // Android can restrict app launches for the current profile.
    }
    PackageAccess.revoke()
    Toast.makeText(context, R.string.km_packages_changed, Toast.LENGTH_SHORT).show()
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun PackageConfirmation(choice: Choice, dismiss: () -> Unit, approve: () -> Unit) {
    val context = LocalContext.current
    val client = choice.client
    val scope = client.scopeText() ?: return
    var displayed by remember { mutableLongStateOf(-1L) }
    var now by remember { mutableLongStateOf(-1L) }
    var obscured by remember { mutableStateOf(false) }
    val start = displayed
    val deadline = start + 60_000L
    if (start >= 0L) LaunchedEffect(deadline) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            if (now >= deadline) break
            delay(minOf(deadline - now, 1000L))
        }
        dismiss()
    }
    AlertDialog(
        modifier = Modifier.onGloballyPositioned {
            if (displayed < 0L) displayed = SystemClock.elapsedRealtime()
        }.motionEventSpy { event ->
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED
            } else MotionEvent.FLAG_WINDOW_IS_OBSCURED
            if (!obscured && event.flags and flags != 0) {
                obscured = true
                dismiss()
                Toast.makeText(context, R.string.kitsune_obscured, Toast.LENGTH_SHORT).show()
            }
        },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = dismiss,
        title = {
            val view = LocalView.current
            DisposableEffect(view) {
                val window = (view.parent as? DialogWindowProvider)?.window
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) window?.setHideOverlayWindows(true)
                onDispose {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) window?.setHideOverlayWindows(false)
                }
            }
            Text(stringResource(R.string.km_packages_confirm))
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                Text(client.label, style = MaterialTheme.typography.titleMedium)
                Text(client.name)
                Text(stringResource(R.string.km_packages_uid, client.uid))
                Text(stringResource(choice.mode.title()), color = MaterialTheme.colorScheme.primary)
                Text(stringResource(scope))
                Text(stringResource(R.string.km_packages_scope))
                val seconds = if (now < 0L) 60 else GrantConfirmation.secondsLeft(deadline, now)
                Text(stringResource(R.string.kitsune_expiring, seconds))
            }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(android.R.string.cancel)) } },
        confirmButton = {
            TextButton(
                enabled = GrantConfirmation.canConfirm(start, deadline, now, obscured),
                onClick = {
                    if (GrantConfirmation.canConfirm(start, deadline, SystemClock.elapsedRealtime(), obscured)) {
                        approve()
                    } else dismiss()
                },
            ) { Text(stringResource(R.string.kitsune_grant_confirm)) }
        },
    )
}
