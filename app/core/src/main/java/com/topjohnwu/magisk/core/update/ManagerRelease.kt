package com.topjohnwu.magisk.core.update

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import com.topjohnwu.magisk.core.KitsuneRelease
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Properties

@JsonClass(generateAdapter = true)
data class ReleaseFile(
    val name: String,
    @param:Json(name = "browser_download_url") val url: String,
    val size: Long,
    val state: String,
    val digest: String? = null,
)

@JsonClass(generateAdapter = true)
data class RepositoryRelease(
    @param:Json(name = "tag_name") val tag: String,
    val draft: Boolean,
    @param:Json(name = "published_at") val published: String?,
    val assets: List<ReleaseFile>,
    val body: String? = null,
)

data class ManagerRelease(val tag: String, val apk: ReleaseFile, val code: Int, val notes: String = "") {
    val version get() = tag.removePrefix("v")
    val page get() = "${KitsuneRelease.releases}/tag/$tag"
    val hash get() = requireNotNull(apk.digest).removePrefix("sha256:")
}

/** Use the checked-in Gradle revision, independent of the display suffix (alpha, beta, etc.). */
object ManagerPolicy {
    const val PACKAGE = "dev.kitsunemask.manager"
    const val CERTIFICATE = "2f585dabbf4a2f5e7b61a6b6c60b03a9d2d4d65c97b223a5fdc177ea5906917f"
    private val tagPattern = Regex("""v(\d{1,4}(?:\.\d{1,4}){1,2})-kitsune(?:\.([a-z0-9]{1,16}(?:\.[a-z0-9]{1,16}){0,3}))?""")
    private val sha = Regex("sha256:[0-9a-f]{64}")

    fun latest(releases: List<RepositoryRelease>) = releases
        .filter { !it.draft && it.published != null && tagPattern.matches(it.tag) }
        .maxByOrNull { it.published.orEmpty() }

    fun resolve(release: RepositoryRelease, properties: String): ManagerRelease {
        require(!release.draft && release.published != null)
        val (base, suffix) = requireNotNull(tagPattern.matchEntire(release.tag)).destructured
        val file = "Kitsune-Mask-" + base + (if (suffix.isBlank()) "" else "-$suffix") + ".apk"
        val apk = requireNotNull(release.assets.singleOrNull { it.name == file })
        require(apk.url == "${KitsuneRelease.releases}/download/${release.tag}/$file")
        require(apk.state == "uploaded" && apk.size in 1..128L * 1024 * 1024)
        require(sha.matches(apk.digest.orEmpty()))
        val config = Properties().apply { load(properties.reader()) }
        require(config.getProperty("magisk.applicationId") == PACKAGE)
        val core = requireNotNull(config.getProperty("magisk.versionCode")?.toIntOrNull())
        val revision = requireNotNull(config.getProperty("magisk.kitsuneRevision")?.toIntOrNull())
        require(core in 1..20_999_999 && revision in 1..99)
        return ManagerRelease(release.tag, apk, core * 100 + revision, release.body.orEmpty().trim())
    }

    fun verifyPackage(release: ManagerRelease, installedCode: Long, installedSigner: String?,
                      name: String, version: String?, code: Long, signer: String?) {
        require(name == PACKAGE && version == release.version)
        require(code == release.code.toLong() && code > installedCode)
        require(signer == CERTIFICATE && signer == installedSigner)
    }

    fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    fun copyVerified(release: ManagerRelease, input: InputStream, output: OutputStream?,
                     progress: (Int) -> Unit = {}) {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        var copied = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            copied += count
            require(copied <= release.apk.size)
            digest.update(buffer, 0, count)
            output?.write(buffer, 0, count)
            progress((100 * copied / release.apk.size).toInt())
        }
        require(copied == release.apk.size && hex(digest.digest()) == release.hash)
    }
}
