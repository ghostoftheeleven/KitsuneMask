package dev.kitsunemask.bridge.service

import android.os.IBinder
import android.os.ParcelFileDescriptor
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import moe.shizuku.server.IRemoteProcess

/** Pure-Java IRemoteProcess with lazy pipes; child dies with its owner or grant. */
internal class RemoteProcessHolder(
    private val process: Process,
    ownerToken: IBinder?,
    private val onClosed: (RemoteProcessHolder) -> Unit,
) : IRemoteProcess.Stub() {
    private val outPipe by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { pipeTo(process.outputStream) }
    private val inPipe by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { pipeFrom(process.inputStream) }
    private val errPipe by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { pipeFrom(process.errorStream) }

    private val deathRecipient = IBinder.DeathRecipient {
        runCatching { destroyQuietly() }
    }

    init {
        if (ownerToken != null) {
            runCatching { ownerToken.linkToDeath(deathRecipient, 0) }
        }
    }

    override fun getOutputStream(): ParcelFileDescriptor = outPipe

    override fun getInputStream(): ParcelFileDescriptor = inPipe

    override fun getErrorStream(): ParcelFileDescriptor = errPipe

    override fun waitFor(): Int = process.waitFor()

    override fun exitValue(): Int = process.exitValue()

    override fun destroy() = destroyQuietly()

    fun destroyQuietly() {
        runCatching { if (alive()) process.destroy() }
        runCatching { onClosed(this) }
    }

    override fun alive(): Boolean = try {
        process.exitValue()
        false
    } catch (_: IllegalThreadStateException) {
        true
    }

    override fun waitForTimeout(timeout: Long, unitName: String?): Boolean {
        if (timeout < 0L) return false
        val unit = runCatching { TimeUnit.valueOf(unitName ?: "MILLISECONDS") }.getOrDefault(TimeUnit.MILLISECONDS)
        val totalNanos = unit.toNanos(timeout.coerceAtMost(86_400_000L))
        val start = System.nanoTime()
        while (true) {
            if (!alive()) return true
            val elapsed = System.nanoTime() - start
            if (totalNanos <= 0L || elapsed >= totalNanos) return false
            val remainingMs = TimeUnit.NANOSECONDS.toMillis(totalNanos - elapsed)
            try {
                Thread.sleep(remainingMs.coerceIn(1L, 50L))
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
    }

    private fun pipeFrom(input: InputStream): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createPipe()
        val writer = ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])
        Thread({
            try {
                input.copyTo(writer)
            } catch (_: Exception) {
            } finally {
                runCatching { writer.flush() }
                runCatching { writer.close() }
                runCatching { input.close() }
            }
        }, "KitsunePipeOut").apply { isDaemon = true; start() }
        return pipe[0]
    }

    private fun pipeTo(output: OutputStream): ParcelFileDescriptor {
        val pipe = ParcelFileDescriptor.createPipe()
        val reader = ParcelFileDescriptor.AutoCloseInputStream(pipe[0])
        Thread({
            try {
                reader.copyTo(output)
            } catch (_: Exception) {
            } finally {
                runCatching { reader.close() }
                runCatching { output.flush() }
                runCatching { output.close() }
            }
        }, "KitsunePipeIn").apply { isDaemon = true; start() }
        return pipe[1]
    }
}
