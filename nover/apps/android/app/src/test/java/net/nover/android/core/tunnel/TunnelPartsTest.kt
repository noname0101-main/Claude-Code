package net.nover.android.core.tunnel

import net.nover.android.core.api.ApiException
import net.nover.android.core.api.BadResponseException
import net.nover.android.core.api.CheckRequestException
import net.nover.android.core.api.CheckStage
import net.nover.android.core.api.ConnectionCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException

class EngineStatusTest {
    @Test
    fun `parses the engine status json`() {
        val st = EngineStatus.parse("""{"connected":true,"last_handshake_unix":1767225600,"rx_bytes":1024,"tx_bytes":2048,"mtu":1380,"future":1}""")
        assertEquals(EngineStatus(true, 1767225600, 1024, 2048, 1380), st)
    }

    @Test
    fun `unreadable status counts as not connected`() {
        assertEquals(EngineStatus.Unknown, EngineStatus.parse(null))
        assertEquals(EngineStatus.Unknown, EngineStatus.parse(""))
        assertEquals(EngineStatus.Unknown, EngineStatus.parse("not json"))
        assertEquals(EngineStatus.Unknown, EngineStatus.parse("""{"connected":"maybe"}"""))
        assertFalse(EngineStatus.Unknown.connected)
    }
}

class ConnectionVerifierTest {
    @Test
    fun `verified only when nover is true and the server matches`() {
        assertEquals(
            CheckOutcome.Verified("198.51.100.7"),
            ConnectionVerifier.evaluate(ConnectionCheck("198.51.100.7", nover = true, serverId = "dk-1"), "dk-1"),
        )
        assertEquals(CheckOutcome.Verified(null), ConnectionVerifier.evaluate(ConnectionCheck(" ", true, "dk-1"), "dk-1"))
    }

    @Test
    fun `traffic outside the tunnel or via another server fails`() {
        assertEquals(CheckOutcome.NotNover("203.0.113.1"), ConnectionVerifier.evaluate(ConnectionCheck("203.0.113.1", false, null), "dk-1"))
        assertEquals(CheckOutcome.NotNover("203.0.113.1"), ConnectionVerifier.evaluate(ConnectionCheck("203.0.113.1", false, "dk-1"), "dk-1"))
        assertEquals(CheckOutcome.NotNover(null), ConnectionVerifier.evaluate(ConnectionCheck("", false, null), "dk-1"))
        val wrong = ConnectionVerifier.evaluate(ConnectionCheck("198.51.100.7", true, "se-1"), "dk-1")
        assertEquals(CheckOutcome.WrongServer("se-1"), wrong)
        assertFalse(wrong.passed)
        assertTrue(CheckOutcome.Verified(null).passed)
    }

    @Test
    fun `failed outcomes say why`() {
        assertNull(CheckOutcome.Verified("198.51.100.7").failure)
        assertEquals(CheckFailure.NotNover("203.0.113.1"), CheckOutcome.NotNover("203.0.113.1").failure)
        assertEquals(CheckFailure.WrongServer, CheckOutcome.WrongServer("se-1").failure)
        assertEquals(
            CheckFailure.NoAnswer(CheckStage.Tls),
            ConnectionVerifier.failure(CheckRequestException(CheckStage.Tls, SocketTimeoutException("timeout"))),
        )
        assertEquals(CheckFailure.Http(429), ConnectionVerifier.failure(ApiException(429, "rate_limited", "")))
        assertEquals(CheckFailure.Other("BadResponseException"), ConnectionVerifier.failure(BadResponseException("bad")))
    }
}

class LinkMonitorTest {
    @Test
    fun `short outages within the grace period change nothing`() {
        val m = LinkMonitor(graceMs = 30_000, giveUpMs = 120_000)
        assertEquals(LinkEvent.None, m.sample(0, connected = true))
        assertEquals(LinkEvent.None, m.sample(1_000, connected = false))
        assertEquals(LinkEvent.None, m.sample(31_000, connected = false)) // exactly 30 s: not yet
        assertEquals(LinkEvent.None, m.sample(32_000, connected = true))
        assertFalse(m.isReconnecting)
    }

    @Test
    fun `lost after 30 s, restored when the session returns`() {
        val m = LinkMonitor(30_000, 120_000)
        m.sample(0, false)
        assertEquals(LinkEvent.Lost, m.sample(30_001, false))
        assertTrue(m.isReconnecting)
        assertEquals(LinkEvent.None, m.sample(40_000, false))
        assertEquals(LinkEvent.Restored, m.sample(50_000, true))
        assertFalse(m.isReconnecting)
        assertEquals(LinkEvent.None, m.sample(51_000, true))
    }

    @Test
    fun `gives up two minutes after reconnecting started`() {
        val m = LinkMonitor(30_000, 120_000)
        m.sample(0, false)
        assertEquals(LinkEvent.Lost, m.sample(31_000, false))
        assertEquals(LinkEvent.None, m.sample(150_999, false))
        assertEquals(LinkEvent.GiveUp, m.sample(151_000, false))
    }

    @Test
    fun `a new outage starts a new grace period`() {
        val m = LinkMonitor(30_000, 120_000)
        m.sample(0, false)
        m.sample(31_000, false)
        m.sample(32_000, true)
        assertEquals(LinkEvent.None, m.sample(33_000, false))
        assertEquals(LinkEvent.None, m.sample(63_000, false))
        assertEquals(LinkEvent.Lost, m.sample(63_001, false))
    }
}
