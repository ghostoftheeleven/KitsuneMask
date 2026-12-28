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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Call

/** No upstream Magisk channel, module URL, custom feed, or root installer participates here. */
class ManagerUpdater(private val context: Context) {
    class RateLimit : IOException()
    class NoRelease : IOException()
    data class Cache(val ready: Boolean = false, val saved: SavedDownload? = null)

    private companion object {
        // A cancelled request may still be winding down when a retry starts.
        val storage = Mutex()
    }

    private val activeRequest = AtomicReference<Call?>()

    /** Interrupt a stalled network read immediately when the user pauses. */
    fun cancelRequest() {
        activeRequest.get()?.cancel()
    }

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
    private val downloads get() = context.getSharedPreferences("manager_download", Context.MODE_PRIVATE)

    private fun <T> read(url: String, offset: Long? = null, parse: (Response) -> T): T {
        val asset = offset != null
        var address = url.toHttpUrl()
        repeat(4) {
            val request = Request.Builder().url(address)
                .header("Accept", if (address.host == "api.github.com") "application/vnd.github+json" else "*/*")
                .apply {
                    if (offset != null) {
                        header("Accept-Encoding", "identity")
                        if (offset > 0L) header("Range", "bytes=$offset-")
                    }
                }
                .build()
            val call = http.newCall(request)
            // Release assets can take minutes on a slow mobile link. The read timeout still bounds stalls.
            if (asset) call.timeout().timeout(20, TimeUnit.MINUTES)
            activeRequest.set(call)
            try {
                call.execute().use { response ->
                    if (response.code == 429 || response.code == 403) throw RateLimit()
                    if (response.isRedirect && asset) {
                        val destination = requireNotNull(response.header("Location")?.let(address::resolve))
                        require(destination.isHttps && destination.port == 443 &&
                            destination.username.isEmpty() && destination.password.isEmpty() &&
                            destination.host in setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com"))
                        address = destination
                    } else {
                        if (response.code != 200 && !(asset && (response.code == 206 || response.code == 416))) {
                            throw IOException("GitHub HTTP ${response.code}")
                        }
                        return parse(response)
                    }
                }
            } finally {
                activeRequest.compareAndSet(call, null)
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
        ensureActive()
        ManagerPolicy.resolve(entry, properties)
    }

    /** Storage only: startup should work even with both automatic checks disabled. */
    suspend fun pending(): SavedDownload? = withContext(Dispatchers.IO) {
        storage.withLock {
            val installed = installedCode()
            val last = downloads.getString("pending", null)
            if (last != null && SavedDownload.parse(last, 0) != null) {
                val saved = SavedDownload.parse(last, File(temporary, last).length())
                if (saved != null && saved.code > installed) return@withLock saved
            }
            // Alpha 6 already used the same file names, but did not store a marker.
            temporary.listFiles().orEmpty().filter { it.isFile }.sortedByDescending { it.lastModified() }
                .firstNotNullOfOrNull { file ->
                    SavedDownload.parse(file.name, file.length())?.takeIf { it.code > installed && it.bytes > 0 }
                }
        }
    }

    /** Foreground only. A background metadata check never changes the APK cache. */
    suspend fun cache(release: ManagerRelease) = withContext(Dispatchers.IO) {
        storage.withLock {
            val newer = release.code > installedCode()
            val saved = File(directory, "${release.hash}.apk")
            val pending = ManagerDownload(release, temporary)
            directory.listFiles()?.filter { !newer || it != saved }?.forEach { it.delete() }
            temporary.listFiles()?.filter { (!newer || it != pending.file) && SavedDownload.parse(it.name, 0) != null }
                ?.forEach { it.delete() }
            if (!newer || downloads.getString("pending", null) != pending.file.name) {
                downloads.edit().remove("pending").apply()
            }
            if (!newer) return@withLock Cache()
            if (saved.isFile) {
                verifySaved(release) { ensureActive() }
                return@withLock Cache(ready = true)
            }
            Cache(saved = SavedDownload.parse(pending.file.name, pending.offset)?.takeIf { it.bytes > 0 })
        }
    }

    suspend fun discard(saved: SavedDownload) = withContext(Dispatchers.IO) {
        storage.withLock {
            require(SavedDownload.parse(saved.name, saved.bytes) == saved)
            val file = File(temporary, saved.name)
            if (file.exists() && !file.delete()) throw IOException("Cannot discard pending APK")
            if (downloads.getString("pending", null) == saved.name) downloads.edit().remove("pending").apply()
        }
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

    suspend fun download(release: ManagerRelease, progress: (Long, Boolean) -> Unit) = withContext(Dispatchers.IO) {
        storage.withLock {
            require(release.code > installedCode())
            val folder = directory
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Cannot create update cache")
            if (!temporary.isDirectory && !temporary.mkdirs()) throw IOException("Cannot create download cache")
            val pending = ManagerDownload(release, temporary)
            downloads.edit().putString("pending", pending.file.name).apply()
            try {
                var offset = pending.offset
                val resuming = offset > 0L
                if (offset < release.apk.size) {
                    fun fetch(): Boolean = read(release.apk.url, offset) { response ->
                        ensureActive()
                        if (response.code == 416 && offset > 0) return@read false
                        pending.receive(
                            offset, response.code, response.header("Content-Range"),
                            response.body.contentLength(), response.body.byteStream()
                        ) {
                            ensureActive()
                            progress(pending.offset, resuming && response.code == 200)
                        }
                        true
                    }
                    if (!fetch()) {
                        offset = 0L
                        fetch()
                    }
                }
                pending.verify { ensureActive() }
                verifyIdentity(release, pending.file)
                ensureActive()
                if (!pending.file.renameTo(File(folder, "${release.hash}.apk"))) {
                    throw IOException("Cannot save update")
                }
                downloads.edit().remove("pending").apply()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                // Preserve bytes on transport and storage failures for the next attempt.
                throw e
            } catch (e: Exception) {
                pending.file.delete()
                downloads.edit().remove("pending").apply()
                throw e
            }
        }
    }

    /** Recheck after returning from Android settings, before handing out a read-only URI. */
    suspend fun verifiedApk(release: ManagerRelease) = withContext(Dispatchers.IO) {
        storage.withLock { verifySaved(release) { ensureActive() } }
    }

    private fun verifySaved(release: ManagerRelease, checkActive: () -> Unit): File {
        val file = File(directory, "${release.hash}.apk")
        return try {
            file.inputStream().use { ManagerPolicy.copyVerified(release, it, null) { checkActive() } }
            verifyIdentity(release, file)
            file
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            file.delete()
            throw e
        }
    }
}
