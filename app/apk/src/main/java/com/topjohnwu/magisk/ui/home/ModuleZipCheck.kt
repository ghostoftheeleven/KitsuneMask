package com.topjohnwu.magisk.ui.home

import com.topjohnwu.magisk.core.BuildConfig
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.concurrent.CancellationException

/** Reads names from a single-volume ZIP32 central directory. Never inflates entries. */
internal sealed interface ModuleZipCheck {
    data class Module(
        val extensions: Set<String>,
        val assets: Set<String> = emptySet(),
        val skipMount: Boolean = false,
        val unconfirmed: Set<String> = emptySet(),
    ) : ModuleZipCheck {
        fun checkDevice(directory: (String) -> Boolean): Module {
            if (skipMount) return this
            return copy(unconfirmed = assets.filterNotTo(linkedSetOf()) {
                directory(it.substringBeforeLast('/')) && directory(it)
            })
        }
    }
    data object MissingManifest : ModuleZipCheck
    data object Invalid : ModuleZipCheck
    data object TooLarge : ModuleZipCheck
    data object Unreadable : ModuleZipCheck

    companion object {
        private val partitions = BuildConfig.ASSET_ROOTS.split(',').toSet()
        private val folders = BuildConfig.ASSET_FOLDERS.split(',').toSet()
        private val suffixes = BuildConfig.ASSET_TYPES.split(',').toSet()

        private fun assetRoot(path: List<String>, mode: Int): String? {
            if (path.size !in 4..18 || path[1] !in partitions || path[2] !in folders) return null
            val fileType = mode and 0xf000
            if (fileType != 0 && fileType != 0x8000) return null
            // Unix set-id, sticky or executable bits.
            if (mode and 0xe49 != 0) return null
            if (path.any { it.startsWith('.') || it.any(Char::isISOControl) }) return null
            if (path.last().substringAfterLast('.', "").lowercase() !in suffixes) return null
            return "/${path[1]}/${path[2]}"
        }

        const val MAX_ARCHIVE = 128L * 1024 * 1024
        private const val MAX_DIRECTORY = 2 * 1024 * 1024
        private const val MAX_ENTRIES = 4096
        private const val END_RECORD = 22
        private const val CENTRAL_HEADER = 46

        private fun FileChannel.readAt(offset: Long, length: Int): ByteBuffer {
            val buffer = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN)
            while (buffer.hasRemaining()) {
                if (read(buffer, offset + buffer.position()) <= 0) throw EOFException()
            }
            return buffer
        }

        private fun ByteBuffer.u16(index: Int) = getShort(index).toInt() and 0xffff

        fun inspect(
            file: FileChannel,
            onEntry: (name: String, asset: Boolean) -> Unit = { _, _ -> },
        ): ModuleZipCheck {
            val size = file.size()
            if (size > MAX_ARCHIVE) return TooLarge
            if (size < END_RECORD) return Invalid

            // End record followed by up to 65535 bytes of comment.
            val length = minOf(size.toInt(), END_RECORD + 65535)
            val tail = file.readAt(size - length, length)
            val end = (length - END_RECORD downTo 0).firstOrNull {
                tail.getInt(it) == 0x06054b50 && it + END_RECORD + tail.u16(it + 20) == length
            } ?: return Invalid
            val count = tail.u16(end + 10)
            val bytes = tail.getInt(end + 12)
            val offset = tail.getInt(end + 16)
            if (count > MAX_ENTRIES || bytes > MAX_DIRECTORY) return TooLarge
            if (tail.getInt(end + 4) != 0 || count != tail.u16(end + 8) ||
                bytes < count * CENTRAL_HEADER || offset < 0 ||
                offset + bytes.toLong() != size - length + end
            ) return Invalid
            if (count == 0) return MissingManifest
            if (offset < 30 || file.readAt(0, 4).getInt(0) != 0x04034b50) return Invalid

            val directory = file.readAt(offset.toLong(), bytes)
            val paths = mutableSetOf<String>()
            val extensions = linkedSetOf<String>()
            val assets = linkedSetOf<String>()
            var manifest = false
            var skipMount = false
            var pos = 0
            repeat(count) {
                if (Thread.currentThread().isInterrupted) throw CancellationException()
                if (pos + CENTRAL_HEADER > bytes || directory.getInt(pos) != 0x02014b50 ||
                    directory.u16(pos + 8) and 1 != 0 || directory.u16(pos + 34) != 0 ||
                    directory.getInt(pos + 42) !in 0..(offset - 30)
                ) return Invalid
                val mode = directory.getInt(pos + 38) ushr 16
                val fileType = mode and 0xf000
                val start = pos + CENTRAL_HEADER
                val stop = start + directory.u16(pos + 28)
                pos = stop + directory.u16(pos + 30) + directory.u16(pos + 32)
                if (pos > bytes || start == stop) return Invalid
                val name = String(directory.array(), start, stop - start, Charsets.UTF_8)
                val path = name.removeSuffix("/")
                if ('\\' in path || '\u0000' in path || '\uFFFD' in path ||
                    path.split('/').any { it.isEmpty() || it == "." || it == ".." } ||
                    !paths.add(path)
                ) return Invalid
                if (name == "module.prop") {
                    if (fileType != 0 && fileType != 0x8000) return Invalid
                    manifest = true
                }
                if (name == "skip_mount") skipMount = true
                val target = if (name.startsWith("root/") && !name.endsWith('/')) {
                    assetRoot(path.split('/'), mode)
                } else null
                if (!name.endsWith('/')) onEntry(path, target != null)
                when (val prefix = name.substringBefore('/')) {
                    "root" -> if (!name.endsWith('/') && '/' in name) {
                        if (target == null) extensions.add("root/") else assets.add(target)
                    }
                    "early-mount", "early-mount.d", "initrc.d" -> {
                        if ('/' in name) extensions.add("$prefix/")
                        if (name.startsWith("$prefix/initrc.d/")) extensions.add("initrc.d/")
                    }
                }
            }
            if (pos != bytes) return Invalid
            return if (manifest) Module(extensions, assets, skipMount) else MissingManifest
        }
    }
}
