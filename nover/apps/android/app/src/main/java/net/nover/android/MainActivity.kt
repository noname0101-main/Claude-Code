package net.nover.android

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.nover.android.ui.AppRoot
import net.nover.android.ui.theme.NoverTheme

/** The single activity; everything else is Compose (ui/AppRoot). */
class MainActivity : ComponentActivity() {
    private lateinit var container: AppContainer

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        container = (application as NoverApplication).container
        applyWindowProtection(container.prefs.secureScreen.value, container.prefs.appLock.value)
        if (savedInstanceState == null) handleIntent(intent)
        setContent {
            val secure by container.prefs.secureScreen.collectAsStateWithLifecycle()
            val locked by container.prefs.appLock.collectAsStateWithLifecycle()
            LaunchedEffect(secure, locked) { applyWindowProtection(secure, locked) }
            NoverTheme {
                AppRoot(container)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        container.lock.onForeground()
    }

    override fun onStop() {
        super.onStop()
        container.lock.onBackground()
    }

    /** The tile or widget asked to connect (VPN consent or sign-in needs the app). */
    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_CONNECT, false) == true) {
            intent.removeExtra(EXTRA_CONNECT)
            container.requestConnect()
        }
    }

    /**
     * "Hide content": no screenshots or screen recording, and a blank
     * preview in recent apps. With the app lock on, the recent-apps preview
     * is hidden as well (Android 13+), so the lock is not bypassed by it.
     */
    private fun applyWindowProtection(secure: Boolean, appLock: Boolean) {
        if (secure) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setRecentsScreenshotEnabled(!(secure || appLock))
    }

    companion object {
        private const val EXTRA_CONNECT = "net.nover.android.extra.CONNECT"

        /** Opens the app; with [connect], it connects as if Connect was tapped. */
        fun intent(context: Context, connect: Boolean): Intent =
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_CONNECT, connect)
    }
}
