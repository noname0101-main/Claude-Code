package net.nover.android.core.tunnel

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import net.nover.android.core.api.NoverJson

/**
 * `Tunnel.status()` of the engine (mobile/mobile.go):
 * {"connected","last_handshake_unix","rx_bytes","tx_bytes","mtu"}.
 * "connected" means a session exists and the server answered within the
 * dead-peer timeout.
 */
@Serializable
data class EngineStatus(
    val connected: Boolean = false,
    @SerialName("last_handshake_unix") val lastHandshakeUnix: Long = 0,
    @SerialName("rx_bytes") val rxBytes: Long = 0,
    @SerialName("tx_bytes") val txBytes: Long = 0,
    val mtu: Int = 0,
) {
    companion object {
        /** A status that could not be read counts as "not connected". */
        val Unknown = EngineStatus()

        fun parse(json: String?): EngineStatus {
            if (json.isNullOrBlank()) return Unknown
            return try {
                NoverJson.decodeFromString(serializer(), json)
            } catch (_: SerializationException) {
                Unknown
            } catch (_: IllegalArgumentException) {
                Unknown
            }
        }
    }
}
