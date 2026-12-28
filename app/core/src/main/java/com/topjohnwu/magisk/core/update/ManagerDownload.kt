package com.topjohnwu.magisk.core.update

import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

/**
 * Partial bytes live outside the FileProvider directory, keyed by the resolved
 * release. No redirect URL or other temporary credential is persisted.
 */
class ManagerDownload(private val release: ManagerRelease, directory: File) {
    private val size = release.apk.size
    val file = File(directory, "${release.tag}-${release.code}-$size-${release.hash}.part.apk")

    val offset: Long get() = file.length().takeIf { it in 1..size } ?: 0L
    val percentage: Int get() = (offset * 100 / size).toInt()

    /** A full 200 response to Range is valid, but must replace the prefix. */
    fun receive(
        requested: Long,
        status: Int,
        range: String?,
        length: Long,
        body: InputStream,
        progress: (Int) -> Unit,
    ) {
        val start = when (status) {
            200 -> {
                require(range == null)
                0L
            }
            206 -> {
                require(requested in 1 until size && file.length() == requested)
                require(range == "bytes $requested-${size - 1}/$size")
                requested
            }
            else -> throw IllegalArgumentException("Unexpected response to an APK request")
        }
        require(length == -1L || length == size - start)
        var copied = start
        val buffer = ByteArray(64 * 1024)
        FileOutputStream(file, start != 0L).use { out ->
            while (true) {
                progress((copied * 100 / size).toInt())
                val count = body.read(buffer)
                if (count < 0) break
                require(count > 0 && copied + count <= size)
                out.write(buffer, 0, count)
                copied += count
            }
        }
        // An interrupted response is resumable, even with no Content-Length.
        if (copied < size) throw EOFException("Incomplete APK")
    }

    /** Verify the entire file, including any bytes written before a restart. */
    fun verify(checkActive: () -> Unit) {
        file.inputStream().use { input ->
            ManagerPolicy.copyVerified(release, input, null) { checkActive() }
        }
    }
}
