package com.topjohnwu.magisk.ui.module

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.topjohnwu.magisk.core.R
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun ModuleEvent.actionLabel() = when (action) {
    ModuleOperation.INSTALL -> R.string.km_modules_op_install
    ModuleOperation.UPDATE -> R.string.km_modules_op_update
    ModuleOperation.REMOVE -> R.string.km_modules_op_remove
    ModuleOperation.RESTORE -> R.string.km_modules_op_restore
    ModuleOperation.DISABLE_ALL -> R.string.km_modules_op_disable
    ModuleOperation.ENABLE -> R.string.km7_enable
    ModuleOperation.DISABLE -> R.string.km7_disable
}

internal fun Outcome.labelResource() = when (this) {
    Outcome.WAITING -> R.string.km7_wait
    Outcome.APPLIED -> R.string.km7_applied
    Outcome.NOT_APPLIED -> R.string.km7_not_applied
    Outcome.UNKNOWN -> R.string.km7_unknown
    Outcome.CANCELLED -> R.string.km7_cancelled
    Outcome.RECORDED -> null
}

@Composable
internal fun moduleEvents(): List<ModuleEvent>? {
    val context = LocalContext.current
    val revision by ModuleHistory.revision.collectAsStateWithLifecycle()
    val events by produceState<List<ModuleEvent>?>(emptyList(), revision, context) {
        value = withContext(Dispatchers.IO) { ModuleHistory.read(context) }
    }
    return events
}

@Composable
internal fun ModuleHistoryList(modifier: Modifier = Modifier, retry: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val events = moduleEvents()
    var confirm by rememberSaveable { mutableStateOf(false) }
    val time = remember(context) { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    Box(modifier, contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier.widthIn(max = 840.dp).fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(R.string.km7_history_limit, ModuleHistoryCodec.LIMIT),
                        modifier = Modifier.weight(1f),
                        style = type.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                    if (events?.any { !it.pending } == true) {
                        IconButton(onClick = { confirm = true }) {
                            Icon(Icons.Default.Delete, stringResource(R.string.km_modules_clear))
                        }
                    }
                }
            }
            if (events == null) {
                item { Text(stringResource(R.string.km_modules_history_failed), color = colors.error) }
            } else if (events.isNullOrEmpty()) {
                item { Text(stringResource(R.string.km_modules_history_empty), style = type.bodyMedium) }
            }
            items(events.orEmpty()) { event ->
                val result = event.outcome.labelResource()
                Surface(shape = RoundedCornerShape(16.dp), color = colors.surfaceContainerLow) {
                    Column(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(event.name, style = type.titleMedium)
                        if (event.version.isNotBlank()) Text(event.version, style = type.bodySmall)
                        event.target?.let { Text(it.directory, style = type.bodySmall, color = colors.onSurfaceVariant) }
                        val label = stringResource(event.actionLabel())
                        Text(
                            if (event.success) label else stringResource(R.string.km7_op_failed, label),
                            color = if (event.success) colors.onSurface else colors.error,
                            style = type.bodyMedium,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (result != null) Text(stringResource(result), style = type.labelLarge,
                                color = if (event.outcome == Outcome.NOT_APPLIED) colors.error else colors.primary)
                            Text(time.format(Date(event.timeMs)), style = type.bodySmall, color = colors.onSurfaceVariant)
                        }
                        if (event.pending && event.outcome == Outcome.UNKNOWN) {
                            TextButton(onClick = retry) { Text(stringResource(R.string.km7_retry)) }
                        }
                    }
                }
            }
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.km_modules_clear_title)) },
            text = { Text(stringResource(R.string.km7_clear_note)) },
            dismissButton = {
                TextButton(onClick = { confirm = false }) { Text(stringResource(android.R.string.cancel)) }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false
                    scope.launch {
                        if (!withContext(Dispatchers.IO) { ModuleHistory.clear(context) }) {
                            Toast.makeText(context, R.string.km_modules_history_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                }) { Text(stringResource(R.string.km_modules_clear)) }
            },
        )
    }
}
