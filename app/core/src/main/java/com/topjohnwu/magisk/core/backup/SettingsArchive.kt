package com.topjohnwu.magisk.core.backup

import com.squareup.moshi.JsonReader
import com.squareup.moshi.JsonWriter
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale
import okio.Buffer

/** An inventory only. Imported records must never be treated as files, URLs or install requests. */
data class ModuleRecord(val id: String, val name: String, val version: String, val code: Int)

data class PortableSettings(
    val language: String,
    val color: Int,
    val checkAtStartup: Boolean,
    val modules: List<ModuleRecord> = emptyList(),
    val inventoryRead: Boolean = true,
) {
    fun withChoices(source: PortableSettings, language: Boolean, appearance: Boolean, updates: Boolean) = copy(
        language = if (language) source.language else this.language,
        color = if (appearance) source.color else color,
        checkAtStartup = if (updates) source.checkAtStartup else checkAtStartup,
    )
}

data class InventoryDiff(
    val changed: List<Pair<ModuleRecord, ModuleRecord>>,
    val backupOnly: List<ModuleRecord>,
    val deviceOnly: List<ModuleRecord>,
    val unchanged: List<ModuleRecord>,
) {
    companion object {
        fun compare(backup: PortableSettings, device: PortableSettings): InventoryDiff? {
            if (!backup.inventoryRead || !device.inventoryRead) return null
            val local = device.modules.associateBy { it.id }
            val saved = backup.modules.associateBy { it.id }
            if (local.size != device.modules.size || saved.size != backup.modules.size) return null
            val pairs = backup.modules.mapNotNull { old -> local[old.id]?.let { old to it } }
            val (same, changed) = pairs.partition { (a, b) -> a.code == b.code && a.version == b.version }
            return InventoryDiff(changed, backup.modules.filterNot { it.id in local },
                device.modules.filterNot { it.id in saved }, same.map { it.first })
        }
    }
}

/** Explicit, versioned allowlist. No general preference or database import. */
object SettingsArchive {
    private const val FORMAT = "dev.kitsunemask.manager.settings"
    private const val LIMIT = 512 * 1024
    private const val MAX_MODULES = 512
    private val idPattern = Regex("[A-Za-z0-9._-]{1,128}")
    private val tagPattern = Regex("[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8}){0,3}")

    fun language(tag: String, supported: List<String>): String {
        if (tag.isEmpty()) return ""
        require(tagPattern.matches(tag))
        val locale = Locale.forLanguageTag(tag)
        val choices = supported.filter { it.isNotBlank() }.associateWith { Locale.forLanguageTag(it) }
        return choices.entries.firstOrNull { it.value == locale }?.key
            ?: choices.entries.firstOrNull { it.value.language == locale.language && it.value.country.isEmpty() }?.key
            ?: error("Unsupported locale")
    }

    fun validInventory(records: List<ModuleRecord>): Boolean = try {
        validate(PortableSettings("", 0, false, records))
        true
    } catch (_: IllegalArgumentException) {
        false
    }

    private fun validate(s: PortableSettings) {
        require(s.language.isEmpty() || tagPattern.matches(s.language))
        require(s.color in 0..5 && s.modules.size <= MAX_MODULES)
        require(s.inventoryRead || s.modules.isEmpty())
        require(s.modules.distinctBy { it.id }.size == s.modules.size)
        s.modules.forEach { module ->
            require(idPattern.matches(module.id) && module.id != "." && module.id != "..")
            require(module.name.isNotBlank() && module.name.length <= 160 && module.version.length <= 96)
            require((module.name + module.version).none {
                it.isISOControl() || it.category == CharCategory.FORMAT || it == '\uFFFD'
            })
        }
    }

    fun encode(s: PortableSettings): ByteArray {
        validate(s)
        val buffer = Buffer()
        JsonWriter.of(buffer).use { writer ->
            writer.beginObject()
            writer.name("format").value(FORMAT)
            writer.name("schema").value(2L)
            writer.name("inventoryRead").value(s.inventoryRead)
            writer.name("language").value(s.language)
            writer.name("colorMode").value(s.color.toLong())
            writer.name("checkAtStartup").value(s.checkAtStartup)
            writer.name("modules").beginArray()
            for (record in s.modules) {
                writer.beginObject()
                writer.name("id").value(record.id)
                writer.name("name").value(record.name)
                writer.name("version").value(record.version)
                writer.name("versionCode").value(record.code.toLong())
                writer.endObject()
            }
            writer.endArray()
            writer.endObject()
        }
        require(buffer.size <= LIMIT)
        return buffer.readByteArray()
    }

    private fun JsonReader.stringValue(): String {
        require(peek() == JsonReader.Token.STRING)
        return nextString()
    }

    private fun JsonReader.number(): Int {
        require(peek() == JsonReader.Token.NUMBER)
        return nextInt()
    }

    private fun JsonReader.fields(field: (String) -> Unit) {
        val seen = mutableSetOf<String>()
        beginObject()
        while (hasNext()) {
            val name = nextName()
            require(seen.add(name))
            field(name)
        }
        endObject()
    }

    private fun JsonReader.record(): ModuleRecord {
        var id: String? = null
        var name: String? = null
        var version: String? = null
        var code: Int? = null
        fields { key ->
            when (key) {
                "id" -> id = stringValue()
                "name" -> name = stringValue()
                "version" -> version = stringValue()
                "versionCode" -> code = number()
                else -> error("Unknown module field")
            }
        }
        return ModuleRecord(requireNotNull(id), requireNotNull(name), requireNotNull(version), requireNotNull(code))
    }

    fun decode(input: InputStream): PortableSettings {
        val data = ByteArrayOutputStream()
        val block = ByteArray(8192)
        while (true) {
            val count = input.read(block)
            if (count < 0) break
            require(count > 0 && data.size() + count <= LIMIT)
            data.write(block, 0, count)
        }
        val text = data.toByteArray().decodeToString(throwOnInvalidSequence = true)
        JsonReader.of(Buffer().writeUtf8(text)).use { reader ->
            var format: String? = null
            var schema: Int? = null
            var language: String? = null
            var color: Int? = null
            var updates: Boolean? = null
            var modules: List<ModuleRecord>? = null
            var inventoryRead: Boolean? = null
            reader.fields { key ->
                when (key) {
                    "format" -> format = reader.stringValue()
                    "schema" -> schema = reader.number()
                    "inventoryRead" -> inventoryRead = reader.nextBoolean()
                    "language" -> language = reader.stringValue()
                    "colorMode" -> color = reader.number()
                    "checkAtStartup" -> updates = reader.nextBoolean()
                    "modules" -> {
                        reader.beginArray()
                        modules = buildList {
                            while (reader.hasNext()) {
                                require(size < MAX_MODULES)
                                add(reader.record())
                            }
                        }
                        reader.endArray()
                    }
                    else -> error("Unknown backup field")
                }
            }
            require(reader.peek() == JsonReader.Token.END_DOCUMENT && format == FORMAT)
            val records = requireNotNull(modules)
            val complete = when (schema) {
                1 -> { require(inventoryRead == null); records.isNotEmpty() }
                2 -> requireNotNull(inventoryRead)
                else -> error("Unsupported backup schema")
            }
            return PortableSettings(
                requireNotNull(language), requireNotNull(color), requireNotNull(updates), records, complete
            ).also(::validate)
        }
    }
}
