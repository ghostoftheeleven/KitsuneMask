package com.topjohnwu.magisk.ui.module

import com.topjohnwu.magisk.ui.home.ModuleZipCheck
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ModuleArchiveTest {
    @get:Rule val folder = TemporaryFolder()

    private fun inspect(metadata: String, vararg files: String): ModuleArchive {
        val file = folder.newFile()
        ZipOutputStream(file.outputStream()).use { archive ->
            archive.putNextEntry(ZipEntry("module.prop"))
            archive.write(metadata.toByteArray())
            archive.closeEntry()
            for (name in files) {
                archive.putNextEntry(ZipEntry(name))
                archive.closeEntry()
            }
        }
        return ModuleArchive.inspect(file) { true }
    }

    @Test
    fun readsMetadataAndPropertiesWithEmbeddedEquals() {
        val report = inspect(
            "id=sample.abc\r\nname=Sample\r\nversion=v2\r\nversionCode=20\r\nauthor=Author\r\ndescription=A=B",
            "zygisk/arm64-v8a.so", "customize.sh",
        )
        assertEquals(ModuleManifest("sample.abc", "Sample", "v2", 20, "Author", "A=B"), report.manifest)
        assertEquals("v2 (20)", report.manifest?.displayVersion)
        assertTrue(report.scripts)
        assertEquals(setOf("arm64-v8a"), report.zygiskAbis)
    }

    @Test
    fun preservesLegacyLayoutResultsAndNormalizesMountTargets() {
        val report = inspect(
            "id=sample", "root/vendor/media/clip.ogg", "system/vendor/media/clip.ogg",
            "root/system/fonts/type.ttf", "system/fonts/type.ttf", "system/product/media/wall.png",
            "root/unknown/fonts/skip.ttf", "README.md",
        )
        assertEquals(setOf("vendor/media/clip.ogg", "system/fonts/type.ttf", "product/media/wall.png"), report.targets)
        assertEquals(setOf("root/"), (report.layout as ModuleZipCheck.Module).extensions)
        assertFalse(report.scripts)
    }

    @Test
    fun comparesOverlaysAgainstExistingFilesAndIgnoresDisabledMounts() {
        val report = inspect("id=sample", "system/vendor/media/clip.ogg", "root/system/fonts/type.ttf")
        val index = ModuleConflicts(report.targets)
        val existing = folder.newFolder().canonicalFile
        existing.resolve("root/vendor/media").mkdirs()
        existing.resolve("root/vendor/media/other.ogg").writeText("placeholder")
        assertFalse(index.matches(existing))
        existing.resolve("root/vendor/media/clip.ogg").writeText("placeholder")
        assertTrue(index.matches(existing))
        existing.resolve("skip_mount").createNewFile()
        assertFalse(index.matches(existing))
        val standard = folder.newFolder().canonicalFile
        standard.resolve("system/fonts").mkdirs()
        standard.resolve("system/fonts/type.ttf").writeText("placeholder")
        assertTrue(index.matches(standard))
        assertFalse(index.incomplete)
    }

    @Test
    fun limitsOverlyDeepOverlapChecksAndSignalsPartialResults() {
        val report = inspect("id=sample", "system/fonts/" + "sub/".repeat(20) + "test.ttf")
        val index = ModuleConflicts(report.targets)
        assertTrue(index.incomplete)
        assertFalse(index.matches(folder.newFolder().canonicalFile))
    }

    @Test
    fun skipMountSuppressesFileOverlapWarnings() {
        val report = inspect("id=sample", "skip_mount", "system/fonts/font.ttf", "root/product/media/sound.ogg")
        assertTrue(report.targets.isEmpty())
        assertTrue((report.layout as ModuleZipCheck.Module).skipMount)
    }

    @Test
    fun metadataIsBoundedAndLabelsCannotReorderText() {
        assertNull(inspect("id=alpha\ndescription=" + "x".repeat(65536)).manifest)
        val manifest = inspect("id=alpha\nname=ab\u202Ecd\t\nauthor=" + "x".repeat(512)).manifest!!
        assertEquals("abcd", manifest.name)
        assertEquals(128, manifest.author.length)
        assertEquals("alpha", inspect("id=alpha").manifest?.name)
    }

    @Test
    fun rejectsMissingAmbiguousOrInvalidIdentifiers() {
        for (props in listOf("name=Sample", "id=", "id=alpha\nid=beta", "id=a/b", "id=a b", "id=abc\u0000")) {
            assertNull(inspect(props).manifest)
        }
    }

    @Test
    fun doesNotOfferMalformedZipForInstallation() {
        val file = folder.newFile()
        file.writeText("not a ZIP")
        val report = ModuleArchive.inspect(file) { false }
        assertEquals(ModuleZipCheck.Invalid, report.layout)
        assertNull(report.manifest)
    }

    @Test
    fun comparesNumericCodesIndependentlyOfVersionLabels() {
        assertEquals(ModuleChange.NEW, ModuleChange.compare(null, 1))
        assertEquals(ModuleChange.UPDATE, ModuleChange.compare(9, 10))
        assertEquals(ModuleChange.SAME, ModuleChange.compare(10, 10))
        assertEquals(ModuleChange.DOWNGRADE, ModuleChange.compare(10, 9))
        assertEquals(ModuleChange.UNKNOWN, ModuleChange.compare(-1, 10))
        assertEquals(ModuleChange.UNKNOWN, ModuleChange.compare(10, null))
        assertNull(ModuleManifest.parse("id=sample\nversionCode=nan")?.code)
    }

    @Test
    fun stagePreservesBytesAndBoundsUnknownLengthStreams() {
        val bytes = ByteArray(130000) { it.toByte() }
        val output = ByteArrayOutputStream()
        assertTrue(ModuleArchive.copy(bytes.inputStream(), output))
        assertArrayEquals(bytes, output.toByteArray())
        val endless = object : InputStream() {
            override fun read() = 0
            override fun read(b: ByteArray, off: Int, len: Int) = len
        }
        var written = 0L
        val sink = object : OutputStream() {
            override fun write(b: Int) { written++ }
            override fun write(b: ByteArray, off: Int, len: Int) { written += len }
        }
        assertFalse(ModuleArchive.copy(endless, sink))
        assertEquals(ModuleZipCheck.MAX_ARCHIVE, written)
    }

    @Test
    fun historyKeepsNewestDecisionsAndActualResults() {
        val entries = List(140) {
            ModuleEvent(ModuleOperation.entries[it % ModuleOperation.entries.size], it % 2 == 0,
                "Name $it", "v1 → v2", 1000L - it)
        }
        val stream = ByteArrayOutputStream()
        ModuleHistoryCodec.write(entries, stream)
        val bytes = stream.toByteArray()
        assertEquals(entries.take(128), ModuleHistoryCodec.read(bytes.inputStream()))
        assertThrows(IOException::class.java) {
            ModuleHistoryCodec.read(bytes.copyOf(bytes.size - 1).inputStream())
        }
    }

    @Test
    fun clearingHistoryCanPersistAnEmptyList() {
        val stream = ByteArrayOutputStream()
        ModuleHistoryCodec.write(emptyList(), stream)
        assertTrue(ModuleHistoryCodec.read(stream.toByteArray().inputStream()).isEmpty())
    }
}
