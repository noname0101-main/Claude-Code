package net.nover.android.ui.lock

import android.app.Activity
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

/** Biometrics or the device PIN/pattern/password, whichever the user set up. */
fun Context.deviceSecure(): Boolean =
    getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

/** Outcome of one prompt. */
enum class AuthResult { Success, Cancelled, Unavailable }

/**
 * Remembers a function that asks for biometrics or the device credential
 * and reports the result on the main thread. Uses the platform prompt
 * (no extra library): BiometricPrompt with the device credential as
 * fallback on Android 10+, the system's confirm-credential screen before.
 */
@Composable
fun rememberDeviceAuthenticator(
    title: String,
    subtitle: String,
    onStarted: () -> Unit = {},
    onResult: (AuthResult) -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val report by rememberUpdatedState(onResult)
    val started by rememberUpdatedState(onStarted)
    val legacy = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        report(if (result.resultCode == Activity.RESULT_OK) AuthResult.Success else AuthResult.Cancelled)
    }
    return remember(context, title, subtitle) {
        {
            if (!context.deviceSecure()) {
                report(AuthResult.Unavailable)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                started()
                promptQ(context, title, subtitle) { report(it) }
            } else {
                val keyguard = context.getSystemService(KeyguardManager::class.java)
                @Suppress("DEPRECATION")
                val intent = keyguard?.createConfirmDeviceCredentialIntent(title, subtitle)
                if (intent == null) {
                    report(AuthResult.Unavailable)
                } else {
                    started()
                    try {
                        legacy.launch(intent)
                    } catch (_: ActivityNotFoundException) {
                        report(AuthResult.Unavailable)
                    }
                }
            }
        }
    }
}

@androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
private fun promptQ(context: Context, title: String, subtitle: String, done: (AuthResult) -> Unit) {
    val builder = BiometricPrompt.Builder(context).setTitle(title).setSubtitle(subtitle)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        builder.setAllowedAuthenticators(
            BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
        )
    } else {
        @Suppress("DEPRECATION")
        builder.setDeviceCredentialAllowed(true)
    }
    val prompt = builder.build()
    val callback = object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) = done(AuthResult.Success)

        override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) = done(
            when (errorCode) {
                BiometricPrompt.BIOMETRIC_ERROR_HW_NOT_PRESENT,
                BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE,
                BiometricPrompt.BIOMETRIC_ERROR_NO_DEVICE_CREDENTIAL,
                -> AuthResult.Unavailable
                else -> AuthResult.Cancelled
            },
        )
        // onAuthenticationFailed (one wrong finger) keeps the prompt open.
    }
    try {
        prompt.authenticate(CancellationSignal(), ContextCompat.getMainExecutor(context), callback)
    } catch (_: RuntimeException) {
        done(AuthResult.Unavailable)
    }
}
