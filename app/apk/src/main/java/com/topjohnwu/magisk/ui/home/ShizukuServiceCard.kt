package com.topjohnwu.magisk.ui.home

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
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
import com.topjohnwu.magisk.core.ktx.await
import com.topjohnwu.magisk.core.model.su.GrantConfirmation
import com.topjohnwu.superuser.Shell
import dev.kitsunemask.bridge.WirelessService
import dev.kitsunemask.bridge.service.PromptView
import dev.kitsunemask.bridge.service.ServiceClient
import dev.kitsunemask.bridge.service.ServiceMode
import dev.kitsunemask.bridge.service.ServicePolicy
import dev.kitsunemask.bridge.service.ServiceUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import dev.kitsunemask.bridge.R as BridgeR

internal data class ClientAppInfo(
    val pkg: String,
    val label: String,
    val uid: Int,
    val installedAt: Long = 0L,
)

private fun durationLabel(ms: Long): Int = when (ms) {
    300_000L -> R.string.km_service_grant_5m
    900_000L -> R.string.km_service_grant_15m
    3_600_000L -> R.string.km_service_grant_60m
    else -> R.string.km_service_grant_session
}

internal fun modeLabel(mode: ServiceMode): Int = when (mode) {
    ServiceMode.ADB -> R.string.km_service_mode_adb
    ServiceMode.ROOT -> R.string.km_service_mode_root
}

private fun portOrNull(text: String): Int? =
    text.takeIf { it.length in 4..5 && it.all { c -> c in '0'..'9' } }
        ?.toIntOrNull()?.takeIf { it in 1024..65535 }

internal fun loadClientApps(context: Context): List<ClientAppInfo> {
    val pm = context.packageManager
    val flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_META_DATA
    val packages = try {
        if (Build.VERSION.SDK_INT >= 33) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(flags)
        }
    } catch (_: Exception) {
        return emptyList()
    }
    val result = ArrayList<ClientAppInfo>()
    for (pi in packages) {
        val info = pi.applicationInfo ?: continue
        if (!info.enabled || info.uid !in 10000..19999) continue
        val pkg = pi.packageName
        if (pkg == ServicePolicy.MANAGER_PACKAGE || !ServicePolicy.validPackageName(pkg)) continue
        val requested = pi.requestedPermissions?.contains(ServicePolicy.API_PERMISSION) == true ||
            info.metaData?.getBoolean(ServicePolicy.V3_META, false) == true
        val hasProvider = if (requested) true else runCatching {
            pm.resolveContentProvider("$pkg.shizuku", 0) != null
        }.getOrDefault(false)
        if (!requested && !hasProvider) continue
        if (pm.getPackagesForUid(info.uid)?.singleOrNull() != pkg) continue
        val label = runCatching {
            pm.getApplicationLabel(info).toString().lineSequence().firstOrNull().orEmpty()
                .filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }
                .trim().take(64)
        }.getOrDefault("").ifBlank { pkg }
        result.add(ClientAppInfo(pkg, label, info.uid, pi.firstInstallTime))
    }
    return result.sortedBy { it.label.lowercase() }
}

internal val shizukuAvailable: Boolean
    get() = Const.USER_ID == 0 && !Info.isHeadlessSystemUser

internal data class PromptTarget(val id: Int, val pid: Int)

internal fun ServiceUiState.promptFor(target: PromptTarget?): PromptView? {
    if (!running || serverPid <= 0) return null
    if (target == null) return prompts.firstOrNull()
    return prompts.firstOrNull { it.id == target.id && serverPid == target.pid }
}

@Composable
internal fun ShizukuPrompts(target: PromptTarget?, onConsumed: (PromptTarget) -> Unit) {
    val context = LocalContext.current
    val state by ServiceClient.state.collectAsStateWithLifecycle()
    LaunchedEffect(context) { ServiceClient.start(context) }
    LifecycleResumeEffect(Unit) {
        ServiceClient.setUiResumed(true)
        onPauseOrDispose { ServiceClient.setUiResumed(false) }
    }
    LaunchedEffect(state.running, state.mode, state.serverVersion) {
        if (state.running) state.mode?.let { ManagerUpdateMonitor.observedMode(context, it, state.serverVersion) }
        if (state.running && Build.VERSION.SDK_INT >= 30) ShizukuWirelessPair.clearFailure(context)
    }

    val prompt = state.promptFor(target)
    var displayed by remember(target) { mutableStateOf(false) }
    LaunchedEffect(target, prompt) {
        if (target == null) return@LaunchedEffect
        if (prompt != null) {
            displayed = true
            return@LaunchedEffect
        }
        // On cold start allow the service to publish its current queue first.
        if (!displayed) {
            delay(1800L)
            if (ServiceClient.state.value.promptFor(target) != null) return@LaunchedEffect
            Toast.makeText(context, R.string.km_shizuku_request_ended, Toast.LENGTH_SHORT).show()
        }
        onConsumed(target)
    }
    if (prompt != null) {
        key(state.serverPid, prompt.id) {
            PermissionPromptDialog(prompt, state.mode ?: ServiceMode.ADB, state.serverPid)
        }
    }
}

// The user chose root in the service panel or explicitly confirmed a
// same-mode restart. Never use this path as a fallback for wireless pairing.
internal suspend fun startRootService(context: Context): Boolean {
    if (!Info.env.isActive || ServiceClient.state.value.running) return false
    return try {
        val command = ServicePolicy.serverStartCommand(context.applicationInfo.sourceDir, ServiceMode.ROOT)
        Shell.cmd(command).await().isSuccess
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }
}

@SuppressLint("LogNotTimber")
@Composable
internal fun StoppedContent(wireless: WirelessProgress?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sourceDir = remember(context) { context.applicationInfo.sourceDir }
    var manual by rememberSaveable { mutableStateOf(false) }
    var pairingPort by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var connectPort by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var startAttempt by remember { mutableLongStateOf(0L) }
    var status by remember { mutableIntStateOf(0) }

    LifecycleResumeEffect(context) {
        onPauseOrDispose { code = "" }
    }

    // The running card replaces this content as soon as the binder arrives.
    LaunchedEffect(startAttempt) {
        if (startAttempt > 0L) {
            delay(20_000L)
            if (busy && !ServiceClient.state.value.running) {
                busy = false
                status = R.string.km_service_start_failed
            }
        }
    }

    fun launchViaWifi() {
        if (busy || Build.VERSION.SDK_INT < 30) return
        val port = portOrNull(connectPort) ?: return
        val command = runCatching { ServicePolicy.serverStartCommand(sourceDir, ServiceMode.ADB) }.getOrNull()
        if (command == null) {
            status = R.string.km_service_start_failed
            return
        }
        busy = true
        status = 0
        startAttempt = SystemClock.elapsedRealtime()
        scope.launch {
            val ok = try {
                withTimeout(15_000L) {
                    runInterruptible(Dispatchers.IO) { WirelessService.launch(context, port, command) }
                }
            } catch (_: TimeoutCancellationException) {
                android.util.Log.w("KitsuneService", "Wi-Fi service start timed out")
                false
            } catch (e: CancellationException) {
                busy = false
                throw e
            } catch (e: Exception) {
                android.util.Log.w("KitsuneService", "Wi-Fi service start failed", e)
                false
            } catch (e: LinkageError) {
                android.util.Log.w("KitsuneService", "Wi-Fi lib unavailable", e)
                false
            }
            if (!ok) {
                status = R.string.km_service_start_failed
                busy = false
            }
        }
    }

    if (Build.VERSION.SDK_INT >= 30) {
        WirelessStartPanel(
            progress = wireless,
            enabled = !busy,
            expanded = manual,
            onStart = {
                status = 0
                manual = false
                code = ""
            },
        ) {
            TextButton(
                enabled = !busy,
                onClick = {
                    manual = !manual
                    status = 0
                    code = ""
                },
            ) {
                Text(stringResource(R.string.km_wifi_more))
                Icon(if (manual) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
            }
        }
        if (wireless != null) return
    }

    if (manual || Build.VERSION.SDK_INT < 30) {
        HorizontalDivider()
        val adbCommand = remember(sourceDir) {
            "adb shell \"${ServicePolicy.serverStartCommand(sourceDir, ServiceMode.ADB)}\""
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                enabled = !busy,
                onClick = dropUnlessResumed {
                    val cm = context.getSystemService(ClipboardManager::class.java)
                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("Kitsune ADB", adbCommand))
                    Toast.makeText(context, R.string.km_service_command_copied, Toast.LENGTH_SHORT).show()
                },
            ) { Text(stringResource(R.string.km_service_copy_command)) }
            if (Info.env.isActive) {
                FilledTonalButton(
                    enabled = !busy,
                    onClick = dropUnlessResumed {
                        if (busy || !Info.env.isActive) return@dropUnlessResumed
                        busy = true
                        status = 0
                        startAttempt = SystemClock.elapsedRealtime()
                        scope.launch {
                            if (!startRootService(context) && !ServiceClient.state.value.running) {
                                busy = false
                                status = R.string.km_service_start_failed
                            }
                        }
                    },
                ) { Text(stringResource(R.string.km_service_start_root)) }
            }
        }
        if (!Info.env.isActive && Build.VERSION.SDK_INT < 30) {
            Text(stringResource(R.string.km_service_no_root), style = MaterialTheme.typography.bodyMedium)
        }
    }

    if (manual && Build.VERSION.SDK_INT >= 30) {
        Text(stringResource(R.string.km_wifi_manual), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(BridgeR.string.km_pair_help), style = MaterialTheme.typography.bodyMedium)
        NumberField(pairingPort, BridgeR.string.km_pair_port, !busy, secret = false) { pairingPort = it }
        NumberField(code, BridgeR.string.km_code, !busy, secret = true) { code = it }
        FilledTonalButton(
            enabled = !busy && portOrNull(pairingPort) != null && validPairingCode(code),
            onClick = {
                val pPort = portOrNull(pairingPort) ?: return@FilledTonalButton
                val input = code
                code = ""
                busy = true
                status = 0
                scope.launch {
                    startAttempt = 0L
                    status = try {
                        withTimeout(15_000L) {
                            withContext(Dispatchers.IO) { WirelessService.pair(context, pPort, input) }
                        }
                        BridgeR.string.km_paired
                    } catch (_: TimeoutCancellationException) {
                        BridgeR.string.km_pair_failed
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        BridgeR.string.km_pair_failed
                    } catch (_: LinkageError) {
                        BridgeR.string.km_pair_failed
                    }
                    busy = false
                }
            },
        ) { Text(stringResource(BridgeR.string.km_pair)) }

        Text(stringResource(R.string.km_service_connect_help), style = MaterialTheme.typography.bodyMedium)
        NumberField(connectPort, BridgeR.string.km_connect_port, !busy, secret = false) { connectPort = it }
        FilledTonalButton(
            enabled = !busy && portOrNull(connectPort) != null,
            onClick = dropUnlessResumed { launchViaWifi() },
        ) { Text(stringResource(R.string.km_service_start_adb)) }
    }

    if (busy) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(
            stringResource(if (startAttempt == 0L) R.string.km_wifi_pairing else R.string.km_service_starting),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium,
        )
    }
    if (status != 0) {
        Text(
            stringResource(status),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun NumberField(value: String, label: Int, enabled: Boolean, secret: Boolean, change: (String) -> Unit) {
    OutlinedTextField(
        value = value, enabled = enabled, modifier = Modifier.fillMaxWidth(),
        onValueChange = { input ->
            val limit = if (secret) 6 else 5
            if (input.length <= limit && input.all { it in '0'..'9' }) change(input)
        },
        singleLine = true,
        label = { Text(stringResource(label)) },
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.NumberPassword else KeyboardType.Number),
    )
}

@Composable
private fun DurationChips(selected: Long, enabled: Boolean = true, onSelect: (Long) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        ServicePolicy.DURATIONS.forEach { duration ->
            FilterChip(
                selected = selected == duration,
                enabled = enabled,
                onClick = { onSelect(duration) },
                label = { Text(stringResource(durationLabel(duration)), style = MaterialTheme.typography.labelMedium) },
            )
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun SecurePromptFrame(
    title: String,
    deadline: Long,
    onDismiss: () -> Unit,
    dismissContent: @Composable () -> Unit,
    confirmContent: (Long) -> Unit,
    body: @Composable (Long) -> Unit,
) {
    val context = LocalContext.current
    var shownAt by remember { mutableLongStateOf(-1L) }
    var now by remember { mutableLongStateOf(-1L) }
    var obscured by remember { mutableStateOf(false) }

    LifecycleResumeEffect(Unit) {
        shownAt = SystemClock.elapsedRealtime()
        now = shownAt
        onPauseOrDispose { shownAt = -1L }
    }
    LaunchedEffect(Unit) {
        while (true) {
            val currentNow = SystemClock.elapsedRealtime()
            now = currentNow
            if (currentNow >= deadline) {
                onDismiss()
                break
            }
            delay(250L)
        }
    }

    AlertDialog(
        modifier = Modifier.motionEventSpy { event ->
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MotionEvent.FLAG_WINDOW_IS_OBSCURED or MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED
            } else MotionEvent.FLAG_WINDOW_IS_OBSCURED
            if (!obscured && event.flags and flags != 0) {
                obscured = true
                onDismiss()
                Toast.makeText(context, R.string.kitsune_obscured, Toast.LENGTH_SHORT).show()
            }
        },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        onDismissRequest = onDismiss,
        title = {
            val view = LocalView.current
            DisposableEffect(view) {
                val window = (view.parent as? DialogWindowProvider)?.window
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) window?.setHideOverlayWindows(true)
                onDispose {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) window?.setHideOverlayWindows(false)
                }
            }
            Text(title)
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                body(now)
                val seconds = GrantConfirmation.secondsLeft(deadline, now)
                Text(stringResource(R.string.kitsune_expiring, seconds))
            }
        },
        dismissButton = { dismissContent() },
        confirmButton = {
            TextButton(
                enabled = GrantConfirmation.canConfirm(shownAt, deadline, now, obscured),
                onClick = {
                    if (GrantConfirmation.canConfirm(shownAt, deadline, SystemClock.elapsedRealtime(), obscured)) {
                        confirmContent(SystemClock.elapsedRealtime())
                    } else onDismiss()
                },
            ) { Text(stringResource(R.string.kitsune_grant_confirm)) }
        },
    )
}

@Composable
private fun PermissionPromptDialog(prompt: PromptView, mode: ServiceMode, serverPid: Int) {
    val scope = rememberCoroutineScope()
    var duration by remember(prompt.id) { mutableLongStateOf(ServicePolicy.DEFAULT_DURATION) }
    SecurePromptFrame(
        title = stringResource(R.string.km_service_prompt_title),
        onDismiss = {
            scope.launch { ServiceClient.respondPrompt(prompt.id, false, 0L, serverPid) }
        },
        dismissContent = {
            OutlinedButton(onClick = { scope.launch { ServiceClient.respondPrompt(prompt.id, false, 0L, serverPid) } }) {
                Text(stringResource(R.string.km_service_deny))
            }
        },
        confirmContent = {
            scope.launch { ServiceClient.respondPrompt(prompt.id, true, duration, serverPid) }
        },
        deadline = prompt.deadline,
        body = {
            Text(prompt.label, style = MaterialTheme.typography.titleMedium)
            if (prompt.label != prompt.pkg) Text(prompt.pkg)
            Text(stringResource(R.string.km_packages_uid, prompt.uid))
            Text(
                stringResource(if (mode == ServiceMode.ROOT) R.string.km_service_prompt_scope_root else R.string.km_service_prompt_scope_adb),
                color = MaterialTheme.colorScheme.primary,
            )
            Text(stringResource(R.string.km_service_prompt_warning), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.km_service_duration_label), style = MaterialTheme.typography.labelLarge)
            DurationChips(duration) { duration = it }
        },
    )
}

@Composable
internal fun PreGrantDialog(app: ClientAppInfo, mode: ServiceMode, onDismiss: () -> Unit, onApprove: (Long) -> Unit) {
    var duration by remember(app) { mutableLongStateOf(ServicePolicy.DEFAULT_DURATION) }
    val deadline = remember(app) { SystemClock.elapsedRealtime() + ServicePolicy.PROMPT_TIMEOUT_MS }
    SecurePromptFrame(
        title = stringResource(R.string.km_service_prompt_title),
        deadline = deadline,
        onDismiss = onDismiss,
        dismissContent = {
            TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
        },
        confirmContent = { onApprove(duration) },
        body = {
            Text(app.label, style = MaterialTheme.typography.titleMedium)
            if (app.label != app.pkg) Text(app.pkg)
            Text(stringResource(R.string.km_packages_uid, app.uid))
            Text(
                stringResource(if (mode == ServiceMode.ROOT) R.string.km_service_prompt_scope_root else R.string.km_service_prompt_scope_adb),
                color = MaterialTheme.colorScheme.primary,
            )
            Text(stringResource(R.string.km_service_prompt_warning), style = MaterialTheme.typography.bodySmall)
            Text(stringResource(R.string.km_service_duration_label), style = MaterialTheme.typography.labelLarge)
            DurationChips(duration) { duration = it }
        },
    )
}
