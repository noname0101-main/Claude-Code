package net.nover.android.data

import net.nover.android.core.api.Device
import net.nover.android.core.api.Session
import net.nover.android.core.api.User
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionManagerTest {
    private val store = MemorySecretStore()
    private val alice = User("u-alice", "alice@example.com")
    private val bob = User("u-bob", "bob@example.com")

    private fun signedInWithDevice(): SessionManager = SessionManager(store).apply {
        signedIn(alice, Session("nvs_alice"))
        setDevice(Device("d-1", "Pixel 8", "android", TEST_PUBLIC_KEY), "PRIVATE-KEY")
    }

    @Test
    fun `starts signed out with an empty store`() {
        val s = SessionManager(store)
        assertEquals(SessionState.SignedOut, s.state.value)
        assertNull(s.token())
        assertFalse(s.hasSession())
        assertNull(s.privateKey())
    }

    @Test
    fun `session and device survive a restart`() {
        signedInWithDevice()
        val restored = SessionManager(store)
        val state = restored.state.value as SessionState.SignedIn
        assertEquals("u-alice", state.userId)
        assertEquals("alice@example.com", state.email)
        assertEquals(DeviceRecord("d-1", "Pixel 8", TEST_PUBLIC_KEY), state.device)
        assertEquals("nvs_alice", restored.token())
        assertEquals("PRIVATE-KEY", restored.privateKey())
    }

    @Test
    fun `a device without its private key is not usable`() {
        signedInWithDevice()
        store.put("device_private_key", null)
        val restored = SessionManager(store)
        assertNull(restored.device)
        assertNull(restored.privateKey())
    }

    @Test
    fun `401 with a stale token is ignored`() {
        val s = signedInWithDevice()
        s.onUnauthorized("nvs_old")
        assertTrue(s.hasSession())
        assertNull(s.lastSignOut.value)
    }

    @Test
    fun `401 with the current token signs out but keeps the device for this user`() {
        val s = signedInWithDevice()
        s.onUnauthorized("nvs_alice")
        assertEquals(SessionState.SignedOut, s.state.value)
        assertEquals(SignOutReason.Expired, s.lastSignOut.value)
        assertNull(store.get("session_token"))
        assertNull(s.privateKey())
        assertEquals("PRIVATE-KEY", store.get("device_private_key"))

        s.signedIn(alice, Session("nvs_alice_2"))
        assertEquals("d-1", s.device?.id)
        assertEquals("PRIVATE-KEY", s.privateKey())
        assertNull(s.lastSignOut.value)
    }

    @Test
    fun `another user signing in never inherits the device key`() {
        val s = signedInWithDevice()
        s.signOut(SignOutReason.Expired, forgetDevice = false)
        s.signedIn(bob, Session("nvs_bob"))
        assertNull(s.device)
        assertNull(s.privateKey())
        assertNull(store.get("device_private_key"))
        assertNull(store.get("device_id"))
    }

    @Test
    fun `user sign-out wipes token and device key`() {
        val s = signedInWithDevice()
        s.signOut(SignOutReason.User, forgetDevice = true)
        assertEquals(SessionState.SignedOut, s.state.value)
        assertTrue(store.values.isEmpty())
        assertEquals(SignOutReason.User, s.lastSignOut.value)
        s.consumeSignOutReason()
        assertNull(s.lastSignOut.value)
    }

    @Test
    fun `clearing the device keeps the session`() {
        val s = signedInWithDevice()
        s.clearDevice()
        assertTrue(s.hasSession())
        assertNull(s.device)
        assertNull(store.get("device_private_key"))
    }

    @Test
    fun `email updates are stored`() {
        val s = signedInWithDevice()
        s.updateEmail("new@example.com")
        assertEquals("new@example.com", (SessionManager(store).state.value as SessionState.SignedIn).email)
    }
}
