package com.topjohnwu.magisk.ui.component

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.widget.Toast
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.ActivityResultRegistry
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.topjohnwu.magisk.core.Config
import com.topjohnwu.magisk.core.Info
import com.topjohnwu.magisk.core.R as CoreR
import com.topjohnwu.magisk.core.model.SuAuthMode
import com.topjohnwu.magisk.core.utils.RequestAuthentication
import java.util.UUID

internal fun hasStrongBiometrics(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && runCatching {
        context.getSystemService(BiometricManager::class.java)
            ?.canAuthenticate(BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
    }.getOrDefault(false)

@Composable
fun rememberBiometricAuth(): BiometricAuth {
    val context = LocalContext.current
    val registry = checkNotNull(LocalActivityResultRegistryOwner.current).activityResultRegistry
    val prompts = remember(context, registry) { AuthPrompts(context, registry) }
    val auth = remember(prompts) { BiometricAuth({ Config.suAuthMode }, prompts::show) }
    DisposableEffect(auth) {
        onDispose {
            auth.cancel()
            prompts.cancel()
        }
    }
    return auth
}

private class AuthPrompts(
    private val context: Context,
    private val registry: ActivityResultRegistry
) {
    private var credential: ActivityResultLauncher<Unit>? = null
    private var biometric: CancellationSignal? = null

    fun cancel() {
        credential?.unregister()
        credential = null
        biometric?.cancel()
        biometric = null
    }

    fun show(mode: SuAuthMode, result: (Boolean) -> Unit) {
        try {
            if (mode == SuAuthMode.UNAVAILABLE) {
                Toast.makeText(context, CoreR.string.kitsune_auth_unreadable, Toast.LENGTH_LONG).show()
            } else if (!Info.isDeviceSecure) {
                Toast.makeText(context, CoreR.string.settings_su_auth_insecure, Toast.LENGTH_LONG).show()
            } else if (mode == SuAuthMode.SYSTEM) {
                // A credential result from a destroyed screen must never authorize a later action.
                lateinit var launcher: ActivityResultLauncher<Unit>
                launcher = registry.register(UUID.randomUUID().toString(), RequestAuthentication()) {
                    launcher.unregister()
                    if (credential === launcher) {
                        credential = null
                        result(it && Info.isDeviceSecure)
                    }
                }
                credential = launcher
                launcher.launch(Unit)
                return
            } else if (mode == SuAuthMode.BIOMETRIC &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasStrongBiometrics(context)
            ) {
                showBiometric(result)
                return
            } else {
                Toast.makeText(context, CoreR.string.kitsune_auth_unavailable, Toast.LENGTH_LONG).show()
            }
        } catch (_: RuntimeException) {
            cancel()
            Toast.makeText(context, CoreR.string.kitsune_auth_failed, Toast.LENGTH_LONG).show()
        }
        result(false)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun showBiometric(result: (Boolean) -> Unit) {
        val signal = CancellationSignal()
        biometric = signal
        fun finish(success: Boolean) {
            if (biometric !== signal) return
            biometric = null
            result(success && Info.isDeviceSecure)
        }
        val executor = context.mainExecutor
        BiometricPrompt.Builder(context)
            .setTitle(context.getString(CoreR.string.kitsune_auth_prompt))
            .setAllowedAuthenticators(BIOMETRIC_STRONG)
            .setConfirmationRequired(true)
            .setNegativeButton(context.getString(android.R.string.cancel), executor) { _, _ ->
                finish(false)
            }
            .build()
            .authenticate(signal, executor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) =
                    finish(false)

                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) =
                    finish(result.authenticationType == BiometricPrompt.AUTHENTICATION_RESULT_TYPE_BIOMETRIC)
            })
    }
}
