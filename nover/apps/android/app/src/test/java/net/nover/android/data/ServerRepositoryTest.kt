package net.nover.android.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import net.nover.android.core.api.ApiException
import net.nover.android.core.api.Device
import net.nover.android.core.api.Session
import net.nover.android.core.api.User
import net.nover.android.data.api.AuthInterceptor
import net.nover.android.data.api.HttpClients
import net.nover.android.data.api.NoverApi
import net.nover.android.engine.LatencyProber
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
class ServerRepositoryTest {
    private val server = MockWebServer()
    private val store = MemorySecretStore()
    private val session = SessionManager(store)
    private lateinit var api: NoverApi

    private val probed = CopyOnWriteArrayList<String>()
    private val rtt = mutableMapOf("192.0.2.1:51443" to 40, "192.0.2.5:51443" to 12)
    private val prober = LatencyProber { privateKey, serverPublicKey, endpoint, timeoutMs ->
        assertEquals("PRIVATE-KEY", privateKey)
        assertEquals(TEST_PUBLIC_KEY, serverPublicKey)
        assertEquals(2_000, timeoutMs)
        probed += endpoint
        rtt[endpoint] ?: throw IOException("timeout")
    }
    private var vpnIdle = true
    private var now = 0L

    private val serversJson = """{"servers":[
        {"id":"dk-1","country_code":"DK","country":"Denmark","city":"Copenhagen","status":"online","load":20,"recommended":true,"favorite":false,"endpoint":"192.0.2.1:51443","public_key":"$TEST_PUBLIC_KEY"},
        {"id":"se-1","country_code":"SE","country":"Sweden","city":"Stockholm","status":"online","load":null,"recommended":false,"favorite":false,"endpoint":"se-1.example.net:51443","public_key":"$TEST_PUBLIC_KEY"},
        {"id":"no-1","country_code":"NO","country":"Norway","city":"Oslo","status":"online","load":5,"recommended":false,"favorite":false,"endpoint":"192.0.2.9:51443","public_key":"$TEST_PUBLIC_KEY"},
        {"id":"fi-1","country_code":"FI","country":"Finland","city":"Helsinki","status":"maintenance","load":null,"recommended":false,"favorite":false,"endpoint":"192.0.2.7:51443","public_key":"$TEST_PUBLIC_KEY"}
    ],"updated_at":"2026-01-01T00:00:00Z"}"""

    @Before
    fun setUp() {
        server.start()
        session.signedIn(User("u-1", "user@example.com"), Session("nvs_token"))
        session.setDevice(Device("d-1", "Pixel 8", "android", TEST_PUBLIC_KEY_2), "PRIVATE-KEY")
        val client = HttpClients.api(AuthInterceptor({ session.token() }, session::onUnauthorized), "test")
        api = NoverApi(client, { server.url("/") }, session::hasSession)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun TestScope.repo() = ServerRepository(
        api = api,
        prober = prober,
        session = session,
        scope = this,
        io = StandardTestDispatcher(testScheduler),
        vpnIdle = { vpnIdle },
        clock = { now },
        resolver = { host ->
            assertEquals("se-1.example.net", host)
            listOf(InetAddress.getByName("2001:db8::5"), InetAddress.getByName("192.0.2.5"))
        },
    )

    @Test
    fun `refresh loads the list from the api`() = runTest {
        server.enqueue(MockResponse().setBody(serversJson))
        val repo = repo()
        val servers = repo.refresh()
        assertEquals(listOf("dk-1", "se-1", "no-1", "fi-1"), servers.map { it.id })
        assertTrue(repo.state.value.loaded)
        assertEquals(null, repo.state.value.servers[1].load)
    }

    @Test
    fun `latency is measured for online servers only, failures are dropped`() = runTest {
        server.enqueue(MockResponse().setBody(serversJson))
        val repo = repo()
        repo.refresh()
        repo.probe()
        advanceUntilIdle()

        // se-1 is resolved and its IPv4 address used; fi-1 is in maintenance; no-1 times out.
        assertEquals(setOf("192.0.2.1:51443", "192.0.2.5:51443", "192.0.2.9:51443"), probed.toSet())
        assertEquals(mapOf("dk-1" to 40, "se-1" to 12), repo.latency.value)
        assertFalse(repo.probing.value)
    }

    @Test
    fun `no probing while the vpn is up, and results are reused for 5 minutes`() = runTest {
        server.enqueue(MockResponse().setBody(serversJson))
        val repo = repo()
        repo.refresh()
        vpnIdle = false
        repo.probe()
        advanceUntilIdle()
        assertTrue(probed.isEmpty())

        vpnIdle = true
        repo.probe()
        advanceUntilIdle()
        assertEquals(3, probed.size)

        now += 60_000
        repo.probe()
        advanceUntilIdle()
        assertEquals(3, probed.size)

        repo.probe(force = true)
        advanceUntilIdle()
        assertEquals(6, probed.size)
    }

    @Test
    fun `no probing without a device key`() = runTest {
        server.enqueue(MockResponse().setBody(serversJson))
        val repo = repo()
        repo.refresh()
        session.clearDevice()
        repo.probe()
        advanceUntilIdle()
        assertTrue(probed.isEmpty())
    }

    @Test
    fun `a refused favourite is reverted`() = runTest {
        server.enqueue(MockResponse().setBody(serversJson))
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":{"code":"not_found","message":""}}"""))
        val repo = repo()
        repo.refresh()
        try {
            repo.setFavorite("dk-1", true)
            fail("expected ApiException")
        } catch (e: ApiException) {
            assertEquals("not_found", e.code)
        }
        assertFalse(repo.state.value.servers.first { it.id == "dk-1" }.favorite)
    }

    @Test
    fun `an accepted favourite sticks`() = runTest {
        server.enqueue(MockResponse().setBody(serversJson))
        server.enqueue(MockResponse().setResponseCode(204))
        val repo = repo()
        repo.refresh()
        repo.setFavorite("se-1", true)
        assertTrue(repo.state.value.servers.first { it.id == "se-1" }.favorite)
    }
}
