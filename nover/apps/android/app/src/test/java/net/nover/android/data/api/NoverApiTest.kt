package net.nover.android.data.api

import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import net.nover.android.core.api.ApiException
import net.nover.android.core.api.ApiNotConfiguredException
import net.nover.android.core.api.BadResponseException
import net.nover.android.core.api.CheckRequestException
import net.nover.android.core.api.CheckStage
import net.nover.android.core.api.NetworkException
import net.nover.android.core.api.NotSignedInException
import okhttp3.HttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import javax.net.SocketFactory
import java.util.concurrent.TimeUnit

class NoverApiTest {
    private lateinit var server: MockWebServer
    private var token: String? = "nvs_secret"
    private val unauthorized = mutableListOf<String>()
    private var root: HttpUrl? = null
    private lateinit var api: NoverApi

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        root = server.url("/")
        val client = HttpClients.api(AuthInterceptor({ token }, { unauthorized += it }), "NOVER-Android/test")
        api = NoverApi(client, { root }, { token != null })
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun json(code: Int, body: String) =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    private fun noContent() = MockResponse().setResponseCode(204)

    @Test
    fun `login posts credentials without a bearer token`() = runBlocking {
        server.enqueue(
            json(
                200,
                """{"user":{"id":"u-1","email":"a@example.com","email_verified":false,"role":"user"},"session":{"token":"nvs_new","expires_at":"2026-12-31T00:00:00Z"}}""",
            ),
        )
        val res = api.login("a@example.com", "correct horse", "Pixel 8 (Android)")
        assertEquals("u-1", res.user.id)
        assertEquals("nvs_new", res.session.token)

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/v1/auth/login", req.path)
        assertNull(req.getHeader("Authorization"))
        assertEquals("NOVER-Android/test", req.getHeader("User-Agent"))
        assertTrue(req.getHeader("Content-Type")!!.startsWith("application/json"))
        assertEquals(
            """{"email":"a@example.com","password":"correct horse","client_name":"Pixel 8 (Android)"}""",
            req.body.readUtf8(),
        )
    }

    @Test
    fun `authenticated calls send the bearer token`() = runBlocking {
        server.enqueue(json(200, """{"user":{"id":"u-1","email":"a@example.com"},"subscription":{"status":"active","plan":{"id":"p","name":"Standard"}},"limits":{"max_devices":5},"devices":2}"""))
        val account = api.account()
        assertTrue(account.subscription.isActive)
        assertEquals(5, account.limits.maxDevices)
        assertEquals(2, account.devices)
        val req = server.takeRequest()
        assertEquals("/v1/account", req.path)
        assertEquals("Bearer nvs_secret", req.getHeader("Authorization"))
    }

    @Test
    fun `base url path prefix is kept and v1 appended`() = runBlocking {
        root = server.url("/nover")
        server.enqueue(json(200, """{"servers":[],"updated_at":"2026-01-01T00:00:00Z"}"""))
        api.servers()
        assertEquals("/nover/v1/servers", server.takeRequest().path)
    }

    @Test
    fun `server list keeps unknown load as null`() = runBlocking {
        server.enqueue(
            json(
                200,
                """{"servers":[{"id":"dk-cph-1","country_code":"DK","country":"Denmark","city":"Copenhagen","status":"online","load":null,"recommended":true,"favorite":false,"endpoint":"dk-cph-1.example.net:51443","public_key":"k","extra":1}],"updated_at":"2026-01-01T00:00:00Z"}""",
            ),
        )
        val s = api.servers().servers.single()
        assertNull(s.load)
        assertTrue(s.recommended)
        assertTrue(s.isOnline)
    }

    @Test
    fun `device config asks for the selected server`() = runBlocking {
        server.enqueue(
            json(
                200,
                """{"server":{"id":"dk-cph-1","endpoint":"dk-cph-1.example.net:51443","public_key":"k"},"addresses":["10.64.0.2/32"],"dns":["10.64.0.1"],"allowed_ips":["0.0.0.0/0","::/0"],"mtu":1420,"keepalive":25,"check_url":"https://api.example.net/v1/connection/check"}""",
            ),
        )
        val cfg = api.deviceConfig("dev 1", "dk-cph-1")
        assertEquals(1420, cfg.mtu)
        assertEquals("https://api.example.net/v1/connection/check", cfg.checkUrl)
        assertEquals("/v1/devices/dev%201/config?server_id=dk-cph-1", server.takeRequest().path)
    }

    @Test
    fun `body-less posts send an empty body and accept 204`() = runBlocking {
        server.enqueue(noContent())
        api.logout()
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/v1/auth/logout", req.path)
        assertEquals(0L, req.bodySize)
    }

    @Test
    fun `delete account sends the password in the body`() = runBlocking {
        server.enqueue(noContent())
        api.deleteAccount("my password 1")
        val req = server.takeRequest()
        assertEquals("DELETE", req.method)
        assertEquals("/v1/account", req.path)
        assertEquals("""{"password":"my password 1"}""", req.body.readUtf8())
    }

    @Test
    fun `favourites use PUT and DELETE`() = runBlocking {
        server.enqueue(noContent())
        server.enqueue(noContent())
        api.setFavorite("dk-cph-1", true)
        api.setFavorite("dk-cph-1", false)
        val put = server.takeRequest()
        val del = server.takeRequest()
        assertEquals("PUT /v1/servers/dk-cph-1/favorite", "${put.method} ${put.path}")
        assertEquals("DELETE /v1/servers/dk-cph-1/favorite", "${del.method} ${del.path}")
    }

    @Test
    fun `register device posts platform android`() = runBlocking {
        server.enqueue(json(201, """{"id":"d-1","name":"Pixel 8","platform":"android","public_key":"pk"}"""))
        val d = api.registerDevice("Pixel 8", "android", "pk")
        assertEquals("d-1", d.id)
        assertEquals("""{"name":"Pixel 8","platform":"android","public_key":"pk"}""", server.takeRequest().body.readUtf8())
    }

    @Test
    fun `error envelope becomes ApiException with code, message and retry-after`() {
        server.enqueue(json(429, """{"error":{"code":"rate_limited","message":"slow down"}}""").setHeader("Retry-After", "42"))
        val e = assertThrows(ApiException::class.java) { runBlocking { api.login("a@example.com", "x".repeat(10), "c") } }
        assertEquals(429, e.status)
        assertEquals("rate_limited", e.code)
        assertEquals("slow down", e.serverMessage)
        assertEquals(42L, e.retryAfterSeconds)
    }

    @Test
    fun `device limit and subscription codes come through`() {
        server.enqueue(json(403, """{"error":{"code":"device_limit","message":"limit reached"}}"""))
        val e = assertThrows(ApiException::class.java) { runBlocking { api.registerDevice("n", "android", "pk") } }
        assertEquals("device_limit", e.code)
        server.enqueue(json(403, """{"error":{"code":"no_subscription","message":""}}"""))
        val e2 = assertThrows(ApiException::class.java) { runBlocking { api.deviceConfig("d", "s") } }
        assertEquals("no_subscription", e2.code)
    }

    @Test
    fun `status code fallbacks without an error envelope`() {
        fun codeFor(status: Int, body: String = "oops"): String {
            server.enqueue(MockResponse().setResponseCode(status).setBody(body))
            return assertThrows(ApiException::class.java) { runBlocking { api.devices() } }.code
        }
        assertEquals("internal", codeFor(502))
        assertEquals("not_found", codeFor(404))
        assertEquals("bad_request", codeFor(400, ""))
        assertEquals("conflict", codeFor(409, "{}"))
        assertEquals("http_418", codeFor(418))
    }

    @Test
    fun `401 on an authenticated call reports the failed token`() {
        server.enqueue(json(401, """{"error":{"code":"unauthorized","message":"session expired"}}"""))
        val e = assertThrows(ApiException::class.java) { runBlocking { api.account() } }
        assertTrue(e.isUnauthorized)
        assertEquals(listOf("nvs_secret"), unauthorized)
    }

    @Test
    fun `401 from login does not sign anybody out`() {
        server.enqueue(json(401, """{"error":{"code":"invalid_credentials","message":"wrong"}}"""))
        val e = assertThrows(ApiException::class.java) { runBlocking { api.login("a@example.com", "x".repeat(10), "c") } }
        assertEquals("invalid_credentials", e.code)
        assertTrue(unauthorized.isEmpty())
    }

    @Test
    fun `redirects are not followed so the token is never forwarded`() {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/elsewhere")))
        val e = assertThrows(ApiException::class.java) { runBlocking { api.account() } }
        assertEquals(302, e.status)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `unreadable success bodies are bad responses`() {
        server.enqueue(json(200, """{"devices": "nope"}"""))
        assertThrows(BadResponseException::class.java) { runBlocking { api.devices() } }
        server.enqueue(MockResponse().setResponseCode(200))
        assertThrows(BadResponseException::class.java) { runBlocking { api.account() } }
    }

    @Test
    fun `no api or no session fails before any request`() {
        root = null
        assertThrows(ApiNotConfiguredException::class.java) { runBlocking { api.servers() } }
        root = server.url("/")
        token = null
        assertThrows(NotSignedInException::class.java) { runBlocking { api.servers() } }
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `connection failures are network errors`() {
        server.shutdown()
        try {
            runBlocking { api.servers() }
            fail("expected NetworkException")
        } catch (_: NetworkException) {
        }
    }

    @Test
    fun `connection check goes without credentials`() = runBlocking {
        server.enqueue(json(200, """{"ip":"198.51.100.7","nover":true,"server_id":"dk-cph-1"}"""))
        val check = api.connectionCheck(HttpClients.check("NOVER-Android/test"), server.url("/v1/connection/check").toString())
        assertTrue(check.nover)
        assertEquals("dk-cph-1", check.serverId)
        val req = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertNull(req.getHeader("Authorization"))
        assertEquals("/v1/connection/check", req.path)
    }

    /**
     * Android forbids network I/O on the main thread. The check client keeps
     * no idle connections, so reading the answer to its end also closes the
     * socket; that must happen off the caller's thread.
     */
    @Test
    fun `no socket is closed on the calling thread`() = runBlocking {
        val closedOn = CopyOnWriteArrayList<String>()
        val sockets = object : SocketFactory() {
            override fun createSocket(): Socket = object : Socket() {
                override fun close() {
                    closedOn += Thread.currentThread().name
                    super.close()
                }
            }
            override fun createSocket(host: String?, port: Int): Socket = throw UnsupportedOperationException()
            override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
                throw UnsupportedOperationException()
            override fun createSocket(host: InetAddress?, port: Int): Socket = throw UnsupportedOperationException()
            override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
                throw UnsupportedOperationException()
        }
        val client = HttpClients.check("NOVER-Android/test").newBuilder().socketFactory(sockets).proxy(Proxy.NO_PROXY).build()
        server.enqueue(json(200, """{"ip":"198.51.100.7","nover":true,"server_id":"dk-cph-1"}"""))
        val caller = Executors.newSingleThreadExecutor { Thread(it, "caller") }.asCoroutineDispatcher()
        val check = caller.use { withContext(it) { api.connectionCheck(client, server.url("/v1/connection/check").toString()) } }
        assertTrue(check.nover)
        assertTrue("socket not closed", closedOn.isNotEmpty())
        // Coroutine debug mode appends " @coroutine#n" to the thread name.
        assertFalse("socket closed on the calling thread: $closedOn", closedOn.any { it.startsWith("caller") })
    }

    @Test
    fun `a check without an answer says where it stopped`() = runBlocking {
        val client = HttpClients.check("NOVER-Android/test").newBuilder()
            .readTimeout(300, TimeUnit.MILLISECONDS)
            .callTimeout(3, TimeUnit.SECONDS)
            .proxy(Proxy.NO_PROXY)
            .build()
        // Connected, but no answer comes back.
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val silent = assertThrows(CheckRequestException::class.java) {
            runBlocking { api.connectionCheck(client, server.url("/v1/connection/check").toString()) }
        }
        assertEquals(CheckStage.Response, silent.stage)

        // Nothing listens on the port.
        val closed = MockWebServer().apply { start() }
        val url = closed.url("/v1/connection/check").toString()
        closed.shutdown()
        val refused = assertThrows(CheckRequestException::class.java) {
            runBlocking { api.connectionCheck(client, url) }
        }
        assertEquals(CheckStage.Connect, refused.stage)

        // The name does not resolve (.invalid never does, RFC 6761).
        val unresolved = assertThrows(CheckRequestException::class.java) {
            runBlocking { api.connectionCheck(client, "https://nover-check.invalid/v1/connection/check") }
        }
        assertEquals(CheckStage.Dns, unresolved.stage)
    }

    @Test
    fun `retry-after parsing`() {
        assertEquals(30L, NoverApi.parseRetryAfter(" 30 "))
        assertNull(NoverApi.parseRetryAfter("-1"))
        assertNull(NoverApi.parseRetryAfter("Wed, 21 Oct 2026 07:28:00 GMT"))
        assertNull(NoverApi.parseRetryAfter(null))
    }
}
