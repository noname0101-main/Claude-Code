package net.nover.android.core.security

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * When the app lock asks for biometrics or the device PIN: at start, and
 * when the app comes back after at least [graceMillis] in the background.
 * Pure state; the UI shows the lock screen while [locked] is true. Call
 * from the main thread.
 */
class AppLockState(
    private val enabled: () -> Boolean,
    private val clock: () -> Long,
    private val graceMillis: Long = GRACE_MILLIS,
) {
    private val _locked = MutableStateFlow(enabled())
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    private var backgroundSince: Long? = null
    private var authenticating = false

    /** The app's screen is no longer visible (Activity.onStop). */
    fun onBackground() {
        // The PIN screen is another activity: leaving for it is not leaving the app.
        if (authenticating) return
        if (backgroundSince == null) backgroundSince = clock()
    }

    /** The app's screen is visible again (Activity.onStart). */
    fun onForeground() {
        val since = backgroundSince ?: return
        backgroundSince = null
        if (enabled() && clock() - since >= graceMillis) _locked.value = true
    }

    /** Biometrics or the device credential are being asked for. */
    fun onAuthenticationStarted() {
        authenticating = true
    }

    /** The prompt closed; [success] unlocks. */
    fun onAuthenticationFinished(success: Boolean) {
        authenticating = false
        backgroundSince = null
        if (success) _locked.value = false
    }

    /** The setting changed: switching it on keeps the app open now; off unlocks. */
    fun onEnabledChanged(on: Boolean) {
        if (!on) _locked.value = false
    }

    companion object {
        /** Away for less than this (e.g. a quick look at another app) does not lock. */
        const val GRACE_MILLIS = 30_000L
    }
}
