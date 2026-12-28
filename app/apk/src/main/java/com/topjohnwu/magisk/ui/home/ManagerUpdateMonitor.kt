package com.topjohnwu.magisk.ui.home

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.edit
import androidx.core.content.getSystemService
import com.topjohnwu.magisk.core.AppContext
import com.topjohnwu.magisk.core.BuildConfig
import com.topjohnwu.magisk.core.Config
import com.topjohnwu.magisk.core.Const
import com.topjohnwu.magisk.core.R
import com.topjohnwu.magisk.core.base.BaseJobService
import com.topjohnwu.magisk.core.update.ManagerRelease
import com.topjohnwu.magisk.core.update.ManagerUpdater
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import dev.kitsunemask.bridge.service.ServiceMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private const val CHANNEL = "kitsune_manager_releases"
private const val JOB_ID = 0x4D55
private const val NOTICE_ID = 0x4D56
private const val ENABLED = "background"
private const val HISTORY = "installs"
private const val CHECKED_AT = "checkedAt"
private const val LAST_STATUS = "status"
private const val NOTIFIED_CODE = "notifiedCode"
private const val PENDING = "pending"

private fun Context.updatePrefs() = getSharedPreferences("manager_releases", Context.MODE_PRIVATE)

internal data class ManagerInstall(val version: String, val code: Int, val installedAt: Long)

internal object InstallHistory {
    private const val LIMIT = 24

    fun read(data: String): List<ManagerInstall> = data.lineSequence().mapNotNull { row ->
        val fields = row.split('|', limit = 3)
        val code = fields.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
        val time = fields.getOrNull(1)?.toLongOrNull() ?: return@mapNotNull null
        val version = fields.getOrNull(2)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        if (code <= 0 || time <= 0L) null else ManagerInstall(version, code, time)
    }.take(LIMIT).toList()

    fun record(data: String, current: ManagerInstall): String {
        val entries = read(data)
        // A download or an installer intent is not evidence of installation.
        if (entries.firstOrNull() == current) return data
        return (listOf(current) + entries).take(LIMIT).joinToString("\n") {
            "${it.code}|${it.installedAt}|${it.version.replace('\n', ' ')}"
        }
    }

    fun shouldNotify(code: Int, installed: Int, lastNotice: Int): Boolean =
        code > installed && code != lastNotice
}

internal fun updateDiagnostics(context: Context): Map<String, String> {
    val prefs = context.updatePrefs()
    val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    fun stamp(value: Long) = if (value > 0) format.format(Date(value)) else "unknown"
    val last = ManagerUpdateMonitor.history(context).firstOrNull()
    return mapOf(
        "manager.lastCheck" to (prefs.getString(LAST_STATUS, null) ?: "unknown"),
        "manager.lastCheckAt" to stamp(prefs.getLong(CHECKED_AT, 0L)),
        "manager.installedAt" to stamp(last?.installedAt ?: 0L),
        "manager.backgroundChecks" to if (prefs.getBoolean(ENABLED, false)) "on" else "off",
    )
}

/** Independent of the upstream Magisk update feed and of the startup switch. */
internal object ManagerUpdateMonitor {
    private val startup = MutableStateFlow(false)
    val atStartup = startup.asStateFlow()

    fun refreshSettings() {
        startup.value = Config.managerUpdates
    }

    fun setStartup(value: Boolean) {
        Config.managerUpdates = value
        refreshSettings()
    }

    fun history(context: Context) = InstallHistory.read(context.updatePrefs().getString(HISTORY, "").orEmpty())

    // Only a confirmed server can supply a mode. Never reconstruct this from an access decision.
    fun observedMode(context: Context, mode: ServiceMode?, serverVersion: Int) {
        context.updatePrefs().edit {
            putString("lastServiceMode", mode?.name)
            if (serverVersion == BuildConfig.MANAGER_VERSION_CODE || mode == null) remove("serviceUpdate")
        }
    }

    fun showServiceUpdate(context: Context) = context.updatePrefs().getBoolean("serviceUpdate", false)

    fun previousMode(context: Context): ServiceMode? {
        val saved = context.updatePrefs().getString("lastServiceMode", null)
        return ServiceMode.entries.firstOrNull { it.name == saved }
    }

    fun dismissServiceUpdate(context: Context) = context.updatePrefs().edit { remove("serviceUpdate") }

    fun enabled(context: Context) = context.updatePrefs().getBoolean(ENABLED, false)

    fun allowed(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        val manager = context.getSystemService<NotificationManager>() ?: return false
        return manager.areNotificationsEnabled() && (Build.VERSION.SDK_INT < 26 ||
            manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE)
    }

    fun start(context: Context) {
        refreshSettings()
        val prefs = context.updatePrefs()
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val current = ManagerInstall(BuildConfig.APP_VERSION_NAME, BuildConfig.MANAGER_VERSION_CODE, info.lastUpdateTime)
        val old = prefs.getString(HISTORY, "").orEmpty()
        val updated = InstallHistory.record(old, current)
        if (old != updated) {
            prefs.edit {
                putString(HISTORY, updated)
                if (InstallHistory.read(old).firstOrNull()?.code?.let { it < current.code } == true) {
                    putBoolean("serviceUpdate", true)
                }
                remove(LAST_STATUS)
                remove(CHECKED_AT)
                remove(PENDING)
            }
            context.getSystemService<NotificationManager>()?.cancel(NOTICE_ID)
        }
        if (enabled(context)) schedule(context)
    }

    private fun schedule(context: Context): Boolean = runCatching {
        val scheduler = context.getSystemService<JobScheduler>() ?: return false
        if (scheduler.getPendingJob(JOB_ID) != null) return true
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, ManagerUpdateJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(TimeUnit.HOURS.toMillis(12))
            .setPersisted(true)
            .build()
        scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS
    }.getOrDefault(false)

    fun setEnabled(context: Context, value: Boolean): Boolean {
        if (value && (!allowed(context) || !schedule(context))) return false
        context.updatePrefs().edit {
            putBoolean(ENABLED, value)
            if (!value) {
                remove(NOTIFIED_CODE)
                remove(PENDING)
            }
        }
        if (!value) {
            context.getSystemService<JobScheduler>()?.cancel(JOB_ID)
            context.getSystemService<NotificationManager>()?.cancel(NOTICE_ID)
        }
        return true
    }

    fun pending(context: Context) = enabled(context) && context.updatePrefs().getBoolean(PENDING, false)

    private fun status(context: Context, value: String) {
        context.updatePrefs().edit {
            putString(LAST_STATUS, value)
            putLong(CHECKED_AT, System.currentTimeMillis())
        }
    }

    fun failed(context: Context, error: Exception) {
        status(context, when (error) {
            is ManagerUpdater.RateLimit -> "limited"
            is ManagerUpdater.NoRelease -> "invalid"
            is IOException -> "network"
            else -> "invalid"
        })
    }

    fun checked(context: Context, release: ManagerRelease, background: Boolean = false) {
        val installed = BuildConfig.MANAGER_VERSION_CODE
        status(context, when {
            release.code > installed -> "available"
            release.code < installed -> "ahead"
            else -> "current"
        })
        val prefs = context.updatePrefs()
        if (!background || release.code <= installed) {
            prefs.edit { remove(PENDING) }
            context.getSystemService<NotificationManager>()?.cancel(NOTICE_ID)
            return
        }
        if (!enabled(context) || !allowed(context) ||
            !InstallHistory.shouldNotify(release.code, installed, prefs.getInt(NOTIFIED_CODE, 0))
        ) return
        val manager = context.getSystemService<NotificationManager>() ?: return
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.putExtra(Const.Key.OPEN_SECTION, Const.Nav.HOME)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP) ?: return
        val tap = PendingIntent.getActivity(
            context, NOTICE_ID, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel(
                CHANNEL, context.getString(R.string.km6_update_alerts), NotificationManager.IMPORTANCE_DEFAULT
            ))
            Notification.Builder(context, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(context)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        manager.notify(NOTICE_ID, builder
            .setContentTitle(context.getString(R.string.km6_update_notice, release.version))
            .setContentText(context.getString(R.string.km6_update_notice_summary))
            .setSmallIcon(R.drawable.ic_magisk_outline)
            .setContentIntent(tap)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build())
        prefs.edit {
            putInt(NOTIFIED_CODE, release.code)
            putBoolean(PENDING, true)
        }
    }
}

class ManagerUpdateJob : BaseJobService() {
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var current: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (!ManagerUpdateMonitor.enabled(this) || !ManagerUpdateMonitor.allowed(this)) return false
        current = scope.launch {
            try {
                // Metadata only. Neither the APK nor the installation UI is opened here.
                val release = ManagerUpdater(AppContext).check()
                ManagerUpdateMonitor.checked(this@ManagerUpdateJob, release, background = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ManagerUpdateMonitor.failed(this@ManagerUpdateJob, e)
            } finally {
                if (isActive) jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        current?.cancel()
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
