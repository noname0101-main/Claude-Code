package net.nover.android.core.tunnel

import net.nover.android.core.api.ApiException
import net.nover.android.core.api.CheckRequestException
import net.nover.android.core.api.CheckStage
import net.nover.android.core.api.ConnectionCheck

/** Result of one `GET check_url` through the tunnel. */
sealed interface CheckOutcome {
    /** `nover: true` from the selected server: traffic really leaves through NOVER. */
    data class Verified(val exitIp: String?) : CheckOutcome

    /** The request reached the API from [ip], a non-NOVER address: traffic bypasses the tunnel. */
    data class NotNover(val ip: String?) : CheckOutcome

    /** Traffic leaves through a different NOVER server than the selected one. */
    data class WrongServer(val reportedServerId: String?) : CheckOutcome

    /** The request failed (no answer, HTTP error, unreadable body). */
    data class Failed(val reason: CheckFailure) : CheckOutcome

    val passed: Boolean get() = this is Verified

    /** Why this outcome is not a pass, for the error shown to the user; null when it passed. */
    val failure: CheckFailure?
        get() = when (this) {
            is Verified -> null
            is NotNover -> CheckFailure.NotNover(ip)
            is WrongServer -> CheckFailure.WrongServer
            is Failed -> reason
        }
}

/** Why the connection check did not pass. Shown with VpnError.VerificationFailed. */
sealed interface CheckFailure {
    /** No HTTP answer; the request stopped at [stage] (where traffic through the tunnel stops). */
    data class NoAnswer(val stage: CheckStage) : CheckFailure

    /** The API answered with HTTP [status]. */
    data class Http(val status: Int) : CheckFailure

    /** The API saw the request come from [ip], which is not a NOVER server. */
    data class NotNover(val ip: String?) : CheckFailure

    /** The traffic left through another NOVER server than the selected one. */
    data object WrongServer : CheckFailure

    /** Anything else; [kind] is the exception's class name (no message, no secrets). */
    data class Other(val kind: String) : CheckFailure
}

/** The verification rule of docs/API.md ("Connection verification"). */
object ConnectionVerifier {
    fun evaluate(check: ConnectionCheck, expectedServerId: String): CheckOutcome = when {
        !check.nover -> CheckOutcome.NotNover(check.ip?.takeIf { it.isNotBlank() })
        check.serverId != expectedServerId -> CheckOutcome.WrongServer(check.serverId)
        else -> CheckOutcome.Verified(check.ip?.takeIf { it.isNotBlank() })
    }

    /** Classifies an exception from the check request. */
    fun failure(e: Exception): CheckFailure = when (e) {
        is CheckRequestException -> CheckFailure.NoAnswer(e.stage)
        is ApiException -> CheckFailure.Http(e.status)
        else -> CheckFailure.Other(e.javaClass.simpleName)
    }
}
