package com.topjohnwu.magisk.ui.module

import com.topjohnwu.magisk.ui.home.ModuleZipCheck
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipFile
import kotlin.coroutines.cancellation.CancellationException

internal data class ModuleManifest(
    val id: String,
    val name: String,
    val version: String,
    val code: Int?,
    val author: String,
    val description: String,
) {
    val displayVersion: String get() = versionLabel(version, code)

    companion object {
        private val validId = Regex("[A-Za-z][A-Za-z0-9_.-]{0,254}")

        fun parse(text: String): ModuleManifest? {
            if ('\u0000' in text || '\uFFFD' in text) return null
            val fields = mutableMapOf<String, String>()
            for (line in text.lineSequence()) {
                val key = line.substringBefore('=')
                if (key !in setOf("id", "name", "author", "version", "versionCode", "description")) continue
                if (fields.put(key, line.substringAfter('=', "")) != null) return null
            }
            val id = fields["id"]?.takeIf { validId.matches(it) } ?: return null
            val code = fields["versionCode"]?.trim()?.toIntOrNull()?.takeIf { it >= 0 }
            return ModuleManifest(
                id, fields["name"].orEmpty().label().ifEmpty { id }, fields["version"].orEmpty().label(),
                code, fields["author"].orEmpty().label(), fields["description"].orEmpty().label(512),
            )
        }
    }
}

internal fun String.label(limit: Int = 128) =
    filterNot { it.isISOControl() || it.category == CharCategory.FORMAT }.trim().take(limit)

internal fun versionLabel(name: String, code: Int?): String {
    val version = name.label()
    return when {
        code == null || code < 0 -> version.ifEmpty { "—" }
        version.isBlank() || version == code.toString() -> code.toString()
        else -> "$version ($code)"
    }
}

internal enum class ModuleChange {
    NEW, UPDATE, SAME, DOWNGRADE, UNKNOWN;

    companion object {
        fun compare(installed: Int?, proposed: Int?): ModuleChange = when {
            installed == null -> NEW
            installed < 0 || proposed == null -> UNKNOWN
            installed < proposed -> UPDATE
            installed > proposed -> DOWNGRADE
            else -> SAME
        }
    }
}

internal data class ModuleArchive(
    val layout: ModuleZipCheck,
    val manifest: ModuleManifest? = null,
    val targets: Set<String> = emptySet(),
    val zygiskAbis: Set<String> = emptySet(),
    val scripts: Boolean = false,
) {
    companion object {
        private const val MAX_PROP = 65536
        private val hooks = setOf(
            "customize.sh", "install.sh", "post-fs-data.sh", "service.sh", "action.sh", "uninstall.sh"
        )

        // Copy only once. The picker or download provider may replace the original later.
        fun copy(input: InputStream, output: OutputStream): Boolean {
            val bytes = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                if (Thread.currentThread().isInterrupted) throw CancellationException()
                val n = input.read(bytes)
                if (n == -1) return true
                total += n
                if (n == 0 || total > ModuleZipCheck.MAX_ARCHIVE) return false
                output.write(bytes, 0, n)
            }
        }

        // Only module.prop is decompressed, with a second cap on bytes actually read.
        private fun inspectManifest(file: File): ModuleManifest? = ZipFile(file).use { archive ->
            val entry = archive.getEntry("module.prop") ?: return null
            if (entry.size !in 1L..MAX_PROP.toLong() || entry.compressedSize !in 1L..(2L * MAX_PROP)) return null
            val bytes = ByteArray(entry.size.toInt())
            archive.getInputStream(entry).use { input ->
                var offset = 0
                while (offset < bytes.size) {
                    val n = input.read(bytes, offset, bytes.size - offset)
                    if (n <= 0) return null
                    offset += n
                }
                if (input.read() != -1 || CRC32().apply { update(bytes) }.value != entry.crc) return null
            }
            ModuleManifest.parse(bytes.toString(Charsets.UTF_8))
        }

        fun inspect(file: File, isDirectory: (String) -> Boolean): ModuleArchive {
            val targets = linkedSetOf<String>()
            val abis = linkedSetOf<String>()
            var scripts = false
            val layout = file.inputStream().use {
                ModuleZipCheck.inspect(it.channel) { name, asset ->
                    when {
                        name in hooks -> scripts = true
                        name.startsWith("zygisk/") && name.endsWith(".so") -> {
                            val abi = name.removePrefix("zygisk/").removeSuffix(".so")
                            if (abi.length in 1..32 && '/' !in abi) abis += abi.label()
                        }
                        asset -> targets += name.removePrefix("root/")
                        name.startsWith("system/") -> targets += mountedPath(name)
                    }
                }
            }
            if (layout !is ModuleZipCheck.Module) return ModuleArchive(layout)
            val manifest = try {
                inspectManifest(file)
            } catch (_: IOException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
            return ModuleArchive(
                layout.checkDevice(isDirectory), manifest, if (layout.skipMount) emptySet() else targets,
                abis, scripts,
            )
        }

        // Map the conventional partition aliases to the same names as legacy assets.
        fun mountedPath(path: String): String = when {
            path.startsWith("system/vendor/") || path.startsWith("system/product/") ||
                path.startsWith("system/system_ext/") -> path.removePrefix("system/")
            else -> path
        }
    }
}
