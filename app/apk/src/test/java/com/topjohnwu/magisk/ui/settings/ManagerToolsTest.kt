package com.topjohnwu.magisk.ui.settings

import com.topjohnwu.magisk.core.backup.ModuleRecord
import com.topjohnwu.magisk.core.backup.InventoryDiff
import com.topjohnwu.magisk.core.backup.PortableSettings
import com.topjohnwu.magisk.core.backup.SettingsArchive
import com.topjohnwu.magisk.ui.home.activeGrantCount
import dev.kitsunemask.bridge.service.AccessAction
import dev.kitsunemask.bridge.service.HistoryState
import dev.kitsunemask.bridge.service.PermissionEvent
import dev.kitsunemask.bridge.service.ServiceMode
import dev.kitsunemask.bridge.service.ServiceUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ManagerToolsTest {
    private val item = ModuleRecord("example", "Набор шрифтов", "v2", 2)
    private val settings = PortableSettings("ru", 5, true, listOf(item))
    private fun json() = SettingsArchive.encode(settings).decodeToString()
    private fun invalid(text: String) {
        assertThrows(Exception::class.java) { SettingsArchive.decode(text.byteInputStream()) }
    }

    @Test
    fun roundTripSettingsAndInventory() {
        val encoded = json()
        assertEquals(settings, SettingsArchive.decode(encoded.byteInputStream()))
        listOf("permission", "grant", "wifi", "pair", "key", "history", "logs", "token", "command").forEach {
            assertFalse(encoded.contains(it, true))
        }
    }

    @Test
    fun compareBothDirectionsOnlyWhenBothInventoriesAreKnown() {
        val old = settings.copy(modules = listOf(item.copy(version = "v1", code = 1), item.copy(id = "b")))
        val current = settings.copy(modules = listOf(item, item.copy(id = "c")))
        val diff = requireNotNull(InventoryDiff.compare(old, current))
        assertEquals(listOf(old.modules.first() to item), diff.changed)
        assertEquals("b", diff.backupOnly.single().id)
        assertEquals("c", diff.deviceOnly.single().id)
        val empty = settings.copy(modules = emptyList())
        assertEquals(2, InventoryDiff.compare(old, empty)?.backupOnly?.size)
        assertNull(InventoryDiff.compare(old, empty.copy(inventoryRead = false)))
        fun legacy(input: PortableSettings) = SettingsArchive.decode(SettingsArchive.encode(input)
            .decodeToString().replace("\"schema\":2,\"inventoryRead\":true", "\"schema\":1").byteInputStream())
        assertEquals(settings, legacy(settings))
        assertNull(InventoryDiff.compare(legacy(empty), current))
    }

    @Test
    fun selectedChangesRetainLocalInventory() {
        val local = PortableSettings("", 3, false)
        val selected = local.withChoices(settings, language = true, appearance = false, updates = true)
        assertEquals(PortableSettings("ru", 3, true), selected)
    }

    @Test
    fun acceptsSupportedLanguagesAndLocaleVariantsOnly() {
        val tags = listOf("", "ru", "en", "pt-BR")
        assertEquals("ru", SettingsArchive.language("ru-RU", tags))
        assertEquals("pt-BR", SettingsArchive.language("pt-BR", tags))
        assertEquals("", SettingsArchive.language("", tags))
        assertThrows(Exception::class.java) { SettingsArchive.language("xx", tags) }
    }

    @Test
    fun refusesOtherFilesUnknownFieldsAndWrongTypes() {
        val valid = json()
        invalid(valid.replace("manager.settings", "manager.keys"))
        invalid(valid.replace("\"schema\":2", "\"schema\":99"))
        invalid(valid.replace("\"inventoryRead\":true,", ""))
        invalid(valid.replace("\"inventoryRead\":true", "\"inventoryRead\":false"))
        invalid(valid.replace("\"colorMode\":5", "\"colorMode\":88"))
        invalid(valid.replace("\"colorMode\":5", "\"colorMode\":\"5\""))
        invalid(valid.replace("true", "\"true\""))
        invalid(valid.replace("\"language\"", "\"grant\":true,\"language\""))
        invalid(valid.replace("\"language\"", "\"language\":\"en\",\"language\""))
        invalid(valid.dropLast(4))
        invalid(valid + "{}")
    }

    @Test
    fun inventoryIsBoundedAndUnambiguous() {
        invalid(json().replace("example", "../outside"))
        assertThrows(Exception::class.java) { SettingsArchive.encode(settings.copy(modules = listOf(item, item))) }
        assertThrows(Exception::class.java) { SettingsArchive.decode(ByteArray(524289).inputStream()) }
        assertThrows(Exception::class.java) { SettingsArchive.decode(byteArrayOf(-1).inputStream()) }
    }

    @Test
    fun previousAccessDecisionDoesNotGrantAccessAfterUpdate() {
        val event = PermissionEvent(5000L, "private.app", ServiceMode.ADB, AccessAction.GRANTED)
        val history = HistoryState(listOf(event))
        val record = DiagnosticsPolicy.lastAccessEvent(history, 5001L)
        assertEquals(DiagnosticsPolicy.AccessRecord("allow", 5000L, true), record)
        assertFalse(record.toString().contains(event.pkg))
        assertEquals(0, ServiceUiState(running = true, mode = ServiceMode.ADB).activeGrantCount(1L))
        for (installedAt in listOf(4999L, 5000L, null)) {
            assertFalse(DiagnosticsPolicy.lastAccessEvent(history, installedAt).beforeInstall)
        }
    }

    @Test
    fun missingHistoryAndReadFailureAreDifferent() {
        val unknown = DiagnosticsPolicy.lastAccessEvent(HistoryState(failed = true), 1L)
        val empty = DiagnosticsPolicy.lastAccessEvent(HistoryState(), 1L)
        assertEquals(DiagnosticsPolicy.AccessRecord("unknown"), unknown)
        assertEquals(DiagnosticsPolicy.AccessRecord("none"), empty)
    }

    @Test
    fun rawIdentifiersAndUnrecognizedArchitecturesDoNotEnterReports() {
        assertEquals("6.1.23", DiagnosticsPolicy.version("6.1.23-local-hostname-123"))
        assertNull(DiagnosticsPolicy.version("private.host"))
        assertEquals("arm64-v8a", DiagnosticsPolicy.abi(listOf("arm64-v8a", "secret", "10.0.2.2")))
        assertNull(DiagnosticsPolicy.timestamp("2026-01-02T03:04:05Z\nprivate"))
    }
}
