package com.topjohnwu.magisk.ui.home

import com.topjohnwu.magisk.core.update.ManagerDownload
import com.topjohnwu.magisk.core.update.SavedDownload
import com.topjohnwu.magisk.core.update.ManagerPolicy
import com.topjohnwu.magisk.core.update.ManagerRelease
import com.topjohnwu.magisk.core.update.ReleaseFile
import com.topjohnwu.magisk.core.update.RepositoryRelease
import java.io.EOFException
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ManagerDownloadTest {
    @get:Rule val temp = TemporaryFolder()
    private val data = ByteArray(220_000) { (it % 129).toByte() }
    private val size = data.size.toLong()
    private val hash = ManagerPolicy.hex(MessageDigest.getInstance("SHA-256").digest(data))
    private val apk = ReleaseFile(
        "Kitsune-Mask-31.1-alpha.6.apk",
        "https://github.com/ghostoftheeleven/KitsuneMask/releases/download/v31.1-kitsune.alpha.6/Kitsune-Mask-31.1-alpha.6.apk",
        size, "uploaded", "sha256:$hash"
    )
    private val release = ManagerRelease("v31.1-kitsune.alpha.6", apk, 3110006)

    private fun download() = ManagerDownload(release, temp.root)

    @Test fun startupUsesOnlyBoundedLocalDataAndRequiresAnExactReleaseMatch() {
        val name = download().file.name
        val saved = requireNotNull(SavedDownload.parse(name, 44000L))
        assertEquals(20, saved.percent)
        assertEquals(true, saved.matches(release))
        assertEquals(false, saved.matches(release.copy(code = 3110007)))
        assertEquals(false, saved.matches(release.copy(apk = apk.copy(size = size + 1))))
        assertEquals(false, saved.matches(release.copy(apk = apk.copy(digest = "sha256:${"1".repeat(64)}"))))
        for (invalid in listOf("../$name", name.uppercase(), "$name.tmp", name.replace("-3110006-", "-03110006-"))) {
            assertEquals(null, SavedDownload.parse(invalid, 1))
        }
        assertEquals(null, SavedDownload.parse(name, size + 1))
    }

    @Test
    fun notesComeFromTheResolvedReleaseAndMayBeMissing() {
        val entry = RepositoryRelease(release.tag, false, "2026-01-01", listOf(apk), "# A\n- B\n")
        val config = "magisk.applicationId=dev.kitsunemask.manager\nmagisk.versionCode=31100\nmagisk.kitsuneRevision=6"
        assertEquals("# A\n- B", ManagerPolicy.resolve(entry, config).notes)
        assertEquals("", ManagerPolicy.resolve(entry.copy(body = null), config).notes)
    }

    @Test
    fun interruptionSurvivesRestartThenUsesExactContentRange() {
        val initial = download()
        assertThrows(EOFException::class.java) {
            initial.receive(0L, 200, null, size, data.copyOf(44000).inputStream()) {}
        }
        val next = download()
        assertEquals(44000L, next.offset)
        assertEquals(20, next.percentage)
        val progress = mutableListOf<Int>()
        next.receive(next.offset, 206, "bytes 44000-219999/220000", -1L,
            data.copyOfRange(44000, data.size).inputStream()) { progress.add(it) }
        assertEquals(20, progress.first())
        assertEquals(100, progress.last())
        assertArrayEquals(data, next.file.readBytes())
        next.verify {}
    }

    @Test
    fun pauseKeepsOnlyWrittenBytesAndServerCanReturnFullFile() {
        val first = download()
        assertThrows(CancellationException::class.java) {
            first.receive(0L, 200, null, size, data.inputStream()) {
                if (it > 0) throw CancellationException()
            }
        }
        val next = download()
        assertEquals(65536L, next.offset)
        next.receive(next.offset, 200, null, size, data.inputStream()) {}
        assertArrayEquals(data, next.file.readBytes())
        next.verify {}
    }

    @Test
    fun malformedResponsesNeverAppendToThePrefix() {
        val next = download()
        val prefix = data.copyOf(1024)
        next.file.writeBytes(prefix)
        fun reject(status: Int, range: String?, length: Long = -1L) {
            assertThrows(IllegalArgumentException::class.java) {
                next.receive(1024L, status, range, length, data.inputStream()) {}
            }
            assertArrayEquals(prefix, next.file.readBytes())
        }
        reject(206, null)
        reject(206, "bytes 0-219999/220000")
        reject(206, "bytes 1024-219998/220000")
        reject(206, "bytes 1024-219999/220001")
        reject(206, "bytes 1024-219999/220000", size)
        reject(200, "bytes 1024-219999/220000")
        reject(200, null, size - 1024)
        reject(500, null)
    }

    @Test
    fun resumedDownloadRechecksThePrefixAndRefusesExtraBytes() {
        val next = download()
        next.file.writeBytes(data.copyOf(35).apply { this[4]++ })
        next.receive(next.offset, 206, "bytes 35-219999/220000", size - 35,
            data.copyOfRange(35, data.size).inputStream()) {}
        assertThrows(IllegalArgumentException::class.java) { next.verify {} }
        assertThrows(IllegalArgumentException::class.java) {
            next.receive(0L, 200, null, -1L, (data + 1.toByte()).inputStream()) {}
        }
        assertTrue(next.file.length() <= size)
    }

    @Test
    fun cacheIdentityIncludesVersionSizeAndDigest() {
        val first = download()
        first.file.writeBytes(data.copyOf(127))
        for (other in listOf(
            release.copy(code = release.code + 1), release.copy(tag = "v31.1-kitsune.alpha.7"),
            release.copy(apk = apk.copy(size = size + 1)), release.copy(apk = apk.copy(digest = "sha256:" + "f".repeat(64))),
        )) {
            val changed = ManagerDownload(other, temp.root)
            assertNotEquals(first.file, changed.file)
            assertEquals(0L, changed.offset)
        }
    }

    @Test
    fun historyRetainsNewestActualInstallsWithoutDuplicatingStartup() {
        val now = ManagerInstall("31.1-kitsune.alpha.6", 3110006, 3000L)
        val first = InstallHistory.record("broken\nunknown|0|v0", now)
        assertEquals(listOf(now), InstallHistory.read(first))
        assertEquals(first, InstallHistory.record(first, now))
        val many = (1..50).fold(first) { records, index ->
            InstallHistory.record(records, now.copy(code = now.code + index, installedAt = now.installedAt + index))
        }
        val records = InstallHistory.read(many)
        assertEquals(24, records.size)
        assertEquals(now.code + 50, records.first().code)
        assertEquals(now.code + 27, records.last().code)
    }

    @Test
    fun onlyNotifyOnceForANewerVersion() {
        assertFalse(InstallHistory.shouldNotify(5, 6, 0))
        assertFalse(InstallHistory.shouldNotify(6, 6, 0))
        assertFalse(InstallHistory.shouldNotify(7, 6, 7))
        assertTrue(InstallHistory.shouldNotify(7, 6, 0))
        assertTrue(InstallHistory.shouldNotify(8, 6, 7))
    }
}
