package com.topjohnwu.magisk.ui.home

import com.topjohnwu.magisk.core.update.ManagerPolicy
import com.topjohnwu.magisk.core.update.ReleaseFile
import com.topjohnwu.magisk.core.update.RepositoryRelease
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class ManagerPolicyTest {
    // Pinned to the published Alpha 1 release.json and app/gradle.properties at its tag.
    private val releases = "https://github.com/ghostoftheeleven/KitsuneMask/releases"
    private val tag = "v31.1-kitsune.alpha.1"
    private val file = "Kitsune-Mask-31.1-alpha.1.apk"
    private val hash = "29a715a848df2440c7ccfbf5a3b8186aceadabe21e5e94fca6290331904b50ab"
    private val signer = "2f585dabbf4a2f5e7b61a6b6c60b03a9d2d4d65c97b223a5fdc177ea5906917f"
    private val apk = ReleaseFile(file, "$releases/download/$tag/$file", 10_744_779, "uploaded", "sha256:$hash")
    private val alpha = RepositoryRelease(tag, false, "2026-01-02T00:00:00Z", listOf(apk))
    private val properties = """
        # Magisk
        magisk.versionCode=31100
        magisk.kitsuneRevision=1
        magisk.applicationId=dev.kitsunemask.manager
    """.trimIndent()

    @Test
    fun publishedManagerUsesTaggedGradleRevision() {
        val source = apk.copy(name = file.removeSuffix(".apk") + "-source.tar.gz")
        val release = ManagerPolicy.resolve(alpha.copy(assets = listOf(source, apk)), properties)
        assertEquals(3_110_001, release.code)
        assertEquals("31.1-kitsune.alpha.1", release.version)
        assertEquals("$releases/tag/$tag", release.page)
        assertEquals(apk, release.apk)
        assertEquals(hash, release.hash)
        val newer = properties.replace("Revision=1", "Revision=12")
        assertEquals(3_110_012, ManagerPolicy.resolve(alpha, newer).code)
    }

    @Test
    fun newestPublishedKitsuneIncludesPrereleasesAndSkipsDrafts() {
        val skipped = listOf(
            alpha.copy(draft = true), alpha.copy(published = null),
            alpha.copy(tag = "v31.1"), alpha.copy(tag = "canary31101"),
            alpha.copy(tag = "v31.1-kitsune/../x"), alpha.copy(tag = "$tag%2F.."),
        )
        assertNull(ManagerPolicy.latest(skipped))
        val old = alpha.copy(tag = "v31.0-kitsune", published = "2025-12-01T00:00:00Z")
        assertEquals(alpha, ManagerPolicy.latest(skipped + listOf(alpha, old)))
        for (invalid in skipped) {
            assertThrows(IllegalArgumentException::class.java) { ManagerPolicy.resolve(invalid, properties) }
        }
    }

    @Test
    fun requiresOneCanonicalApkForThisRepositoryAndTag() {
        val badUrls = listOf(
            apk.url.replace("https:", "http:"),
            apk.url.replace("github.com", "github.com.example.org"),
            apk.url.replace("ghostoftheeleven", "another"),
            apk.url.replace(tag, "v31.1-kitsune.alpha.2"),
            apk.url.replace(file, "../$file"),
            apk.url + "?other=1",
        )
        val badAssets = listOf(
            emptyList(), listOf(apk, apk), listOf(apk.copy(name = "../$file")),
            listOf(apk.copy(name = "app-debug.apk")),
        ) + badUrls.map { listOf(apk.copy(url = it)) }
        for (assets in badAssets) {
            assertThrows(IllegalArgumentException::class.java) {
                ManagerPolicy.resolve(alpha.copy(assets = assets), properties)
            }
        }
    }

    @Test
    fun rejectsIncompleteOrUnverifiableAssets() {
        val invalid = listOf(
            apk.copy(state = "starter"), apk.copy(size = 0), apk.copy(size = -1),
            apk.copy(size = 128L * 1024 * 1024 + 1), apk.copy(digest = null),
            apk.copy(digest = hash), apk.copy(digest = "sha256:" + hash.drop(1)),
            apk.copy(digest = "sha256:g" + hash.drop(1)),
        )
        for (asset in invalid) {
            assertThrows(IllegalArgumentException::class.java) {
                ManagerPolicy.resolve(alpha.copy(assets = listOf(asset)), properties)
            }
        }
    }

    @Test
    fun rejectsMismatchedPackageMissingRevisionAndIntegerOverflow() {
        val badConfig = listOf(
            properties.replace(".manager", ".phone"),
            properties.replace("magisk.kitsuneRevision=1", ""),
            properties.replace("31100", "0"),
            properties.replace("31100", "21000000"),
            properties.replace("31100", "2147483648"),
        ) + listOf("0", "-1", "100", "alpha", "1.5").map { properties.replace("Revision=1", "Revision=$it") }
        for (config in badConfig) {
            assertThrows(IllegalArgumentException::class.java) { ManagerPolicy.resolve(alpha, config) }
        }
    }

    @Test
    fun packageAndBothSigningIdentitiesMustMatchAndVersionMustIncrease() {
        val release = ManagerPolicy.resolve(alpha, properties)
        fun verify(
            installedCode: Long = 3_110_000,
            installedSigner: String? = signer,
            name: String = "dev.kitsunemask.manager",
            version: String? = "31.1-kitsune.alpha.1",
            code: Long = 3_110_001,
            apkSigner: String? = signer,
        ) = ManagerPolicy.verifyPackage(release, installedCode, installedSigner, name, version, code, apkSigner)

        verify()
        val invalid = IllegalArgumentException::class.java
        assertThrows(invalid) { verify(installedCode = 3_110_001) }
        assertThrows(invalid) { verify(installedCode = 3_110_002) }
        assertThrows(invalid) { verify(code = 3_110_002) }
        assertThrows(invalid) { verify(name = "dev.kitsunemask.phone") }
        assertThrows(invalid) { verify(version = null) }
        assertThrows(invalid) { verify(version = "31.1-kitsune.alpha.2") }
        assertThrows(invalid) { verify(apkSigner = null) }
        assertThrows(invalid) { verify(installedSigner = null) }
        assertThrows(invalid) { verify(apkSigner = hash) }
        assertThrows(invalid) { verify(installedSigner = hash) }
        assertThrows(invalid) { verify(installedSigner = hash, apkSigner = hash) }
    }

    private val payload = ByteArray(131_089) { it.toByte() }
    private val streamApk = apk.copy(
        size = payload.size.toLong(),
        digest = "sha256:b4935a6cd264749cf4ad8533daaafb8c8d7e4fdd23d9f43a3ec1b91d462bc554",
    )

    @Test
    fun streamingVerifiesMultipleBuffersAndReportsProgress() {
        val release = ManagerPolicy.resolve(alpha.copy(assets = listOf(streamApk)), properties)
        val output = ByteArrayOutputStream()
        val progress = mutableListOf<Int>()
        ManagerPolicy.copyVerified(release, payload.inputStream(), output) { progress.add(it) }
        assertArrayEquals(payload, output.toByteArray())
        assertTrue(progress.any { it in 1..99 })
        assertTrue(progress.zipWithNext().all { (before, after) -> before <= after })
        assertEquals(100, progress.last())
        ManagerPolicy.copyVerified(release, output.toByteArray().inputStream(), null)
    }

    @Test
    fun corruptedTruncatedAndTrailingBytesAreRejectedEvenOnRecheck() {
        val release = ManagerPolicy.resolve(alpha.copy(assets = listOf(streamApk)), properties)
        val corrupt = payload.copyOf().apply { this[65_536] = 1 }
        for (bad in listOf(corrupt, payload.copyOf(payload.size - 1), payload + 0.toByte())) {
            val output = ByteArrayOutputStream()
            assertThrows(IllegalArgumentException::class.java) {
                ManagerPolicy.copyVerified(release, bad.inputStream(), output)
            }
            assertTrue(output.size() <= payload.size)
            assertThrows(IllegalArgumentException::class.java) {
                ManagerPolicy.copyVerified(release, bad.inputStream(), null)
            }
        }
    }
}
