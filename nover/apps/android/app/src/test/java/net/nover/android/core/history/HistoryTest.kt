package net.nover.android.core.history

import net.nover.android.core.api.CheckStage
import net.nover.android.core.api.NoverJson
import net.nover.android.core.tunnel.CheckFailure
import net.nover.android.core.tunnel.ServerRef
import net.nover.android.core.tunnel.VpnError
import net.nover.android.core.tunnel.VpnPhase
import net.nover.android.core.tunnel.VpnState
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class HistoryRecorderTest {
    private var clock = 1_000L
    private val recorder = HistoryRecorder { clock }
    private val fr = ServerRef("fr-gra-1", "FR", "France", "Gravelines")
    private val de = ServerRef("de-fra-1", "DE", "Germany", "Frankfurt")

    private fun feed(s: VpnState, at: Long): HistoryEntry? {
        clock = at
        return recorder.onState(s)
    }

    @Test
    fun `a protected connection ends with its duration and data`() {
        assertNull(feed(VpnState(VpnPhase.Connecting, fr), 1_000))
        assertNull(feed(VpnState(VpnPhase.Connected, fr, rxBytes = 10, txBytes = 5), 3_000))
        assertNull(feed(VpnState(VpnPhase.Connected, fr, rxBytes = 900, txBytes = 300), 60_000))
        assertNull(feed(VpnState(VpnPhase.Disconnecting, fr), 63_000))
        val e = feed(VpnState(), 64_000)!!
        assertEquals(HistoryEntry(1_000, 64_000, fr, 3_000, 900, 300, HistoryOutcome.Ended, null), e)
        assertEquals(61_000L, e.protectedMillis)
    }

    @Test
    fun `stopped before it was verified is cancelled, not protected`() {
        feed(VpnState(VpnPhase.Connecting, fr), 1_000)
        val e = feed(VpnState(), 2_000)!!
        assertEquals(HistoryOutcome.Cancelled, e.outcome)
        assertNull(e.protectedAt)
        assertNull(e.protectedMillis)
    }

    @Test
    fun `a failed check is recorded with its reason`() {
        feed(VpnState(VpnPhase.Connecting, fr), 1_000)
        val e = feed(VpnState(VpnPhase.Error, fr, error = VpnError.VerificationFailed(CheckFailure.NoAnswer(CheckStage.Dns))), 20_000)!!
        assertEquals(HistoryOutcome.Failed, e.outcome)
        assertEquals("verification:dns", e.error)
        assertNull(e.protectedAt)
    }

    @Test
    fun `a lost connection keeps how long it was protected`() {
        feed(VpnState(VpnPhase.Connecting, fr), 1_000)
        feed(VpnState(VpnPhase.Connected, fr), 2_000)
        feed(VpnState(VpnPhase.Reconnecting, fr), 30_000)
        val e = feed(VpnState(VpnPhase.Error, fr, error = VpnError.ConnectionLost), 90_000)!!
        assertEquals(HistoryOutcome.Failed, e.outcome)
        assertEquals("lost", e.error)
        assertEquals(88_000L, e.protectedMillis)
    }

    @Test
    fun `switching server starts a new entry`() {
        feed(VpnState(VpnPhase.Connecting, fr), 1_000)
        feed(VpnState(VpnPhase.Connected, fr), 2_000)
        val first = feed(VpnState(VpnPhase.Connecting, de), 10_000)!!
        assertEquals(fr, first.server)
        assertEquals(HistoryOutcome.Ended, first.outcome)
        feed(VpnState(VpnPhase.Connected, de), 11_000)
        val second = feed(VpnState(), 20_000)!!
        assertEquals(de, second.server)
        assertEquals(10_000L, second.startedAt)
        assertEquals(11_000L, second.protectedAt)
    }

    @Test
    fun `reconnecting to the same server is the same entry`() {
        feed(VpnState(VpnPhase.Connecting, fr), 1_000)
        feed(VpnState(VpnPhase.Connected, fr), 2_000)
        assertNull(feed(VpnState(VpnPhase.Connecting, fr), 5_000))
        assertNull(feed(VpnState(VpnPhase.Connected, fr), 6_000))
        val e = feed(VpnState(), 9_000)!!
        assertEquals(1_000L, e.startedAt)
        assertEquals(2_000L, e.protectedAt)
    }

    @Test
    fun `an error without an attempt is recorded once`() {
        val e = feed(VpnState(VpnPhase.Error, error = VpnError.NotSignedIn), 5_000)!!
        assertEquals("signed_out", e.error)
        assertEquals(e.startedAt, e.endedAt)
        assertNull(feed(VpnState(VpnPhase.Error, error = VpnError.NoServer), 6_000))
        assertNull(feed(VpnState(), 7_000))
    }

    @Test
    fun `an idle state records nothing`() {
        assertNull(feed(VpnState(), 1_000))
        assertNull(feed(VpnState(), 2_000))
    }
}

class HistoryCodesTest {
    @Test
    fun `codes turn back into the same errors`() {
        val errors = listOf(
            VpnError.Network,
            VpnError.ResolveFailed,
            VpnError.PermissionDenied,
            VpnError.Revoked,
            VpnError.HandshakeTimeout,
            VpnError.ConnectionLost,
            VpnError.InvalidConfig,
            VpnError.NotSignedIn,
            VpnError.DeviceNotRegistered,
            VpnError.NoServer,
            VpnError.ApiNotConfigured,
            VpnError.VerificationFailed(null),
            VpnError.VerificationFailed(CheckFailure.NoAnswer(CheckStage.Tls)),
            VpnError.VerificationFailed(CheckFailure.Http(502)),
            VpnError.VerificationFailed(CheckFailure.WrongServer),
        )
        for (e in errors) assertEquals(e, HistoryCodes.toError(HistoryCodes.of(e)))
    }

    @Test
    fun `codes hold no addresses or messages`() {
        assertEquals("verification:not_nover", HistoryCodes.of(VpnError.VerificationFailed(CheckFailure.NotNover("203.0.113.7"))))
        assertEquals("engine", HistoryCodes.of(VpnError.EngineFailed("tun: 10.64.0.2 busy")))
        assertEquals("api:no_subscription", HistoryCodes.of(VpnError.Api(402, "no_subscription", "secret text", null)))
        assertEquals("api:abc", HistoryCodes.of(VpnError.Api(400, "a b<c>", "", null)))
    }

    @Test
    fun `unknown codes are no error`() {
        assertNull(HistoryCodes.toError(null))
        assertNull(HistoryCodes.toError("something-new"))
    }

    @Test
    fun `entries survive a round trip through json and keep the newest`() {
        val e = HistoryEntry(1, 2, ServerRef("x"), null, null, null, HistoryOutcome.Cancelled)
        val list = (1..120).fold(emptyList<HistoryEntry>()) { acc, i -> acc.plusNewest(e.copy(startedAt = i.toLong())) }
        assertEquals(HISTORY_MAX, list.size)
        assertEquals(120L, list.first().startedAt)
        val ser = ListSerializer(HistoryEntry.serializer())
        assertEquals(list, NoverJson.decodeFromString(ser, NoverJson.encodeToString(ser, list)))
        assertFalse(NoverJson.encodeToString(ser, list).contains("ip"))
    }
}
