package com.topjohnwu.magisk.core.base

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.topjohnwu.magisk.core.Config
import com.topjohnwu.magisk.core.JobService
import com.topjohnwu.magisk.core.R
import com.topjohnwu.magisk.core.di.ServiceLocator
import com.topjohnwu.magisk.core.ktx.toast
import com.topjohnwu.magisk.core.utils.RootUtils
import com.topjohnwu.magisk.view.Notifications
import com.topjohnwu.magisk.view.Shortcuts
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

interface SplashScreenHost : IActivityExtension {
    val splashController: SplashController<*>

    fun onCreateUi(savedInstanceState: Bundle?)
}

class SplashController<T>(private val activity: T)
    where T: ComponentActivity, T: SplashScreenHost {

    companion object {
        private var splashShown = false
    }

    private var shouldCreateUiOnResume = false

    fun preOnCreate() {}

    fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = activity.installSplashScreen()
        splashScreen.setKeepOnScreenCondition { !splashShown }

        if (splashShown) {
            doCreateUi(savedInstanceState)
        } else {
            Shell.getShell(Shell.EXECUTOR) {
                activity.initializeApp()
                activity.runOnUiThread {
                    splashShown = true
                    if (activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                        doCreateUi(savedInstanceState)
                    } else {
                        shouldCreateUiOnResume = true
                    }
                }
            }
        }
    }

    fun onResume() {
        if (shouldCreateUiOnResume) {
            doCreateUi(null)
        } else if (splashShown) {
            activity.lifecycleScope.launch { checkUpdates() }
        }
    }

    private suspend fun checkUpdates() {
        val updates = ServiceLocator.policyDB.updates
        if (!updates.enabled) return
        try {
            updates.reconcile()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            activity.toast(R.string.kitsune_reauth_error, Toast.LENGTH_LONG)
        }
    }

    private fun doCreateUi(savedInstanceState: Bundle?) {
        shouldCreateUiOnResume = false
        activity.onCreateUi(savedInstanceState)
    }

    private fun T.initializeApp() {
        Config.init()
        runBlocking { checkUpdates() }

        Notifications.setup()
        JobService.schedule(this)
        Shortcuts.setupDynamic(this)

        // Pre-fetch network services
        ServiceLocator.networkService

        // Wait for root service
        RootUtils.Connection.await()
    }
}
