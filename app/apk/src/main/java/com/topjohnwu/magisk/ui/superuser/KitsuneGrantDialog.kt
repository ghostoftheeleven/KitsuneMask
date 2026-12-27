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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import com.topjohnwu.magisk.core.Config
import com.topjohnwu.magisk.core.R
import com.topjohnwu.magisk.core.model.su.GrantConfirmation
import com.topjohnwu.magisk.core.model.su.GrantDuration
import com.topjohnwu.magisk.core.data.magiskdb.PolicyDao
import com.topjohnwu.magisk.core.model.su.SuPolicy
import com.topjohnwu.magisk.ui.component.BiometricAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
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
    val date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
    return stringResource(R.string.kitsune_until, date.format(Date(until * 1000L)))
}

@Composable
internal fun KitsuneGrantDialog(
    app: SuGrantAppInfo,
    onDismiss: () -> Unit,
    onConfirm: (GrantDuration, Long) -> Unit
) = key(app) {
    var duration by remember { mutableStateOf(GrantDuration.default) }
    GrantPrompt(
        label = app.label, packageName = app.packageName, uid = app.uid, shared = app.isSharedUid,
        titleId = R.string.kitsune_grant_title, onDismiss = onDismiss,
        onConfirm = { onConfirm(duration, it) },
    ) {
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
                        when (option) {
                            GrantDuration.ALWAYS -> stringResource(R.string.kitsune_forever)
                            GrantDuration.ONE -> stringResource(R.string.kitsune_one_minute)
                            else -> stringResource(R.string.kitsune_minutes, option.minutes)
                        }
                    )
                }
            }
        }
    }
}

/** Existing policies keep their exact deadline. Only a change to full access needs a prompt. */
@Composable
internal fun rememberPolicyToggle(
    viewModel: SuperuserViewModel,
    requireAuth: BiometricAuth,
    toggle: PolicyToggle,
): (PolicyItem) -> Unit {
    var pending by remember { mutableStateOf<PolicyItem?>(null) }
    pending?.let { item ->
        key(item) {
            GrantPrompt(
                label = item.appName, packageName = item.packageName,
                uid = PolicyDao.denormalizeUid(item.uid), shared = item.isSharedUid,
                titleId = if (item.isRestricted) R.string.kitsune_remove_restrictions else R.string.kitsune_grant_title,
                onDismiss = { pending = null },
                onConfirm = { expires ->
                    pending = null
                    requireAuth { viewModel.changePolicy(item, toggle, expires) }
                },
            ) {
                Text(if (item.until > 0) grantExpiry(item.until) else stringResource(R.string.kitsune_forever))
            }
        }
    }
    return { item ->
        if (toggle.target(item) == SuPolicy.ALLOW) pending = item
        else requireAuth { viewModel.changePolicy(item, toggle, null) }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun GrantPrompt(
    label: String,
    packageName: String,
    uid: Int,
    shared: Boolean,
    titleId: Int,
    onDismiss: () -> Unit,
    onConfirm: (Long) -> Unit,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val verifiedAt by produceState<Long?>(null, uid, packageName) {
        val soleOwner = withContext(Dispatchers.IO) { context.packageManager.soleOwner(uid, packageName) }
        value = if (soleOwner) SystemClock.elapsedRealtime() else -1L
    }
    val timeout = remember { GrantConfirmation.timeout(Config.confirmationTimeout) }
    var shownAt by remember { mutableLongStateOf(-1L) }
    var now by remember { mutableLongStateOf(-1L) }
    // Capture one layout timestamp. The first effect can run after layout has
    // updated the state, but before composition has recomputed its deadline.
    val start = shownAt
    // Keep Cancel in place and leave time to read the scope after a slow UID lookup.
    val ready = verifiedAt?.takeIf { it >= 0 && start >= 0 }?.let { maxOf(it, start) } ?: -1L
    val expires = start + timeout * 1000L
    val remaining = if (start < 0 || now < 0) timeout else GrantConfirmation.secondsLeft(expires, now)
    var obscured by remember { mutableStateOf(false) }
    if (start >= 0L) LaunchedEffect(expires, ready) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            if (now >= expires) break
            delay(minOf(1000L, expires - now))
        }
        onDismiss()
    }
    AlertDialog(
        modifier = Modifier.onGloballyPositioned {
            if (shownAt < 0L) shownAt = SystemClock.elapsedRealtime()
        }.motionEventSpy { event ->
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
                Text(stringResource(titleId))
                Text(
                    stringResource(R.string.kitsune_expiring, remaining),
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(label, style = MaterialTheme.typography.titleMedium, maxLines = 2)
                Text(packageName)
                Text("UID $uid", style = MaterialTheme.typography.labelLarge)
                if (verifiedAt == null || verifiedAt == -1L) {
                    if (verifiedAt == -1L) {
                        Text(stringResource(R.string.kitsune_grant_uid_blocked), color = MaterialTheme.colorScheme.error)
                    } else {
                        Text(stringResource(R.string.loading))
                    }
                    return@Column
                }
                if (shared) {
                    Text(stringResource(R.string.kitsune_shared_grant), color = MaterialTheme.colorScheme.error)
                }
                Text(
                    stringResource(R.string.kitsune_grant_scope),
                    modifier = Modifier.padding(vertical = 8.dp)
                )
                content()
            }
        },
        confirmButton = {
            TextButton(
                enabled = GrantConfirmation.canConfirm(ready, expires, now, obscured),
                onClick = {
                    if (GrantConfirmation.canConfirm(ready, expires, SystemClock.elapsedRealtime(), obscured)) {
                        onConfirm(expires)
                    } else onDismiss()
                }
            ) {
                Text(stringResource(R.string.kitsune_grant_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        }
    )
}
