package net.nover.android.ui.navigation

import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateListOf
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner

sealed interface Route {
    // Signed out
    data object Login : Route
    data object Register : Route
    data object ResetRequest : Route
    data class ResetConfirm(val email: String) : Route

    // No API configured (development build)
    data object NotConfigured : Route

    // Signed in
    data object Dashboard : Route
    data object Servers : Route
    data object Settings : Route
    data object Dns : Route
    data object AlwaysOn : Route
    data object Account : Route
    data object Devices : Route
    data object Sessions : Route
    data object ChangePassword : Route
    data object DeleteAccount : Route
    data object VerifyEmail : Route
    data object SecurityCheck : Route
    data object SplitTunnel : Route
    data object History : Route
    data object Help : Route

    // Debug builds only
    data object Developer : Route
}

/** One screen on the back stack, with its own ViewModels. */
class BackStackEntry(val route: Route, val key: String) : ViewModelStoreOwner {
    override val viewModelStore = ViewModelStore()
}

/** A minimal back stack for the single-activity Compose app. */
@Stable
class Navigator(root: Route) {
    private var counter = 0
    val entries = mutableStateListOf(entry(root))

    val current: BackStackEntry get() = entries.last()
    val canGoBack: Boolean get() = entries.size > 1

    /** Called with the key of every entry that left the stack (to drop its saved UI state). */
    var onRemoved: (String) -> Unit = {}

    fun push(route: Route) {
        entries.add(entry(route))
    }

    fun pop(): Boolean {
        if (!canGoBack) return false
        dispose(entries.removeAt(entries.lastIndex))
        return true
    }

    /** Pops back to the root and replaces it when [root] differs. */
    fun resetTo(root: Route) {
        if (entries.size == 1 && entries[0].route == root) return
        val old = entries.toList()
        entries.clear()
        entries.add(entry(root))
        old.forEach(::dispose)
    }

    private fun entry(route: Route) = BackStackEntry(route, "e${counter++}")

    private fun dispose(e: BackStackEntry) {
        e.viewModelStore.clear()
        onRemoved(e.key)
    }
}
