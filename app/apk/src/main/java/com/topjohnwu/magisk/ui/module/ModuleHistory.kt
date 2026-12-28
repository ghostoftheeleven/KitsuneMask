package com.topjohnwu.magisk.ui.module

import android.content.Context
import android.util.AtomicFile
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class ModuleHistorySummary(
    val count: Int,
    val latest: String?,
    val success: Boolean?,
    val timeMs: Long?,
)

internal enum class ModuleOperation { INSTALL, UPDATE, REMOVE, RESTORE, DISABLE_ALL }

internal data class ModuleEvent(
    val action: ModuleOperation,
    val success: Boolean,
    val name: String,
    val version: String = "",
    val timeMs: Long = System.currentTimeMillis(),
)

internal object ModuleHistoryCodec {
    const val LIMIT = 128

    fun write(entries: List<ModuleEvent>, output: OutputStream) {
        val data = DataOutputStream(output.buffered())
        data.writeInt(entries.size.coerceAtMost(LIMIT))
        for (entry in entries.take(LIMIT)) {
            data.writeLong(entry.timeMs)
            data.writeUTF(entry.action.name)
            data.writeBoolean(entry.success)
            data.writeUTF(entry.name.label())
            data.writeUTF(entry.version.label())
        }
        data.flush()
    }

    fun read(input: InputStream): List<ModuleEvent> {
        val data = DataInputStream(input.buffered())
        val count = data.readInt()
        if (count !in 0..LIMIT) throw IOException()
        return List(count) {
            val time = data.readLong()
            val key = data.readUTF()
            val action = ModuleOperation.entries.find { it.name == key } ?: throw IOException()
            ModuleEvent(action, data.readBoolean(), data.readUTF().label(), data.readUTF().label(), time)
        }
    }
}

// Synchronous methods called only on Dispatchers.IO. Do not retain URIs, paths or installer output.
internal object ModuleHistory {
    private val changed = MutableStateFlow(0)
    val revision = changed.asStateFlow()

    private fun file(context: Context) = AtomicFile(File(context.noBackupFilesDir, "module-events-v1"))

    @Synchronized
    fun read(context: Context): List<ModuleEvent>? = try {
        file(context).openRead().use { ModuleHistoryCodec.read(it) }
    } catch (_: FileNotFoundException) {
        emptyList()
    } catch (_: Exception) {
        null
    }

    fun summary(context: Context): ModuleHistorySummary {
        val events = read(context).orEmpty()
        val last = events.firstOrNull()
        return ModuleHistorySummary(events.size, last?.action?.name?.lowercase(), last?.success, last?.timeMs)
    }

    @Synchronized
    fun add(context: Context, event: ModuleEvent): Boolean {
        val previous = read(context) ?: return false
        return write(context, listOf(event) + previous)
    }

    @Synchronized
    fun clear(context: Context) = write(context, emptyList())

    private fun write(context: Context, entries: List<ModuleEvent>): Boolean = try {
        val file = file(context)
        val stream = file.startWrite()
        try {
            ModuleHistoryCodec.write(entries, stream)
            file.finishWrite(stream)
            changed.value++
            true
        } catch (error: Exception) {
            file.failWrite(stream)
            throw error
        }
    } catch (_: Exception) {
        false
    }
}
