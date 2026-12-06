package net.nover.android.data

import kotlinx.coroutines.runBlocking
import net.nover.android.core.api.ApiException
import net.nover.android.core.api.NotSignedInException
import net.nover.android.core.api.Session
import net.nover.android.core.api.User
import net.nover.android.data.api.AuthInterceptor
import net.nover.android.data.api.HttpClients
import net.nover.android.data.api.NoverApi
import net.nover.android.engine.DeviceKeyPair
import net.nover.android.engine.KeyPairGenerator
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class AuthRepositoryTest {
    private class Routes : Dispatcher() {
        val handlers = mutableMapOf<String, () -> MockResponse>()
        val seen = CopyOnWriteArrayList<String>()
        val bodies = CopyOnWriteArrayList<String>()

        override fun dispatch(request: RecordedRequest): MockResponse {
            val key = "${request.method} ${request.path}"
            seen += key
            bodies += request.body.readUtf8()
            return handlers[key]?.invoke()
                ?: MockResponse().setResponseCode(404).setBody("""{"error":{"code":"not_found","message":"$key"}}""")
        }
    }

    private val routes = Routes()
    private val server = MockWebServer().apply { dispatcher = routes }
    private val store = MemorySecretStore()
    private lateinit var session: SessionManager
    private lateinit var api: NoverApi
    private var generated = 0
    private val keys = KeyPairGenerator {
        generated++
        DeviceKeyPair("PRIVATE-$generated", if (generated == 1) TEST_PUBLIC_KEY else TEST_PUBLIC_KEY_2)
    }

    private fun json(code: Int, body: String) = { MockResponse().setResponseCode(code).setBody(body) }
    private val noContent = { MockResponse().setResponseCode(204) }

    @Before
    fun setUp() {
        server.start()
        session = SessionManager(store)
        val client = HttpClients.api(AuthInterceptor({ session.token() }, session::onUnauthorized), "test")
        api = NoverApi(client, { server.url("/") }, session::hasSession)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun repo(scope: kotlinx.coroutines.CoroutineScope) =
        AuthRepository(api, session, keys, deviceName = "Pixel 8", clientName = "Pixel 8 (Android)", scope = scope)

    @Test
    fun `first sign-in registers this device and stores the key`() = runBlocking {
        routes.handlers["POST /v1/auth/login"] = json(200, authJson())
        routes.handlers["POST /v1/devices"] = json(201, deviceJson("d-1", TEST_PUBLIC_KEY))
        val auth = repo(this)

        auth.login("user@example.com", "correct horse battery").join()

        assertEquals(DeviceSetup.Ready, auth.deviceSetup.value)
        assertEquals(listOf("POST /v1/auth/login", "POST /v1/devices"), routes.seen)
        assertEquals("""{"name":"Pixel 8","platform":"android","public_key":"$TEST_PUBLIC_KEY"}""", routes.bodies[1])
        assertEquals("d-1", session.device?.id)
        assertEquals("PRIVATE-1", session.privateKey())
        assertEquals("nvs_token_1", store.get("session_token"))
        // The private key never leaves the device.
        assertTrue(routes.bodies.none { it.contains("PRIVATE") })
    }

    @Test
    fun `register signs in and registers the device`() = runBlocking {
        routes.handlers["POST /v1/auth/register"] = json(201, authJson())
        routes.handlers["POST /v1/devices"] = json(201, deviceJson("d-1", TEST_PUBLIC_KEY))
        val auth = repo(this)
        auth.register("user@example.com", "correct horse battery").join()
        assertEquals(DeviceSetup.Ready, auth.deviceSetup.value)
        assertTrue(session.state.value is SessionState.SignedIn)
    }

    @Test
    fun `device limit leaves the user signed in without a device`() = runBlocking {
        routes.handlers["POST /v1/auth/login"] = json(200, authJson())
        routes.handlers["POST /v1/devices"] = json(403, """{"error":{"code":"device_limit","message":"limit"}}""")
        val auth = repo(this)

        auth.login("user@example.com", "correct horse battery").join()

        val setup = auth.deviceSetup.value as DeviceSetup.Failed
        assertEquals("device_limit", (setup.error as ApiException).code)
        assertTrue(session.hasSession())
        assertNull(session.device)
        assertNull(store.get("device_private_key"))
    }

    @Test
    fun `wrong password throws and stores nothing`() {
        routes.handlers["POST /v1/auth/login"] = json(401, """{"error":{"code":"invalid_credentials","message":"no"}}""")
        val e = runBlocking {
            try {
                repo(this).login("user@example.com", "wrong password")
                null
            } catch (e: ApiException) {
                e
            }
        }
        assertEquals("invalid_credentials", e?.code)
        assertFalse(session.hasSession())
        assertTrue(store.values.isEmpty())
    }

    @Test
    fun `signing in again reuses the registered device`() = runBlocking {
        routes.handlers["POST /v1/auth/login"] = json(200, authJson())
        routes.handlers["POST /v1/devices"] = json(201, deviceJson("d-1", TEST_PUBLIC_KEY))
        val auth = repo(this)
        auth.login("user@example.com", "correct horse battery").join()
        session.onUnauthorized("nvs_token_1") // session expired; key kept for this user
        routes.seen.clear()

        routes.handlers["GET /v1/devices"] = json(200, """{"devices":[${deviceJson("d-1", TEST_PUBLIC_KEY)}]}""")
        auth.login("user@example.com", "correct horse battery").join()

        assertEquals(DeviceSetup.Ready, auth.deviceSetup.value)
        assertEquals(listOf("POST /v1/auth/login", "GET /v1/devices"), routes.seen)
        assertEquals(1, generated)
        assertEquals("PRIVATE-1", session.privateKey())
    }

    @Test
    fun `a device removed elsewhere is registered again with a new key`() = runBlocking {
        routes.handlers["POST /v1/auth/login"] = json(200, authJson())
        routes.handlers["POST /v1/devices"] = json(201, deviceJson("d-1", TEST_PUBLIC_KEY))
        val auth = repo(this)
        auth.login("user@example.com", "correct horse battery").join()

        routes.handlers["GET /v1/devices"] = json(200, """{"devices":[]}""")
        routes.handlers["POST /v1/devices"] = json(201, deviceJson("d-2", TEST_PUBLIC_KEY_2))
        assertEquals(DeviceSetup.Ready, auth.ensureDevice())

        assertEquals("d-2", session.device?.id)
        assertEquals("PRIVATE-2", session.privateKey())
        assertEquals(2, generated)
    }

    @Test
    fun `offline check keeps the stored device`() = runBlocking {
        routes.handlers["POST /v1/auth/login"] = json(200, authJson())
        routes.handlers["POST /v1/devices"] = json(201, deviceJson("d-1", TEST_PUBLIC_KEY))
        val auth = repo(this)
        auth.login("user@example.com", "correct horse battery").join()

        routes.handlers["GET /v1/devices"] = { MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST) }
        assertEquals(DeviceSetup.Ready, auth.ensureDevice())
        assertEquals("d-1", session.device?.id)
        assertEquals(1, generated)
    }

    @Test
    fun `device setup needs a session`() = runBlocking {
        val setup = repo(this).ensureDevice()
        assertTrue((setup as DeviceSetup.Failed).error is NotSignedInException)
    }

    @Test
    fun `sign-out removes the device, revokes the session and wipes local secrets even if the server fails`() = runBlocking {
        routes.handlers["POST /v1/auth/login"] = json(200, authJson())
        routes.handlers["POST /v1/devices"] = json(201, deviceJson("d-1", TEST_PUBLIC_KEY))
        val auth = repo(this)
        auth.login("user@example.com", "correct horse battery").join()
        routes.seen.clear()

        routes.handlers["DELETE /v1/devices/d-1"] = noContent
        routes.handlers["POST /v1/auth/logout"] = json(500, """{"error":{"code":"internal","message":""}}""")
        auth.signOut()

        assertEquals(listOf("DELETE /v1/devices/d-1", "POST /v1/auth/logout"), routes.seen)
        assertEquals(SessionState.SignedOut, session.state.value)
        assertEquals(SignOutReason.User, session.lastSignOut.value)
        assertEquals(DeviceSetup.Unknown, auth.deviceSetup.value)
        assertTrue(store.values.isEmpty())
    }

    @Test
    fun `password reset calls`() = runBlocking {
        routes.handlers["POST /v1/auth/password-reset/request"] = { MockResponse().setResponseCode(202) }
        routes.handlers["POST /v1/auth/password-reset/confirm"] = noContent
        val auth = repo(this)
        auth.requestPasswordReset("user@example.com")
        auth.confirmPasswordReset("user@example.com", "ABCDE12345", "new password 123")
        assertEquals("""{"email":"user@example.com"}""", routes.bodies[0])
        assertEquals("""{"email":"user@example.com","code":"ABCDE12345","new_password":"new password 123"}""", routes.bodies[1])
    }

    @Test
    fun `an expired session during device setup signs out locally`() = runBlocking {
        session.signedIn(User("u-1", "user@example.com"), Session("nvs_token_1"))
        routes.handlers["POST /v1/devices"] = json(401, """{"error":{"code":"unauthorized","message":""}}""")
        val setup = repo(this).ensureDevice()
        assertTrue(setup is DeviceSetup.Failed)
        assertEquals(SessionState.SignedOut, session.state.value)
        assertEquals(SignOutReason.Expired, session.lastSignOut.value)
    }
}
