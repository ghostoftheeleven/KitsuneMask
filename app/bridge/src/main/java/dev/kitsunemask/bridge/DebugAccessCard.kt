package dev.kitsunemask.bridge

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout

@Composable
fun DebugAccessCard() {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val prefs = remember(context) { context.getSharedPreferences("debug_ui", 0) }
    var wifi by remember { mutableStateOf(Build.VERSION.SDK_INT >= 30 && prefs.getBoolean("wifi", true)) }
    var expanded by remember { mutableStateOf(false) }
    var pairingPort by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var connectPort by remember { mutableStateOf("") }
    var report by remember { mutableStateOf<Report?>(null) }
    var waiting by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableIntStateOf(0) }
    val incoming by Incoming.result.collectAsState()
    val scope = rememberCoroutineScope()
    val phone = context.packageName == "dev.kitsunemask.phone"

    fun clear() {
        Incoming.close()
        waiting = false
        report = null
        code = ""
        pairingPort = ""
        connectPort = ""
        status = 0
    }

    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                code = ""
                waiting = false
                Incoming.close()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            Incoming.close()
        }
    }

    LaunchedEffect(waiting, incoming) {
        if (waiting) {
            val result = incoming
            if (result != null) {
                report = result
                status = R.string.km_received
            } else {
                delay(ReceiptWindow.WINDOW_MS)
                status = R.string.km_timeout
            }
            waiting = false
            Incoming.close()
        }
    }

    fun wireless(pair: Boolean) {
        if (Build.VERSION.SDK_INT < 30 || busy) return
        val port = wirelessPort(if (pair) pairingPort else connectPort) ?: return
        val input = if (pair) code else ""
        if (pair && !validPairingCode(input)) return
        code = ""
        report = null
        status = 0
        busy = true
        scope.launch {
            try {
                report = withTimeout(15_000) {
                    runInterruptible(Dispatchers.IO) {
                        if (pair) {
                            Wireless.pair(context, port, input)
                            null
                        } else Wireless.read(context, port)
                    }
                }
                if (pair) pairingPort = ""
                status = if (pair) R.string.km_paired else R.string.km_received
            } catch (_: TimeoutCancellationException) {
                status = R.string.km_timeout
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                status = if (pair) R.string.km_pair_failed else R.string.km_read_failed
            } catch (_: LinkageError) {
                status = R.string.km_unsupported
            } finally {
                busy = false
            }
        }
    }

    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    )) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.km_title), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.km_description), style = MaterialTheme.typography.bodyMedium)
            if (!expanded) {
                FilledTonalButton(onClick = { expanded = true }) { Text(stringResource(R.string.km_open)) }
                return@Column
            }
            if (Build.VERSION.SDK_INT >= 30) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOf(true, false).forEach { wireless ->
                        FilterChip(
                            selected = wifi == wireless,
                            enabled = !busy,
                            onClick = {
                                if (wifi != wireless) {
                                    clear()
                                    wifi = wireless
                                    prefs.edit().putBoolean("wifi", wifi).apply()
                                }
                            },
                            label = { Text(stringResource(if (wireless) R.string.km_wifi else R.string.km_pc)) }
                        )
                    }
                }
            }

            if (wifi) {
                Text(stringResource(R.string.km_pair_help), style = MaterialTheme.typography.bodyMedium)
                Field(pairingPort, R.string.km_pair_port, !busy) { pairingPort = it }
                Field(code, R.string.km_code, !busy, true) { code = it }
                FilledTonalButton(
                    enabled = !busy && wirelessPort(pairingPort) != null && validPairingCode(code),
                    onClick = { wireless(true) }
                ) { Text(stringResource(R.string.km_pair)) }
                Text(stringResource(R.string.km_connect_help), style = MaterialTheme.typography.bodyMedium)
                Field(connectPort, R.string.km_connect_port, !busy) { connectPort = it }
                FilledTonalButton(
                    enabled = !busy && wirelessPort(connectPort) != null,
                    onClick = { wireless(false) }
                ) { Text(stringResource(R.string.km_read)) }
            } else {
                Text(stringResource(R.string.km_pc_help, if (phone) "phone" else "manager"),
                    style = MaterialTheme.typography.bodyMedium)
                FilledTonalButton(
                    onClick = {
                        if (waiting) clear() else {
                            clear()
                            Incoming.open()
                            waiting = true
                        }
                    }
                ) { Text(stringResource(if (waiting) R.string.km_stop else R.string.km_accept)) }
            }
            if (waiting || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (status != 0) {
                Text(stringResource(status), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.primary)
            }
            report?.let { ReportDetails(it) }
            TextButton(enabled = !busy, onClick = { clear(); expanded = false }) {
                Text(stringResource(R.string.km_close))
            }
        }
    }
}

@Composable
private fun Field(value: String, label: Int, enabled: Boolean, secret: Boolean = false, change: (String) -> Unit) {
    OutlinedTextField(
        value = value, enabled = enabled, modifier = Modifier.fillMaxWidth(),
        onValueChange = { input ->
            if (input.length <= (if (secret) 6 else 5) && input.all { it in '0'..'9' }) change(input)
        },
        singleLine = true,
        label = { Text(stringResource(label)) },
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.NumberPassword else KeyboardType.Number),
    )
}

@Composable
private fun ReportDetails(report: Report) {
    val yes = stringResource(R.string.km_yes)
    val no = stringResource(R.string.km_no)
    val unknown = stringResource(R.string.km_unknown)
    fun Boolean?.label() = when (this) { true -> yes; false -> no; null -> unknown }
    listOf(
        stringResource(R.string.km_locked) to report.locked.label(),
        "Verified Boot" to (report.verified ?: unknown),
        "/system" to (report.filesystem ?: unknown),
        "A/B" to report.ab.label(),
        "Virtual A/B" to report.virtualAb.label(),
        stringResource(R.string.km_dynamic) to report.dynamic.label(),
        stringResource(R.string.km_slot) to (report.slot ?: unknown),
    ).forEach { (name, value) ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(value, style = MaterialTheme.typography.labelLarge)
        }
    }
    Text(stringResource(R.string.km_limits), style = MaterialTheme.typography.bodySmall)
}
