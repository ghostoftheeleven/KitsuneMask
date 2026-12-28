package com.topjohnwu.magisk.ui.module

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.core.net.toFile
import androidx.core.net.toUri
import com.topjohnwu.magisk.core.Info
import com.topjohnwu.magisk.core.model.module.LocalModule
import com.topjohnwu.magisk.core.utils.MediaStoreUtils.displayName
import com.topjohnwu.magisk.ui.home.ModuleZipCheck
import com.topjohnwu.superuser.nio.ExtendedFile
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlin.coroutines.coroutineContext

internal data class ModuleInspection(
    val archive: ModuleArchive,
    val name: String = "",
    val size: Long = 0L,
    val canInstall: Boolean = false,
    val installed: String? = null,
    val change: ModuleChange = ModuleChange.NEW,
    val conflicts: List<String> = emptyList(),
    val incomplete: Boolean = false,
    val inventoryError: Boolean = false,
)

internal data class ApprovedModule(
    val file: File,
    val event: ModuleEvent,
)

// The installer consumes a one-use handle to the same private copy shown in the preview.
// Losing the process loses approval, even when Android restores the navigation stack.
internal class ModuleInspectionSession {
    private var staged: File? = null

    companion object {
        private val approvals = ConcurrentHashMap<Uri, ApprovedModule>()

        fun take(uri: Uri): ApprovedModule? = approvals.remove(uri)
    }

    suspend fun inspect(context: Context, uri: Uri): ModuleInspection {
        val preview = runInterruptible(Dispatchers.IO) {
            val file = copyArchive(context, uri)
                ?: return@runInterruptible ModuleInspection(ModuleArchive(ModuleZipCheck.TooLarge))
            val name = runCatching { uri.displayName.label() }.getOrNull()
                ?.takeUnless { it.isBlank() || it.contains('/') } ?: "module.zip"
            val archive = ModuleArchive.inspect(file) { path ->
                try {
                    OsConstants.S_ISDIR(Os.lstat(path).st_mode)
                } catch (_: ErrnoException) {
                    false
                }
            }
            ModuleInspection(archive, name, file.length())
        }
        val manifest = preview.archive.manifest ?: return preview
        val installed = when (val inventory = LocalModule.inventory()) {
            LocalModule.Inventory.Unavailable -> return preview
            LocalModule.Inventory.Failed -> return preview.copy(inventoryError = true)
            is LocalModule.Inventory.Read -> inventory.modules
        }
        val current = installed.firstOrNull { it.base.name == manifest.id }
        if (current != null && (!current.metadataRead || current.id != manifest.id)) {
            return preview.copy(inventoryError = true, conflicts = listOf(current.name.label()))
        }
        val scanner = ModuleConflicts(preview.archive.targets)
        val warnings = mutableListOf<String>()
        for (module in installed) {
            coroutineContext.ensureActive()
            if (module === current || module.remove) continue
            val sameId = module.id == manifest.id
            if (sameId || (module.enable && scanner.matches(module.base))) {
                warnings += module.name.label()
            }
        }
        return preview.copy(
            canInstall = true,
            installed = current?.let { versionLabel(it.version, it.versionCode) },
            change = ModuleChange.compare(current?.versionCode, manifest.code),
            conflicts = warnings,
            incomplete = scanner.incomplete,
        )
    }

    private fun copyArchive(context: Context, uri: Uri): File? {
        when (uri.scheme) {
            ContentResolver.SCHEME_FILE -> {
                // Legacy downloads only. Never read private files from a file:// intent.
                val source = uri.toFile().canonicalFile
                val external = Environment.getExternalStorageDirectory().canonicalPath
                if (!source.path.startsWith(external + File.separator) || !source.isFile) throw IOException()
            }
            ContentResolver.SCHEME_CONTENT -> Unit
            else -> throw IOException()
        }
        val dir = File(context.cacheDir, "module-previews")
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException()
        val expired = System.currentTimeMillis() - 86_400_000
        dir.listFiles()?.filter { it.lastModified() < expired }?.forEach { it.delete() }
        val file = File.createTempFile("checked-", ".zip", dir)
        staged = file
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException()
        val complete = input.use { stream -> file.outputStream().use { ModuleArchive.copy(stream, it) } }
        if (!complete) return null
        if (!file.setReadOnly()) throw IOException()
        return file
    }

    fun approve(report: ModuleInspection): Uri? {
        if (!report.canInstall || !Info.env.isActive) return null
        val file = staged ?: return null
        val manifest = report.archive.manifest ?: return null
        val action = if (report.installed == null) ModuleOperation.INSTALL else ModuleOperation.UPDATE
        val version = report.installed?.let { "$it → ${manifest.displayVersion}" } ?: manifest.displayVersion
        val event = ModuleEvent(action, false, manifest.name, version,
            target = ModuleTarget(manifest.id, manifest.id, manifest.version, manifest.code ?: -1))
        val uri = file.toUri()
        approvals[uri] = ApprovedModule(file, event)
        staged = null
        return uri
    }

    fun discard() {
        staged?.delete()
        staged = null
    }
}

// Best effort: inspect only matching overlay paths, never execute scripts or follow links.
// A shared work budget limits binder calls even if a module contains many files.
internal class ModuleConflicts(targets: Set<String>) {
    private val paths = mutableMapOf<String, MutableSet<String>>()
    private var remaining = 2048
    var incomplete = false
        private set

    init {
        for (target in targets) {
            if (target.length > 512 || target.count { it == '/' } > 18) {
                incomplete = true
                continue
            }
            index("root/$target")
            if (target.startsWith("system/")) index(target)
            if (target.substringBefore('/') in setOf("vendor", "product", "system_ext")) index("system/$target")
        }
    }

    private fun index(path: String) {
        var parent = ""
        for (segment in path.split('/')) {
            if (paths.size >= 8192) {
                incomplete = true
                return
            }
            paths.getOrPut(parent) { linkedSetOf() }.add(segment)
            parent = if (parent.isEmpty()) segment else "$parent/$segment"
        }
    }

    // A regular File is useful for checking a local snapshot, ExtendedFile for installed modules.
    private fun linked(file: File) =
        if (file is ExtendedFile) file.isSymlink else file.canonicalPath != file.absolutePath

    private fun search(parent: File, prefix: String): Boolean {
        val candidates = paths[prefix] ?: return false
        if (remaining-- <= 0) {
            incomplete = true
            return false
        }
        val children = parent.listFiles() ?: run {
            incomplete = true
            return false
        }
        for (child in children) {
            if (child.name !in candidates) continue
            val path = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
            if (path !in paths) return true
            if (linked(child) || !child.isDirectory) return true
            if (search(child, path)) return true
        }
        return false
    }

    fun matches(base: File): Boolean {
        if (paths.isEmpty()) return false
        if (remaining <= 0 || linked(base)) {
            incomplete = true
            return false
        }
        val skip = if (base is ExtendedFile) base.getChildFile("skip_mount") else File(base, "skip_mount")
        if (skip.exists()) return false
        return search(base, "")
    }
}
