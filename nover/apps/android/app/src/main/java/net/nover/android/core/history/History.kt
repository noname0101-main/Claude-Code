package net.nover.android.core.history

import kotlinx.serialization.Serializable
import net.nover.android.core.api.CheckStage
import net.nover.android.core.tunnel.CheckFailure
import net.nover.android.core.tunnel.ServerRef
import net.nover.android.core.tunnel.VpnError
import net.nover.android.core.tunnel.VpnPhase
import net.nover.android.core.tunnel.VpnState

/** How a connection attempt ended. */
@Serializable
enum class HistoryOutcome {
    /** It was protected, and the user (or a server switch) ended it. */
    Ended,

    /** Stopped before it was ever protected. */
    Cancelled,

    /** It failed or was lost; see [HistoryEntry.error]. */
    Failed,
}

/**
 * One connection attempt, kept only on this device. No IP addresses: the
 * error code of a failed check leaves out the address the API saw.
 */
@Serializable
data class HistoryEntry(
    /** Wall-clock milliseconds. */
    val startedAt: Long,
    val endedAt: Long,
    val server: ServerRef? = null,
    /** When the connection was first verified (wall clock); null if it never was. */
    val protectedAt: Long? = null,
    val rxBytes: Long? = null,
    val txBytes: Long? = null,
    val outcome: HistoryOutcome,
    /** [HistoryCodes] code of the error, for [HistoryOutcome.Failed]. */
    val error: String? = null,
) {
    /** How long it was protected, or null. */
    val protectedMillis: Long? get() = protectedAt?.let { (endedAt - it).coerceAtLeast(0) }
}

/** Stable codes for errors in the history, and back. */
object HistoryCodes {
    fun of(error: VpnError): String = when (error) {
        is VpnError.Api -> "api:" + error.code.filter { it.isLetterOrDigit() || it == '_' }.take(40)
        VpnError.Network -> "network"
        VpnError.ResolveFailed -> "resolve"
        VpnError.PermissionDenied -> "permission"
        VpnError.Revoked -> "revoked"
        is VpnError.EngineFailed -> "engine"
        VpnError.HandshakeTimeout -> "handshake"
        is VpnError.VerificationFailed -> "verification" + when (val r = error.reason) {
            null -> ""
            is CheckFailure.NoAnswer -> ":" + r.stage.name.lowercase()
            is CheckFailure.Http -> ":http:" + r.status
            is CheckFailure.NotNover -> ":not_nover"
            CheckFailure.WrongServer -> ":wrong_server"
            is CheckFailure.Other -> ":other"
        }
        VpnError.ConnectionLost -> "lost"
        VpnError.InvalidConfig -> "config"
        VpnError.NotSignedIn -> "signed_out"
        VpnError.DeviceNotRegistered -> "no_device"
        VpnError.NoServer -> "no_server"
        VpnError.ApiNotConfigured -> "not_configured"
    }

    /** The error for a code, for its text; null for an unknown code. */
    fun toError(code: String?): VpnError? {
        if (code == null) return null
        if (code.startsWith("api:")) return VpnError.Api(0, code.removePrefix("api:"), "", null)
        if (code == "verification" || code.startsWith("verification:")) {
            val rest = code.removePrefix("verification").removePrefix(":")
            val reason: CheckFailure? = when {
                rest.isEmpty() -> null
                rest.startsWith("http:") -> rest.removePrefix("http:").toIntOrNull()?.let { CheckFailure.Http(it) }
                rest == "not_nover" -> CheckFailure.NotNover(null)
                rest == "wrong_server" -> CheckFailure.WrongServer
                else -> CheckStage.entries.firstOrNull { it.name.lowercase() == rest }?.let { CheckFailure.NoAnswer(it) }
            }
            return VpnError.VerificationFailed(reason)
        }
        return when (code) {
            "network" -> VpnError.Network
            "resolve" -> VpnError.ResolveFailed
            "permission" -> VpnError.PermissionDenied
            "revoked" -> VpnError.Revoked
            "engine" -> VpnError.EngineFailed(null)
            "handshake" -> VpnError.HandshakeTimeout
            "lost" -> VpnError.ConnectionLost
            "config" -> VpnError.InvalidConfig
            "signed_out" -> VpnError.NotSignedIn
            "no_device" -> VpnError.DeviceNotRegistered
            "no_server" -> VpnError.NoServer
            "not_configured" -> VpnError.ApiNotConfigured
            else -> null
        }
    }
}

/**
 * Turns the stream of VpnState updates into history entries: one per
 * attempt, from the first Connecting to Disconnected or Error. A switch to
 * another server ends the attempt and starts a new one.
 */
class HistoryRecorder(private val now: () -> Long) {
    private var startedAt: Long? = null
    private var server: ServerRef? = null
    private var protectedAt: Long? = null
    private var rx: Long? = null
    private var tx: Long? = null
    private var lastPhase: VpnPhase? = null

    /** Feeds one state; returns the entry of an attempt that just ended. */
    fun onState(s: VpnState): HistoryEntry? {
        val previous = lastPhase
        lastPhase = s.phase
        val start = startedAt
        if (start == null) {
            if (s.isBusy && s.phase != VpnPhase.Disconnecting) {
                begin(s)
            } else if (s.phase == VpnPhase.Error && s.error != null && previous != VpnPhase.Error) {
                // Failed before anything was published as connecting (e.g. not signed in).
                val t = now()
                return HistoryEntry(t, t, s.server, outcome = HistoryOutcome.Failed, error = HistoryCodes.of(s.error))
            }
            return null
        }
        val current = server
        if (s.isBusy && s.server != null && current != null && s.server.id != current.id) {
            // Switched to another server: that is a new attempt.
            val ended = end(start, if (protectedAt != null) HistoryOutcome.Ended else HistoryOutcome.Cancelled, null)
            begin(s)
            return ended
        }
        if (current == null) server = s.server
        s.rxBytes?.let { rx = it }
        s.txBytes?.let { tx = it }
        return when (s.phase) {
            VpnPhase.Connected -> {
                if (protectedAt == null) protectedAt = now()
                null
            }
            VpnPhase.Connecting, VpnPhase.Reconnecting, VpnPhase.Disconnecting -> null
            VpnPhase.Disconnected -> end(start, if (protectedAt != null) HistoryOutcome.Ended else HistoryOutcome.Cancelled, null)
            VpnPhase.Error -> end(start, HistoryOutcome.Failed, s.error?.let(HistoryCodes::of))
        }
    }

    private fun begin(s: VpnState) {
        val t = now()
        startedAt = t
        server = s.server
        protectedAt = if (s.phase == VpnPhase.Connected) t else null
        rx = s.rxBytes
        tx = s.txBytes
    }

    private fun end(start: Long, outcome: HistoryOutcome, error: String?): HistoryEntry {
        val e = HistoryEntry(start, now(), server, protectedAt, rx, tx, outcome, error)
        startedAt = null
        server = null
        protectedAt = null
        rx = null
        tx = null
        return e
    }
}

/** The newest [max] entries, newest first, after adding [entry]. */
fun List<HistoryEntry>.plusNewest(entry: HistoryEntry, max: Int = HISTORY_MAX): List<HistoryEntry> =
    (listOf(entry) + this).take(max)

const val HISTORY_MAX = 100
