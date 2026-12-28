package dev.kitsunemask.bridge.service

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class HistoryState(
    val events: List<PermissionEvent> = emptyList(),
    val failed: Boolean = false,
)

/** Only the manager touches this file. Calls are serialized by ServiceClient on Dispatchers.IO. */
internal class PermissionHistory(context: () -> Context) {
    private val file by lazy { AtomicFile(File(context().noBackupFilesDir, "shizuku-history-v1")) }
    private val state = MutableStateFlow(HistoryState())
    val updates = state.asStateFlow()
    private var saved = PermissionBatch()
    private var loaded = false

    fun cursor(): String {
        if (!loaded) {
            try {
                file.openRead().bufferedReader().use { reader ->
                    val cursor = reader.readLine()
                    val rows = reader.lineSequence().take(HISTORY_LIMIT + 1).toList()
                    saved = PermissionBatch.decode(cursor, rows, fromDisk = true) ?: throw IOException("Invalid history")
                }
                state.value = HistoryState(saved.rows.asReversed())
            } catch (_: FileNotFoundException) {
                // Initial startup.
                state.value = HistoryState()
            } catch (_: IOException) {
                state.value = HistoryState(failed = true)
            } catch (_: RuntimeException) {
                // Storage may be unavailable before the first unlock. Keep polling the
                // service, and retry loading the file before accepting another batch.
                state.value = HistoryState(failed = true)
                return saved.cursor
            }
            loaded = true
        }
        return saved.cursor
    }

    fun receive(batch: PermissionBatch) {
        if (!loaded) return
        val updated = saved.append(batch)
        if (updated !== saved) write(updated)
    }

    fun clear() {
        cursor()
        if (loaded) write(saved.cleared())
    }

    private fun write(next: PermissionBatch) {
        try {
            if (next.cursor.isEmpty()) {
                file.delete()
            } else {
                val stream = file.startWrite()
                try {
                    val writer = stream.bufferedWriter()
                    writer.appendLine(next.cursor)
                    for (event in next.rows) writer.appendLine(event.encode())
                    writer.flush()
                    file.finishWrite(stream)
                } catch (e: IOException) {
                    file.failWrite(stream)
                    throw e
                }
            }
            saved = next
            state.value = HistoryState(saved.rows.asReversed())
        } catch (_: IOException) {
            // Do not advance the cursor. The service will resend the events on the next poll.
            state.value = state.value.copy(failed = true)
        }
    }
}
