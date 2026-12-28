package com.topjohnwu.magisk.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import kotlinx.coroutines.delay

// Index just the settings composed on this device. Never register the action of a switch.
internal class SettingSearch {
    class Row(val title: String, val description: String, val open: (() -> Unit)?)
    val rows = mutableStateListOf<Row>()
    var highlighted by mutableStateOf<Row?>(null)
}

internal val LocalSettingSearch = staticCompositionLocalOf<SettingSearch?> { null }

@Composable
internal fun Modifier.searchableSetting(title: String, summary: String?, open: (() -> Unit)? = null): Modifier {
    val search = LocalSettingSearch.current ?: return this
    val request = remember { BringIntoViewRequester() }
    val row = remember(title, summary, open) { SettingSearch.Row(title, summary.orEmpty(), open) }
    DisposableEffect(search, row) {
        search.rows.add(row)
        onDispose { search.rows.remove(row) }
    }
    val active = search.highlighted === row
    if (active) LaunchedEffect(row) {
        try {
            request.bringIntoView()
            delay(1400)
        } finally {
            if (search.highlighted === row) search.highlighted = null
        }
    }
    val item = bringIntoViewRequester(request)
    return if (active) item.background(MaterialTheme.colorScheme.primaryContainer) else item
}
