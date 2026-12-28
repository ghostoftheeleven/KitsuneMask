package com.topjohnwu.magisk.ui.module

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RebootTest {
    private val target = ModuleTarget("folder", "sample", "v2", 2)
    private val update = ModuleEvent(ModuleOperation.UPDATE, true, "Sample", target = target)
    private val waiting = emptyList<ModuleEvent>().record(update, 3).single()
    private fun observed(item: ModuleTarget = target, enabled: Boolean = true) =
        mapOf(item.directory to ObservedModule(item, enabled, true))

    @Test fun onlyANewBootAndReadableListCanResolveChanges() {
        assertEquals(waiting, waiting.reconcile(3, observed()))
        val missing = waiting.reconcile(4, null)
        assertEquals(Outcome.UNKNOWN, missing.outcome)
        assertEquals(Outcome.APPLIED, missing.reconcile(4, observed()).outcome)
        assertEquals(Outcome.NOT_APPLIED, waiting.reconcile(4, observed(target.copy(code = 1))).outcome)
        assertEquals(Outcome.UNKNOWN, waiting.reconcile(4, observed(target.copy(id = "another"))).outcome)
        assertEquals(Outcome.NOT_APPLIED, waiting.reconcile(4, observed(target.copy(directory = "other"))).outcome)
        assertEquals(Outcome.UNKNOWN, waiting.reconcile(-1, emptyMap()).outcome)
    }

    @Test fun removalCanBeCancelledOnlyForMatchingModule() {
        val remove = waiting.copy(action = ModuleOperation.REMOVE)
        val undo = update.copy(action = ModuleOperation.RESTORE)
        assertEquals(Outcome.APPLIED, remove.reconcile(4, emptyMap()).outcome)
        assertEquals(Outcome.NOT_APPLIED, remove.reconcile(4, observed()).outcome)
        assertEquals(Outcome.UNKNOWN, remove.reconcile(4, observed(target.copy(code = 3))).outcome)
        assertTrue(listOf(remove).record(undo.copy(target = target.copy(code = 3)), 3).last().pending)
        assertTrue(listOf(remove).record(undo, 3).all { it.outcome == Outcome.CANCELLED })
        assertTrue(listOf(remove).record(undo.copy(target = target.copy(directory = "other")), 3).last().pending)
    }

    @Test fun onlyUnknownChecksWithAnInitialBootAreRetryable() {
        val unknown = emptyList<ModuleEvent>().record(update, -1).single()
        assertEquals(Outcome.UNKNOWN, unknown.outcome)
        assertFalse(unknown.pending)
        val retry = waiting.reconcile(4, null)
        val keep = listOf(unknown, retry, waiting, update).filter { it.pending }
        assertEquals(listOf(retry, waiting), keep)
        assertEquals(Outcome.APPLIED, keep.first().reconcile(4, observed()).outcome)
    }

    @Test fun individualResultsAndQueueSurviveTruncation() {
        val disable = update.copy(action = ModuleOperation.DISABLE)
        val first = emptyList<ModuleEvent>().record(disable, 3)
        assertEquals(Outcome.APPLIED, first.single().reconcile(4, observed(enabled = false)).outcome)
        val many = List(145) { disable.copy(success = false) } + first
        val bytes = ByteArrayOutputStream()
        ModuleHistoryCodec.write(many, bytes)
        val restored = ModuleHistoryCodec.read(bytes.toByteArray().inputStream())
        assertEquals(129, restored.size)
        assertEquals(first.single(), restored.last())
        assertTrue(first.record(disable.copy(action = ModuleOperation.ENABLE), 3).none { it.pending })
    }

    @Test fun oldRecordsCannotBeInferredFromTheirLabel() {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use {
            it.writeInt(1); it.writeLong(100L); it.writeUTF("REMOVE")
            it.writeBoolean(true); it.writeUTF("Sample"); it.writeUTF("v1")
        }
        val event = ModuleHistoryCodec.read(bytes.toByteArray().inputStream()).single()
        assertEquals(Outcome.RECORDED, event.reconcile(4, emptyMap()).outcome)
    }
}
