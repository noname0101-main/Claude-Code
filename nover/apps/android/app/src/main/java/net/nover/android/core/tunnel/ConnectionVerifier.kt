package net.nover.android.core.tunnel

import net.nover.android.core.api.ConnectionCheck

/** Result of one `GET check_url` through the tunnel. */
sealed interface CheckOutcome {
    /** `nover: true` from the selected server: traffic really leaves through NOVER. */
    data class Verified(val exitIp: String?) : CheckOutcome

    /** The request reached the API from a non-NOVER address: traffic bypasses the tunnel. */
    data object NotNover : CheckOutcome

    /** Traffic leaves through a different NOVER server than the selected one. */
    data class WrongServer(val reportedServerId: String?) : CheckOutcome

    /** The request failed (timeout, HTTP error, unreadable body). */
    data class Failed(val reason: String) : CheckOutcome

    val passed: Boolean get() = this is Verified
}

/** The verification rule of docs/API.md ("Connection verification"). */
object ConnectionVerifier {
    fun evaluate(check: ConnectionCheck, expectedServerId: String): CheckOutcome = when {
        !check.nover -> CheckOutcome.NotNover
        check.serverId != expectedServerId -> CheckOutcome.WrongServer(check.serverId)
        else -> CheckOutcome.Verified(check.ip?.takeIf { it.isNotBlank() })
    }
}
