package com.topjohnwu.magisk.ui.home

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import androidx.lifecycle.compose.dropUnlessResumed
import com.topjohnwu.magisk.core.R

// AOSP supports highlighting a preference. Some OEMs ignore the extra or disable
// the developer activity until Developer options have been enabled.
private fun Context.openDeveloperOptions(): Boolean {
    val key = ":settings:fragment_args_key"
    val wifi = "toggle_adb_wireless"
    val options = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
        .putExtra(key, wifi)
        .putExtra(":settings:show_fragment_args", Bundle().apply { putString(key, wifi) })
    return runCatching { startActivity(options) }.isSuccess ||
        runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }.isSuccess
}

@RequiresApi(30)
@Composable
internal fun WirelessStartButton(enabled: Boolean, onStart: () -> Unit) {
    val context = LocalContext.current
    var error by remember { mutableIntStateOf(0) }

    fun launch() {
        error = when {
            !context.pairNotificationsEnabled() -> R.string.km_wifi_notifications
            Build.VERSION.SDK_INT >= 37 &&
                context.checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED ->
                R.string.km_wifi_permission
            else -> try {
                onStart()
                ShizukuWirelessPair.start(context)
                if (context.openDeveloperOptions()) 0 else {
                    ShizukuWirelessPair.cancel(context)
                    R.string.km_wifi_search_failed
                }
            } catch (_: RuntimeException) {
                R.string.km_wifi_search_failed
            }
        }
    }

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        launch()
    }
    Button(
        enabled = enabled,
        onClick = dropUnlessResumed {
            val missing = buildList {
                if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                if (Build.VERSION.SDK_INT >= 37) add(Manifest.permission.ACCESS_LOCAL_NETWORK)
            }.filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (missing.isEmpty()) launch() else permissions.launch(missing.toTypedArray())
        },
    ) { Text(stringResource(R.string.km_wifi_start)) }
    if (error != 0) {
        Text(stringResource(error), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        if (error == R.string.km_wifi_notifications || error == R.string.km_wifi_permission) {
            TextButton(onClick = dropUnlessResumed {
                val settings = if (error == R.string.km_wifi_notifications) {
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                } else {
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
                }
                runCatching { context.startActivity(settings) }
            }) { Text(stringResource(R.string.kitsune_app_details)) }
        }
    }
}
