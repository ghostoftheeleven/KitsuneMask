package com.topjohnwu.magisk.core.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.topjohnwu.magisk.core.KitsuneRelease
import com.topjohnwu.magisk.core.di.ServiceLocator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** No upstream Magisk channel, module URL, custom feed, or root installer participates here. */
class ManagerUpdater(private val context: Context) {
    class RateLimit : IOException()
    class NoRelease : IOException()

    private val http by lazy {
        ServiceLocator.okhttp.newBuilder()
            .cache(null)
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(45, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
    }
    private val adapter by lazy {
        Moshi.Builder().build().adapter<List<RepositoryRelease>>(
            Types.newParameterizedType(List::class.java, RepositoryRelease::class.java)
        )
    }
    private val repo = "${KitsuneRelease.owner}/${KitsuneRelease.repository}"
    private val temporary get() = File(context.cacheDir, "manager-pending")
    private val directory get() = File(context.cacheDir, "manager-updates")

    private fun <T> read(url: String, asset: Boolean = false, parse: (Response) -> T): T {
        var address = url.toHttpUrl()
        repeat(4) {
            val request = Request.Builder().url(address)
                .header("Accept", if (address.host == "api.github.com") "application/vnd.github+json" else "*/*")
                .build()
            val call = http.newCall(request)
            // Release assets can take minutes on a slow mobile link. The read timeout still bounds stalls.
            if (asset) call.timeout().timeout(20, TimeUnit.MINUTES)
            call.execute().use { response ->
                if (response.code == 429 || response.code == 403) throw RateLimit()
                if (response.isRedirect && asset) {
                    val destination = requireNotNull(response.header("Location")?.let(address::resolve))
                    require(destination.isHttps && destination.port == 443 &&
                        destination.username.isEmpty() && destination.password.isEmpty() &&
                        destination.host in setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com"))
                    address = destination
                } else {
                    if (response.code != 200) throw IOException("GitHub HTTP ${response.code}")
                    return parse(response)
                }
            }
        }
        throw IOException("Too many redirects")
    }

    private fun Response.text(limit: Long): String {
        val source = body.source()
        require(!source.request(limit + 1)) { "Metadata too large" }
        return source.readUtf8()
    }

    private fun latest(): RepositoryRelease {
        // GitHub /latest omits prereleases. Ignore other projects' tags and drafts.
        for (page in 1..10) {
            val entries = read("https://api.github.com/repos/$repo/releases?per_page=100&page=$page") {
                requireNotNull(adapter.fromJson(it.text(4L * 1024 * 1024)))
            }
            ManagerPolicy.latest(entries)?.let { return it }
            if (entries.size < 100) break
        }
        throw NoRelease()
    }

    suspend fun check() = withContext(Dispatchers.IO) {
        val entry = latest()
        val properties = read("https://raw.githubusercontent.com/$repo/${entry.tag}/app/gradle.properties") {
            it.text(64L * 1024)
        }
        val release = ManagerPolicy.resolve(entry, properties)
        ensureActive()
        val keep = if (release.code > installedCode()) "${release.hash}.apk" else null
        directory.listFiles()?.filter { it.name != keep }?.forEach { it.delete() }
        // An interrupted process can leave an incomplete, unshared download behind.
        temporary.listFiles()?.forEach { it.delete() }
        release
    }

    @Suppress("DEPRECATION")
    private val signatures get() = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
        else PackageManager.GET_SIGNATURES

    @Suppress("DEPRECATION")
    private fun PackageInfo.signer(): String? {
        val signed = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
        val signer = signed?.singleOrNull() ?: return null
        return ManagerPolicy.hex(MessageDigest.getInstance("SHA-256").digest(signer.toByteArray()))
    }

    private fun installedCode() = PackageInfoCompat.getLongVersionCode(
        context.packageManager.getPackageInfo(context.packageName, 0)
    )

    private fun verifyIdentity(release: ManagerRelease, file: File) {
        val pm = context.packageManager
        require(context.packageName == ManagerPolicy.PACKAGE)
        val local = pm.getPackageInfo(context.packageName, signatures)
        val apk = requireNotNull(pm.getPackageArchiveInfo(file.absolutePath, signatures))
        ManagerPolicy.verifyPackage(release, PackageInfoCompat.getLongVersionCode(local), local.signer(),
            apk.packageName, apk.versionName, PackageInfoCompat.getLongVersionCode(apk), apk.signer())
    }

    suspend fun download(release: ManagerRelease, progress: (Int) -> Unit) = withContext(Dispatchers.IO) {
        require(release.code > installedCode())
        val folder = directory
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Cannot create update cache")
        if (!temporary.isDirectory && !temporary.mkdirs()) throw IOException("Cannot create download cache")
        val temp = File.createTempFile("download-", ".apk", temporary)
        try {
            read(release.apk.url, asset = true) { response ->
                val length = response.body.contentLength()
                require(length == -1L || length == release.apk.size)
                temp.outputStream().buffered().use { out ->
                    ManagerPolicy.copyVerified(release, response.body.byteStream(), out) {
                        ensureActive()
                        progress(it)
                    }
                }
            }
            ensureActive()
            verifyIdentity(release, temp)
            ensureActive()
            if (!temp.renameTo(File(folder, "${release.hash}.apk"))) throw IOException("Cannot save update")
        } finally {
            temp.delete()
        }
    }

    /** Recheck after returning from Android settings, before handing out a read-only URI. */
    suspend fun verifiedApk(release: ManagerRelease) = withContext(Dispatchers.IO) {
        val file = File(directory, "${release.hash}.apk")
        try {
            file.inputStream().use { ManagerPolicy.copyVerified(release, it, null) { ensureActive() } }
            verifyIdentity(release, file)
            file
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }
}
