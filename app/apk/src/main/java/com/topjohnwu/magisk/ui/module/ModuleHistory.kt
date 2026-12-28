package com.topjohnwu.magisk.ui.module

import android.content.Context
import android.provider.Settings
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
    val outcome: Outcome?,
)

internal enum class ModuleOperation { INSTALL, UPDATE, REMOVE, RESTORE, DISABLE_ALL, ENABLE, DISABLE }

internal enum class Outcome { RECORDED, WAITING, APPLIED, NOT_APPLIED, CANCELLED, UNKNOWN }

// Directory names distinguish two independently installed modules declaring the same ID.
// Never resolve a filesystem path from a history entry.
internal data class ModuleTarget(val directory: String, val id: String, val version: String, val code: Int) {
    fun matches(other: ModuleTarget) = directory == other.directory && id == other.id
}

internal data class ObservedModule(val target: ModuleTarget, val enabled: Boolean, val readable: Boolean)

internal data class ModuleEvent(
    val action: ModuleOperation,
    val success: Boolean,
    val name: String,
    val version: String = "",
    val timeMs: Long = System.currentTimeMillis(),
    val target: ModuleTarget? = null,
    val boot: Int = -1,
    val outcome: Outcome = Outcome.RECORDED,
) {
    // Without an initial boot number a later observation cannot establish a reboot.
    val pending get() = outcome == Outcome.WAITING || (outcome == Outcome.UNKNOWN && boot >= 0)

    fun reconcile(now: Int, modules: Map<String, ObservedModule>?): ModuleEvent {
        if (!pending || target == null || (boot >= 0 && now == boot)) return this
        if (boot < 0 || now <= boot || modules == null) return copy(outcome = Outcome.UNKNOWN)
        val observed = modules[target.directory]
        val result = when {
            observed == null -> action == ModuleOperation.REMOVE
            !observed.readable || !observed.target.matches(target) -> null
            action == ModuleOperation.REMOVE -> if (observed.target == target) false else null
            action == ModuleOperation.ENABLE || action == ModuleOperation.DISABLE ->
                if (observed.target == target) observed.enabled == (action == ModuleOperation.ENABLE) else null
            target.code < 0 && target.version.isBlank() -> null
            else -> (target.code < 0 || target.code == observed.target.code) &&
                (target.version.isBlank() || target.version == observed.target.version)
        }
        return copy(outcome = when (result) {
            true -> Outcome.APPLIED
            false -> Outcome.NOT_APPLIED
            null -> Outcome.UNKNOWN
        })
    }
}

internal fun List<ModuleEvent>.record(next: ModuleEvent, boot: Int): List<ModuleEvent> {
    if (!next.success || next.target == null) return listOf(next) + this
    val replaces = when (next.action) {
        ModuleOperation.ENABLE, ModuleOperation.DISABLE -> setOf(ModuleOperation.ENABLE, ModuleOperation.DISABLE)
        ModuleOperation.RESTORE -> setOf(ModuleOperation.REMOVE)
        ModuleOperation.UPDATE, ModuleOperation.INSTALL -> setOf(ModuleOperation.INSTALL, ModuleOperation.UPDATE)
        else -> emptySet()
    }
    var reversed = next.action == ModuleOperation.RESTORE
    val older = map { event ->
        val sameModule = if (next.action == ModuleOperation.UPDATE || next.action == ModuleOperation.INSTALL)
            event.target?.matches(next.target) == true else event.target == next.target
        if (event.pending && boot >= 0 && event.boot == boot && event.action in replaces && sameModule) {
            if (event.action != next.action && next.action in setOf(ModuleOperation.ENABLE, ModuleOperation.DISABLE)) {
                reversed = true
            }
            event.copy(outcome = Outcome.CANCELLED)
        } else event
    }
    val status = when {
        reversed -> Outcome.CANCELLED
        boot < 0 -> Outcome.UNKNOWN
        else -> Outcome.WAITING
    }
    return listOf(next.copy(boot = boot, outcome = status)) + older
}

internal object ModuleHistoryCodec {
    const val LIMIT = 128
    private const val FORMAT = -2
    private const val MAX_EVENTS = LIMIT + 2048

    fun write(entries: List<ModuleEvent>, output: OutputStream) {
        val data = DataOutputStream(output.buffered())
        // Pending checks survive history truncation and clearing. Write both in one transaction.
        var finished = 0
        val retained = entries.filter { it.pending || ++finished <= LIMIT }
        if (retained.size > MAX_EVENTS) throw IOException()
        data.writeInt(FORMAT)
        data.writeInt(retained.size)
        for (entry in retained) {
            data.writeLong(entry.timeMs)
            data.writeUTF(entry.action.name)
            data.writeBoolean(entry.success)
            data.writeUTF(entry.name.label())
            data.writeUTF(entry.version.label(320))
            data.writeInt(entry.boot)
            data.writeUTF(entry.outcome.name)
            data.writeBoolean(entry.target != null)
            entry.target?.let {
                data.writeUTF(it.directory)
                data.writeUTF(it.id)
                data.writeUTF(it.version)
                data.writeInt(it.code)
            }
        }
        data.flush()
    }

    fun read(input: InputStream): List<ModuleEvent> {
        val data = DataInputStream(input.buffered())
        val header = data.readInt()
        val legacy = header != FORMAT
        val count = if (legacy) header else data.readInt()
        if (count < 0 || count > (if (legacy) LIMIT else MAX_EVENTS)) throw IOException()
        return List(count) {
            val time = data.readLong()
            val key = data.readUTF()
            val action = ModuleOperation.entries.find { it.name == key } ?: throw IOException()
            val event = ModuleEvent(action, data.readBoolean(), data.readUTF().label(), data.readUTF().label(320), time)
            if (legacy) return@List event
            val boot = data.readInt()
            val outcome = data.readUTF().let { value -> Outcome.entries.find { it.name == value } ?: throw IOException() }
            val target = if (data.readBoolean()) {
                ModuleTarget(data.readUTF(), data.readUTF(), data.readUTF(), data.readInt())
            } else null
            event.copy(boot = boot, target = target, outcome = outcome)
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
        return ModuleHistorySummary(events.size, last?.action?.name?.lowercase(), last?.success, last?.timeMs, last?.outcome)
    }

    @Synchronized
    fun add(context: Context, event: ModuleEvent): Boolean {
        val previous = read(context) ?: return false
        return write(context, previous.record(event, boot(context)))
    }

    private fun boot(context: Context) = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT)
    }.getOrDefault(-1)

    @Synchronized
    fun reconcile(context: Context, modules: Map<String, ObservedModule>?): Boolean {
        val previous = read(context) ?: return false
        val now = boot(context)
        val checked = previous.map { it.reconcile(now, modules) }
        return checked == previous || write(context, checked)
    }

    @Synchronized
    fun clear(context: Context): Boolean {
        val events = read(context) ?: return false
        return write(context, events.filter { it.pending })
    }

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
