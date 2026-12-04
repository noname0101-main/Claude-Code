package net.nover.android

import android.app.Application
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.nover.android.core.servers.ServerCatalog
import net.nover.android.core.text.Validation
import net.nover.android.core.tunnel.ServerRef
import net.nover.android.core.tunnel.VpnError
import net.nover.android.core.tunnel.toVpnError
import net.nover.android.data.AccountRepository
import net.nover.android.data.ApiConfig
import net.nover.android.data.AppPreferences
import net.nover.android.data.AuthRepository
import net.nover.android.data.KeystoreSecretStore
import net.nover.android.data.ServerRepository
import net.nover.android.data.SessionManager
import net.nover.android.data.SessionState
import net.nover.android.data.SignOutReason
import net.nover.android.data.api.AuthInterceptor
import net.nover.android.data.api.HttpClients
import net.nover.android.data.api.NoverApi
import net.nover.android.engine.GoEngine
import net.nover.android.engine.NoverEngine
import net.nover.android.vpn.VpnController
import okhttp3.OkHttpClient

sealed interface PreferredServer {
    data class Found(val server: ServerRef) : PreferredServer
    data class Unavailable(val error: VpnError) : PreferredServer
}

/** Manual dependency container, one per process (NoverApplication). */
class AppContainer(app: Application) {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val prefs = AppPreferences(app)
    val apiConfig = ApiConfig(BuildConfig.API_BASE_URL, BuildConfig.DEBUG, prefs, appScope)
    val session = SessionManager(KeystoreSecretStore(app))

    private val userAgent = "NOVER-Android/${BuildConfig.VERSION_NAME}"
    private val apiClient: OkHttpClient = HttpClients.api(
        AuthInterceptor(token = { session.token() }, onUnauthorized = { session.onUnauthorized(it) }),
        userAgent,
    )
    val checkClient: OkHttpClient = HttpClients.check(userAgent)
    val api: NoverApi = NoverApi(apiClient, baseUrl = { apiConfig.root() }, hasSession = { session.hasSession() })

    val engine: NoverEngine = GoEngine()
    val vpn = VpnController(app)

    val auth = AuthRepository(
        api = api,
        session = session,
        keys = engine,
        deviceName = Validation.clientName(Build.MODEL),
        clientName = Validation.clientName("${Build.MODEL} (Android)"),
        scope = appScope,
    )
    val account = AccountRepository(api, session)
    val servers = ServerRepository(
        api = api,
        prober = engine,
        session = session,
        scope = appScope,
        io = Dispatchers.IO,
        vpnIdle = { !vpn.state.value.isBusy },
        clock = SystemClock::elapsedRealtime,
    )

    /** A one-off message for the sign-in screen (e.g. after a password reset). */
    val authNotice = MutableStateFlow<Int?>(null)

    /** Auto-connect runs once per app start (Settings → Auto-connect). */
    var autoConnectPending: Boolean = prefs.autoConnect.value
        private set

    fun consumeAutoConnect(): Boolean = autoConnectPending.also { autoConnectPending = false }

    init {
        // Signed out for any reason: no tunnel and no data of that account.
        appScope.launch {
            session.state.map { it is SessionState.SignedIn }.distinctUntilChanged().drop(1).collect { signedIn ->
                if (!signedIn) {
                    vpn.disconnect()
                    servers.clear()
                    auth.onSignedOut()
                }
            }
        }
        // Pooled API connections belong to the route they were opened on
        // (inside or outside the tunnel): drop them whenever that changes.
        appScope.launch {
            vpn.state.map { it.phase }.distinctUntilChanged().collect {
                withContext(Dispatchers.IO) { apiClient.connectionPool.evictAll() }
            }
        }
        // Another API (developer setting): the session and device belong to the old one.
        appScope.launch {
            apiConfig.endpoint.map { it.root }.distinctUntilChanged().drop(1).collect {
                if (session.hasSession()) session.signOut(SignOutReason.ApiChanged, forgetDevice = true)
            }
        }
    }

    /** The server to connect to without a choice by the user: the selected one, else the recommended one. */
    suspend fun preferredServer(): PreferredServer {
        if (apiConfig.root() == null) return PreferredServer.Unavailable(VpnError.ApiNotConfigured)
        if (!session.hasSession()) return PreferredServer.Unavailable(VpnError.NotSignedIn)
        if (session.device == null) return PreferredServer.Unavailable(VpnError.DeviceNotRegistered)
        prefs.selectedServer.value?.let { return PreferredServer.Found(it) }
        val list = servers.state.value.servers.ifEmpty {
            try {
                servers.refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return PreferredServer.Unavailable(e.toVpnError())
            }
        }
        val best = ServerCatalog.recommended(list, servers.latency.value)
            ?: return PreferredServer.Unavailable(VpnError.NoServer)
        return PreferredServer.Found(ServerRef.of(best))
    }
}
