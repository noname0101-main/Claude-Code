package net.nover.android.core.tunnel

import kotlinx.serialization.Serializable
import net.nover.android.core.api.Server

/** The six connection states every NOVER client shows. */
enum class VpnPhase { Disconnected, Connecting, Connected, Reconnecting, Disconnecting, Error }

/** The server a connection is for, as shown to the user. */
@Serializable
data class ServerRef(
    val id: String,
    val countryCode: String = "",
    val country: String = "",
    val city: String = "",
) {
    companion object {
        fun of(server: Server) = ServerRef(server.id, server.countryCode, server.country, server.city)
    }
}

/** Why a connection attempt failed or ended. */
sealed interface VpnError {
    /** The API refused the config request (no_subscription, server_unavailable, …). */
    data class Api(val status: Int, val code: String, val message: String, val retryAfterSeconds: Long?) : VpnError

    /** The API could not be reached. */
    data object Network : VpnError

    /** The server's host name could not be resolved. */
    data object ResolveFailed : VpnError

    /** Android refused to create the VPN interface (permission missing). */
    data object PermissionDenied : VpnError

    /** The VPN permission was revoked or another VPN app took over. */
    data object Revoked : VpnError

    /** The engine could not start. [detail] is the engine's message (no secrets). */
    data class EngineFailed(val detail: String?) : VpnError

    /** No NOVER handshake with the server within the timeout. */
    data object HandshakeTimeout : VpnError

    /**
     * "Tunnel established but traffic could not be verified" (docs/API.md).
     * [reason] is why the last connection check failed, when known.
     */
    data class VerificationFailed(val reason: CheckFailure? = null) : VpnError

    /** The connection was lost and did not come back. */
    data object ConnectionLost : VpnError

    /** The tunnel configuration from the API was unusable. */
    data object InvalidConfig : VpnError

    data object NotSignedIn : VpnError
    data object DeviceNotRegistered : VpnError
    data object NoServer : VpnError
    data object ApiNotConfigured : VpnError
}

/** Everything the UI and the notification show about the connection. */
data class VpnState(
    val phase: VpnPhase = VpnPhase.Disconnected,
    val server: ServerRef? = null,
    /** Monotonic clock (elapsedRealtime) when the connection was first verified. */
    val connectedSince: Long? = null,
    /** Interface addresses from the tunnel config, while a tunnel exists. */
    val tunnelAddresses: List<String> = emptyList(),
    /** Exit address reported by the connection check. */
    val exitIp: String? = null,
    /** Engine byte counters, while a tunnel exists. */
    val rxBytes: Long? = null,
    val txBytes: Long? = null,
    /**
     * Traffic through the tunnel right now, from the change in [rxBytes] and
     * [txBytes] over the last few seconds. Only set while [phase] is Connected
     * (verified); null until two readings exist. Not a speed test.
     */
    val throughput: Throughput? = null,
    val error: VpnError? = null,
) {
    /** Only true when the engine has a session and the check through the tunnel passed. */
    val isProtected: Boolean get() = phase == VpnPhase.Connected

    /** A tunnel exists or is being set up or torn down. */
    val isBusy: Boolean get() = phase != VpnPhase.Disconnected && phase != VpnPhase.Error
}
