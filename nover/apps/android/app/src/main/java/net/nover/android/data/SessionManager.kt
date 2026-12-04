package net.nover.android.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.nover.android.core.api.Device
import net.nover.android.core.api.Session
import net.nover.android.core.api.User
import net.nover.android.core.secure.SecretStore

/** This device's registration on the account. The private key is kept separately in the SecretStore. */
data class DeviceRecord(val id: String, val name: String, val publicKey: String)

sealed interface SessionState {
    data object SignedOut : SessionState
    data class SignedIn(val userId: String, val email: String, val device: DeviceRecord?) : SessionState
}

enum class SignOutReason { User, Expired, AccountDeleted, ApiChanged }

/**
 * The signed-in session and this device's registration. The session token
 * and the device private key live only in [store] (Android Keystore
 * AES-GCM); nothing here is ever logged.
 */
class SessionManager(private val store: SecretStore) {
    private val lock = Any()

    @Volatile
    private var token: String? = null

    private val _state = MutableStateFlow<SessionState>(SessionState.SignedOut)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    private val _lastSignOut = MutableStateFlow<SignOutReason?>(null)

    /** Why the user was last signed out, for a message on the sign-in screen. */
    val lastSignOut: StateFlow<SignOutReason?> = _lastSignOut.asStateFlow()

    init {
        synchronized(lock) {
            token = store.get(K_TOKEN)
            val userId = store.get(K_USER_ID)
            _state.value = if (token != null && userId != null) {
                SessionState.SignedIn(userId, store.get(K_EMAIL).orEmpty(), loadDevice(userId))
            } else {
                SessionState.SignedOut
            }
        }
    }

    fun token(): String? = token

    fun hasSession(): Boolean = token != null

    val device: DeviceRecord? get() = (state.value as? SessionState.SignedIn)?.device

    /** The device private key, only while signed in with a registered device. */
    fun privateKey(): String? = synchronized(lock) {
        if (device == null) null else store.get(K_DEVICE_PRIVATE_KEY)
    }

    fun signedIn(user: User, session: Session) {
        synchronized(lock) {
            if (store.get(K_DEVICE_USER_ID) != user.id) forgetDeviceLocked()
            store.put(K_TOKEN, session.token)
            store.put(K_USER_ID, user.id)
            store.put(K_EMAIL, user.email)
            token = session.token
            _lastSignOut.value = null
            _state.value = SessionState.SignedIn(user.id, user.email, loadDevice(user.id))
        }
    }

    fun updateEmail(email: String) {
        synchronized(lock) {
            val s = _state.value as? SessionState.SignedIn ?: return
            if (s.email == email) return
            store.put(K_EMAIL, email)
            _state.value = s.copy(email = email)
        }
    }

    fun setDevice(device: Device, privateKey: String) {
        synchronized(lock) {
            val s = _state.value as? SessionState.SignedIn ?: return
            store.put(K_DEVICE_PRIVATE_KEY, privateKey)
            store.put(K_DEVICE_ID, device.id)
            store.put(K_DEVICE_NAME, device.name)
            store.put(K_DEVICE_PUBLIC_KEY, device.publicKey)
            store.put(K_DEVICE_USER_ID, s.userId)
            _state.value = s.copy(device = DeviceRecord(device.id, device.name, device.publicKey))
        }
    }

    /** Forgets this device's registration and key (e.g. it was removed from the account). */
    fun clearDevice() {
        synchronized(lock) {
            forgetDeviceLocked()
            val s = _state.value as? SessionState.SignedIn ?: return
            _state.value = s.copy(device = null)
        }
    }

    /**
     * Signs out locally. With [forgetDevice] the device key is deleted too;
     * without it (session expired or revoked) the key stays, bound to this
     * user, so signing in again reuses the registered device.
     */
    fun signOut(reason: SignOutReason, forgetDevice: Boolean) {
        synchronized(lock) {
            store.put(K_TOKEN, null)
            store.put(K_USER_ID, null)
            store.put(K_EMAIL, null)
            token = null
            if (forgetDevice) forgetDeviceLocked()
            _lastSignOut.value = reason
            _state.value = SessionState.SignedOut
        }
    }

    /** From AuthInterceptor: [failedToken] got a 401. */
    fun onUnauthorized(failedToken: String) {
        synchronized(lock) {
            if (token != failedToken) return
        }
        signOut(SignOutReason.Expired, forgetDevice = false)
    }

    fun consumeSignOutReason() {
        _lastSignOut.value = null
    }

    private fun loadDevice(userId: String): DeviceRecord? {
        if (store.get(K_DEVICE_USER_ID) != userId) return null
        val id = store.get(K_DEVICE_ID) ?: return null
        val pub = store.get(K_DEVICE_PUBLIC_KEY) ?: return null
        if (store.get(K_DEVICE_PRIVATE_KEY) == null) return null
        return DeviceRecord(id, store.get(K_DEVICE_NAME).orEmpty(), pub)
    }

    private fun forgetDeviceLocked() {
        for (k in listOf(K_DEVICE_PRIVATE_KEY, K_DEVICE_ID, K_DEVICE_NAME, K_DEVICE_PUBLIC_KEY, K_DEVICE_USER_ID)) store.put(k, null)
    }

    private companion object {
        const val K_TOKEN = "session_token"
        const val K_USER_ID = "user_id"
        const val K_EMAIL = "email"
        const val K_DEVICE_ID = "device_id"
        const val K_DEVICE_NAME = "device_name"
        const val K_DEVICE_PUBLIC_KEY = "device_public_key"
        const val K_DEVICE_PRIVATE_KEY = "device_private_key"
        const val K_DEVICE_USER_ID = "device_user_id"
    }
}
