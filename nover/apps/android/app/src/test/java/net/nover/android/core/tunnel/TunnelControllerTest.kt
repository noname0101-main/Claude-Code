package net.nover.android.core.tunnel

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.nover.android.core.api.ApiException
import net.nover.android.core.api.CheckRequestException
import net.nover.android.core.api.CheckStage
import net.nover.android.core.api.ConnectionCheck
import net.nover.android.core.api.NetworkException
import net.nover.android.core.api.TunnelConfig
import net.nover.android.core.api.TunnelServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class TunnelControllerTest {
    private val dk = ServerRef("dk-1", "DK", "Denmark", "Copenhagen")
    private val se = ServerRef("se-1", "SE", "Sweden", "Stockholm")

    private class FakeTunnel(val serverId: String, var connected: Boolean) : EngineTunnel {
        var stopped = false
        var networkChanges = 0
        var rx = 0L
        var tx = 0L
        override fun status() = EngineStatus(connected, 0, rx, tx, 1380)
        override fun networkChanged() {
            networkChanges++
        }
    }

    private class FakePlatform : TunnelPlatform {
        val events = mutableListOf<String>()
        val tunnels = mutableListOf<FakeTunnel>()
        var configError: Throwable? = null
        var startError: Throwable? = null
        var handshakeOnStart = true
        var checkCalls = 0
        var onStart: (() -> Unit)? = null

        /** By default the check passes for the server of the newest tunnel. */
        var checkResponder: (attempt: Int) -> ConnectionCheck = {
            ConnectionCheck("198.51.100.7", nover = true, serverId = tunnels.lastOrNull()?.serverId)
        }

        override suspend fun fetchConfig(server: ServerRef): TunnelConfig {
            events += "config:${server.id}"
            configError?.let { throw it }
            return TunnelConfig(
                server = TunnelServer(server.id, "vpn-${server.id}.example.net:51820", "k".repeat(43) + "="),
                addresses = listOf("10.64.0.2/32", "fd6e:7672::2/128"),
                dns = listOf("10.64.0.1"),
                mtu = 1380,
                keepalive = 25,
                checkUrl = "https://api.example.net/v1/check",
            )
        }

        override suspend fun resolveEndpoint(endpoint: String): String {
            events += "resolve:$endpoint"
            return "192.0.2.1:51820"
        }

        override fun startTunnel(config: TunnelConfig, resolvedEndpoint: String, server: ServerRef): EngineTunnel {
            events += "start:${server.id}"
            startError?.let { throw it }
            onStart?.invoke()
            return FakeTunnel(server.id, handshakeOnStart).also { tunnels += it }
        }

        override suspend fun check(checkUrl: String): ConnectionCheck {
            checkCalls++
            return checkResponder(checkCalls)
        }

        override fun stopTunnel(tunnel: EngineTunnel) {
            tunnel as FakeTunnel
            events += "stop:${tunnel.serverId}"
            tunnel.stopped = true
        }
    }

    private fun TestScope.newController(platform: FakePlatform) = TunnelController(
        scope = backgroundScope,
        platform = platform,
        // A separate dispatcher, like Dispatchers.IO next to the main thread in the app.
        blockingDispatcher = StandardTestDispatcher(testScheduler),
        clock = { testScheduler.currentTime },
    )

    @Test
    fun `connects only after handshake and a passing check through the tunnel`() = runTest {
        val p = FakePlatform()
        val c = newController(p)
        c.connect(dk)
        assertEquals(VpnPhase.Connecting, c.state.value.phase)
        assertFalse(c.state.value.isProtected)
        runCurrent()

        val s = c.state.value
        assertEquals(VpnPhase.Connected, s.phase)
        assertTrue(s.isProtected)
        assertEquals(dk, s.server)
        assertEquals("198.51.100.7", s.exitIp)
        assertEquals(listOf("10.64.0.2/32", "fd6e:7672::2/128"), s.tunnelAddresses)
        assertEquals(0L, s.connectedSince)
        // The endpoint is resolved before the interface exists.
        assertEquals(listOf("config:dk-1", "resolve:vpn-dk-1.example.net:51820", "start:dk-1"), p.events)
        assertEquals(1, p.checkCalls)
    }

    @Test
    fun `live speed comes from the engine counters only while connected`() = runTest {
        val p = FakePlatform()
        val c = newController(p)
        c.connect(dk)
        runCurrent()
        assertEquals(VpnPhase.Connected, c.state.value.phase)
        assertNull(c.state.value.throughput)

        val t = p.tunnels.single()
        advanceTimeBy(1_001) // first poll: one reading
        assertNull(c.state.value.throughput)
        t.rx = 2_500_000
        t.tx = 250_000
        advanceTimeBy(1_000)
        val speed = c.state.value.throughput!!
        assertEquals(20_000_000.0, speed.downBitsPerSecond, 1.0)
        assertEquals(2_000_000.0, speed.upBitsPerSecond, 1.0)

        // Lost: reconnecting shows no speed.
        t.connected = false
        advanceTimeBy(32_001)
        assertEquals(VpnPhase.Reconnecting, c.state.value.phase)
        assertNull(c.state.value.throughput)
    }

    @Test
    fun `no handshake within 30 s is an error and the tunnel is removed`() = runTest {
        val p = FakePlatform().apply { handshakeOnStart = false }
        val c = newController(p)
        c.connect(dk)
        runCurrent()
        advanceTimeBy(29_000)
        runCurrent()
        assertEquals(VpnPhase.Connecting, c.state.value.phase)
        assertEquals(0, p.checkCalls)

        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(VpnPhase.Error, c.state.value.phase)
        assertEquals(VpnError.HandshakeTimeout, c.state.value.error)
        assertTrue(p.tunnels.single().stopped)
    }

    @Test
    fun `check is retried 3 times 5 s apart, then verification fails`() = runTest {
        val p = FakePlatform().apply { checkResponder = { ConnectionCheck("203.0.113.9", nover = false) } }
        val c = newController(p)
        c.connect(dk)
        runCurrent()
        assertEquals(1, p.checkCalls)
        assertEquals(VpnPhase.Connecting, c.state.value.phase)

        advanceTimeBy(5_001)
        assertEquals(2, p.checkCalls)
        assertEquals(VpnPhase.Connecting, c.state.value.phase)

        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(3, p.checkCalls)
        assertEquals(VpnPhase.Error, c.state.value.phase)
        assertEquals(VpnError.VerificationFailed(CheckFailure.NotNover("203.0.113.9")), c.state.value.error)
        assertFalse(c.state.value.isProtected)
        assertTrue(p.tunnels.single().stopped)
    }

    @Test
    fun `wrong exit server never counts as protected`() = runTest {
        val p = FakePlatform().apply { checkResponder = { ConnectionCheck("198.51.100.7", nover = true, serverId = "se-1") } }
        val c = newController(p)
        c.connect(dk)
        advanceTimeBy(20_000)
        assertEquals(VpnError.VerificationFailed(CheckFailure.WrongServer), c.state.value.error)
    }

    @Test
    fun `the error says where the last check stopped`() = runTest {
        val p = FakePlatform().apply {
            checkResponder = { attempt ->
                val stage = if (attempt < 3) CheckStage.Dns else CheckStage.Tls
                throw CheckRequestException(stage, IOException("timeout"))
            }
        }
        val c = newController(p)
        c.connect(dk)
        advanceTimeBy(20_000)
        assertEquals(3, p.checkCalls)
        assertEquals(VpnError.VerificationFailed(CheckFailure.NoAnswer(CheckStage.Tls)), c.state.value.error)
        assertFalse(c.state.value.isProtected)
    }

    @Test
    fun `failed check requests are retried and a later pass connects`() = runTest {
        val p = FakePlatform()
        val pass = p.checkResponder
        p.checkResponder = { attempt -> if (attempt < 3) throw IOException("timeout") else pass(attempt) }
        val c = newController(p)
        c.connect(dk)
        runCurrent()
        assertEquals(VpnPhase.Connecting, c.state.value.phase)
        advanceTimeBy(10_001)
        assertEquals(VpnPhase.Connected, c.state.value.phase)
        assertEquals(10_000L, c.state.value.connectedSince)
    }

    @Test
    fun `losing the session for over 30 s reconnects, and coming back re-verifies`() = runTest {
        val p = FakePlatform()
        val c = newController(p)
        c.connect(dk)
        runCurrent()
        val t = p.tunnels.single()
        t.rx = 4_000
        t.tx = 1_000
        advanceTimeBy(1_001)
        assertEquals(4_000L, c.state.value.rxBytes)
        assertEquals(1_000L, c.state.value.txBytes)

        t.connected = false
        advanceTimeBy(30_000)
        assertEquals(VpnPhase.Connected, c.state.value.phase)
        advanceTimeBy(2_000)
        assertEquals(VpnPhase.Reconnecting, c.state.value.phase)
        assertFalse(c.state.value.isProtected)
        assertEquals(1, t.networkChanges)

        t.connected = true
        advanceTimeBy(1_001)
        assertEquals(VpnPhase.Connected, c.state.value.phase)
        assertEquals(2, p.checkCalls)
        assertFalse(t.stopped)
    }

    @Test
    fun `reconnecting for 2 minutes gives up with an error`() = runTest {
        val p = FakePlatform()
        val c = newController(p)
        c.connect(dk)
        runCurrent()
        val t = p.tunnels.single()
        t.connected = false
        advanceTimeBy(32_001)
        assertEquals(VpnPhase.Reconnecting, c.state.value.phase)
        advanceTimeBy(118_000)
        assertEquals(VpnPhase.Reconnecting, c.state.value.phase)
        advanceTimeBy(3_000)
        assertEquals(VpnPhase.Error, c.state.value.phase)
        assertEquals(VpnError.ConnectionLost, c.state.value.error)
        assertTrue(t.stopped)
    }

    @Test
    fun `a failed re-verification after reconnecting is an error`() = runTest {
        val p = FakePlatform()
        val c = newController(p)
        c.connect(dk)
        runCurrent()
        val t = p.tunnels.single()
        t.connected = false
        advanceTimeBy(32_001)
        assertEquals(VpnPhase.Reconnecting, c.state.value.phase)
        p.checkResponder = { ConnectionCheck("203.0.113.9", nover = false) }
        t.connected = true
        advanceTimeBy(12_000)
        assertEquals(VpnPhase.Error, c.state.value.phase)
        assertEquals(VpnError.VerificationFailed(CheckFailure.NotNover("203.0.113.9")), c.state.value.error)
        assertTrue(t.stopped)
    }

    @Test
    fun `disconnect stops the tunnel`() = runTest {
        val p = FakePlatform()
        val c = newController(p)
        c.connect(dk)
        runCurrent()
        c.disconnect()
        assertEquals(VpnPhase.Disconnecting, c.state.value.phase)
        runCurrent()
        assertEquals(VpnState(), c.state.value)
        assertTrue(p.tunnels.single().stopped)
    }

    @Test
    fun `disconnect from error just clears the error`() = runTest {
        val p = FakePlatform().apply { configError = NetworkException(IOException("offline")) }
        val c = newController(p)
        c.connect(dk)
        runCurrent()
        assertEquals(VpnError.Network, c.state.value.error)
        c.disconnect()
        assertEquals(VpnState(), c.state.value)
    }

    @Test
    fun `switching server while connected brings up the new tunnel before the old one goes`() = runTest {
        val p = FakePlatform()
        val c = newController(p)
        c.connect(dk)
        runCurrent()
        p.events.clear()

        c.connect(se)
        assertEquals(VpnPhase.Connecting, c.state.value.phase)
        assertEquals(se, c.state.value.server)
        runCurrent()
        assertEquals(listOf("config:se-1", "resolve:vpn-se-1.example.net:51820", "start:se-1", "stop:dk-1"), p.events)
        assertEquals(VpnPhase.Connected, c.state.value.phase)
        assertEquals(se, c.state.value.server)
        assertTrue(p.tunnels[0].stopped)
        assertFalse(p.tunnels[1].stopped)
    }

    @Test
    fun `connecting again while still connecting tears down the first attempt first`() = runTest {
        val p = FakePlatform().apply { handshakeOnStart = false }
        val c = newController(p)
        c.connect(dk)
        runCurrent()
        p.events.clear()
        p.handshakeOnStart = true
        c.connect(se)
        runCurrent()
        assertEquals("stop:dk-1", p.events.first())
        assertEquals(VpnPhase.Connected, c.state.value.phase)
        assertEquals(se, c.state.value.server)
    }

    @Test
    fun `api errors keep their code for the user`() = runTest {
        val p = FakePlatform().apply { configError = ApiException(403, "no_subscription", "no active subscription") }
        val c = newController(p)
        c.connect(dk)
        runCurrent()
        val s = c.state.value
        assertEquals(VpnPhase.Error, s.phase)
        assertEquals(VpnError.Api(403, "no_subscription", "no active subscription", null), s.error)
        assertEquals(dk, s.server)
        assertTrue(p.tunnels.isEmpty())
    }

    @Test
    fun `engine start failure is reported`() = runTest {
        val p = FakePlatform().apply { startError = TunnelFailure(VpnError.EngineFailed("config")) }
        val c = newController(p)
        c.connect(dk)
        runCurrent()
        assertEquals(VpnError.EngineFailed("config"), c.state.value.error)
    }

    @Test
    fun `revocation ends the connection with an error`() = runTest {
        val p = FakePlatform()
        val c = newController(p)
        c.connect(dk)
        runCurrent()
        c.fail(VpnError.Revoked)
        runCurrent()
        assertEquals(VpnPhase.Error, c.state.value.phase)
        assertEquals(VpnError.Revoked, c.state.value.error)
        assertEquals(dk, c.state.value.server)
        assertTrue(p.tunnels.single().stopped)
    }

    @Test
    fun `a tunnel started while the attempt is being cancelled is still stopped`() = runTest {
        val p = FakePlatform()
        val c = newController(p)
        // The user disconnects while the engine is starting on the IO thread.
        p.onStart = { c.disconnect() }
        c.connect(dk)
        runCurrent()
        assertEquals(VpnState(), c.state.value)
        assertTrue(p.tunnels.single().stopped)
    }

    @Test
    fun `network changes are passed to the engine`() = runTest {
        val p = FakePlatform()
        val c = newController(p)
        c.networkChanged() // no tunnel: ignored
        c.connect(dk)
        runCurrent()
        c.networkChanged()
        assertEquals(1, p.tunnels.single().networkChanges)
    }

    @Test
    fun `shutdown stops the tunnel immediately`() = runTest {
        val p = FakePlatform()
        val c = newController(p)
        c.connect(dk)
        runCurrent()
        c.shutdown()
        assertTrue(p.tunnels.single().stopped)
        assertEquals(VpnPhase.Disconnected, c.state.value.phase)
        assertNull(c.state.value.error)
    }

    @Test
    fun `errors map to user-facing reasons`() {
        assertEquals(VpnError.Network, NetworkException(IOException("x")).toVpnError())
        assertEquals(VpnError.Network, IOException("x").toVpnError())
        assertEquals(VpnError.HandshakeTimeout, TunnelFailure(VpnError.HandshakeTimeout).toVpnError())
        assertEquals(VpnError.Api(429, "rate_limited", "", 30), ApiException(429, "rate_limited", "", 30).toVpnError())
        assertEquals(VpnError.InvalidConfig, net.nover.android.core.api.BadResponseException("x").toVpnError())
        assertEquals(VpnError.EngineFailed("IllegalStateException"), IllegalStateException("boom").toVpnError())
    }
}
