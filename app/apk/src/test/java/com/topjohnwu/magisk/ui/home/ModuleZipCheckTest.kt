package com.topjohnwu.magisk.ui.home

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
    fun identifiesEligibleAssetsAndMixedLegacyContent() {
        val zip = archive(
            "module.prop", "root/", "root/system/fonts/Display.TTF",
            "root/my_product/media/audio/ping.ogg", "root/odm/themes/icon.png",
            "root/apex/media/icon.png", "root/system/bin/file", "early-mount.d/readme"
        )
        assertEquals(
            ModuleZipCheck.Module(
                setOf("root/", "early-mount.d/"),
                setOf("/system/fonts", "/my_product/media", "/odm/themes")
            ),
            inspect(zip)
        )
    }

    @Test
    fun skipMountPreventsAssetsFromBeingAdvertisedAsActive() {
        assertEquals(
            ModuleZipCheck.Module(emptySet(), setOf("/product/media"), true),
            inspect(archive("module.prop", "skip_mount", "root/product/media/example.webp"))
        )
    }

    @Test
    fun ignoresHiddenFilesAndSpecialNodesInAssets() {
        val unsupported = listOf(
            "root/system/fonts/.replace", "root/odm/fonts/.hidden/test.ttf",
            "root/vendor/media/file.sh", "root/unknown/media/photo.jpg",
            "root/product/fonts/" + "sub/".repeat(15) + "font.ttf"
        )
        unsupported.forEach { path ->
            assertEquals(path, ModuleZipCheck.Module(setOf("root/")), inspect(archive("module.prop", path)))
        }
    }

    @Test
    fun checksBothPartitionAndFolderOnDevice() {
        val layout = ModuleZipCheck.Module(emptySet(), setOf("/odm/media", "/system/fonts", "/vendor/themes"))
        val visible = setOf("/system", "/system/fonts", "/odm", "/vendor/themes")
        val checked = layout.checkDevice(visible::contains)
        assertEquals(setOf("/odm/media", "/vendor/themes"), checked.unconfirmed)
        assertEquals(layout, checked.checkDevice { true })
        val skipped = layout.copy(skipMount = true)
        assertEquals(skipped, skipped.checkDevice { error("skip_mount must skip checks") })
    }

    @Test
    fun skipsLinksAndExecutablesWithAssetExtensions() {
        for (mode in listOf(0xa1ff, 0x81ed, 0x89a4, 0x21a4)) {
            val zip = archive("root/system/fonts/linked.ttf", "module.prop")
            val data = ByteBuffer.wrap(zip).order(ByteOrder.LITTLE_ENDIAN)
            val end = zip.size - "ZIP comment".length - 22
            data.putShort(data.getInt(end + 16) + 40, mode.toShort())
            assertEquals(ModuleZipCheck.Module(setOf("root/")), inspect(zip))
        }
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
