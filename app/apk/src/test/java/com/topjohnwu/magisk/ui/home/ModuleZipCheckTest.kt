package com.topjohnwu.magisk.ui.home

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ModuleZipCheckTest {
    @get:Rule val folder = TemporaryFolder()

    private fun archive(vararg names: String): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            zip.setComment("ZIP comment")
            for (name in names) {
                zip.putNextEntry(ZipEntry(name))
                if (!name.endsWith('/')) zip.write("test".toByteArray())
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    private fun inspect(bytes: ByteArray): ModuleZipCheck {
        val file = folder.newFile()
        file.writeBytes(bytes)
        return file.inputStream().use { ModuleZipCheck.inspect(it.channel) }
    }

    @Test
    fun standardModuleWithSimilarNames() {
        assertEquals(
            ModuleZipCheck.Module(emptySet()),
            inspect(archive("system/root/file", "rootless/", "module.prop", "early-mount.txt"))
        )
    }

    @Test
    fun detectsImplicitAndExplicitLegacyDirectories() {
        val zip = archive(
            "module.prop", "root/odm/file", "root/odm/other", "early-mount/",
            "early-mount.d/initrc.d/test.rc"
        )
        assertEquals(
            ModuleZipCheck.Module(setOf("root/", "early-mount/", "early-mount.d/", "initrc.d/")),
            inspect(zip)
        )
    }

    @Test
    fun needsManifestFileAtTopLevel() {
        assertEquals(ModuleZipCheck.MissingManifest, inspect(archive("dir/module.prop")))
        assertEquals(ModuleZipCheck.MissingManifest, inspect(archive("module.prop/")))
        assertEquals(ModuleZipCheck.MissingManifest, inspect(archive()))
    }

    @Test
    fun rejectsAmbiguousPathsAndDuplicates() {
        for (path in listOf("../test", "dir/./file", "/absolute", "root\\file", "dir//file")) {
            assertEquals(path, ModuleZipCheck.Invalid, inspect(archive("module.prop", path)))
        }
        assertEquals(ModuleZipCheck.Invalid, inspect(archive("module.prop", "module.prop/")))
    }

    @Test
    fun rejectsInvalidOffsetsAndTruncatedFiles() {
        val zip = archive("module.prop")
        assertEquals(ModuleZipCheck.Invalid, inspect(zip.copyOf(zip.size - 1)))
        assertEquals(ModuleZipCheck.Invalid, inspect(byteArrayOf(1, 2, 3)))
        val endRecord = zip.size - "ZIP comment".length - 22
        zip[endRecord + 19] = 0x7f
        assertEquals(ModuleZipCheck.Invalid, inspect(zip))
    }

    @Test
    fun limitsEntriesAndPhysicalSizeBeforeScanning() {
        val zip = archive(*Array(4097) { "entry-$it" })
        assertEquals(ModuleZipCheck.TooLarge, inspect(zip))
        RandomAccessFile(folder.newFile(), "rw").use { file ->
            file.setLength(128L * 1024 * 1024 + 1)
            assertEquals(ModuleZipCheck.TooLarge, ModuleZipCheck.inspect(file.channel))
        }
    }
}
