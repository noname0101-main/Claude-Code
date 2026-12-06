package net.nover.android.vpn

import net.nover.android.AppContainer
import net.nover.android.PreferredServer
import net.nover.android.core.tunnel.VpnError

/** Connect / disconnect without the app on screen: the Quick Settings tile and the widget. */
object QuickToggle {
    sealed interface Outcome {
        /** Done here; the state flow shows the rest. */
        data object Done : Outcome

        /** Needs the app: VPN consent, sign-in, or Android refused a background start. */
        data class OpenApp(val connect: Boolean) : Outcome
    }

    /**
     * Disconnects a running tunnel, else connects to the selected (or
     * recommended) server. With [showErrors] a problem is published as the
     * VPN state (the widget shows it); without, the caller opens the app.
     */
    suspend fun toggle(c: AppContainer, showErrors: Boolean): Outcome {
        if (c.vpn.state.value.isBusy) {
            c.vpn.disconnect()
            return Outcome.Done
        }
        if (c.vpn.consentIntent() != null) {
            if (showErrors) c.vpn.showError(VpnError.PermissionDenied)
            return Outcome.OpenApp(connect = true)
        }
        return when (val p = c.preferredServer()) {
            is PreferredServer.Found -> if (c.vpn.connect(p.server, reportRefusal = showErrors)) {
                Outcome.Done
            } else {
                Outcome.OpenApp(connect = true)
            }
            is PreferredServer.Unavailable -> {
                if (showErrors) c.vpn.showError(p.error)
                Outcome.OpenApp(connect = false)
            }
        }
    }
}
