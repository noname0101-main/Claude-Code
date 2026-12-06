package net.nover.android.ui.dashboard

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import net.nover.android.AppContainer
import net.nover.android.PreferredServer
import net.nover.android.core.api.Server
import net.nover.android.core.servers.ServerCatalog
import net.nover.android.core.servers.WorldMapLayout
import net.nover.android.core.tunnel.ServerRef
import net.nover.android.core.tunnel.VpnError
import net.nover.android.core.tunnel.VpnPhase
import net.nover.android.core.tunnel.VpnState
import net.nover.android.data.ApiEndpoint
import net.nover.android.data.DeviceSetup
import net.nover.android.data.ServerListState
import net.nover.android.data.SessionState

sealed interface DashboardNotice {
    data object PermissionDenied : DashboardNotice
    data class CannotConnect(val error: VpnError) : DashboardNotice
}

data class DashboardUi(
    val vpn: VpnState = VpnState(),
    /** The user's choice (also what always-on uses). */
    val selected: ServerRef? = null,
    /** Full data of [selected] from the server list, when loaded. */
    val selectedServer: Server? = null,
    val recommended: Server? = null,
    val latency: Map<String, Int> = emptyMap(),
    val servers: ServerListState = ServerListState(),
    /** Servers with an entered location, for the map. */
    val map: WorldMapLayout = WorldMapLayout(emptyList(), 0),
    val deviceSetup: DeviceSetup = DeviceSetup.Unknown,
    val hasDevice: Boolean = false,
    val endpoint: ApiEndpoint? = null,
    val notice: DashboardNotice? = null,
    /** Apps the running tunnel lets bypass it. */
    val excludedApps: Int = 0,
)

class DashboardViewModel(private val c: AppContainer) : ViewModel() {
    private val notice = MutableStateFlow<DashboardNotice?>(null)

    private val serverPart = combine(c.servers.state, c.servers.latency, c.prefs.selectedServer) { list, latency, selected ->
        Triple(list, latency, selected)
    }

    val ui: StateFlow<DashboardUi> = combine(
        c.vpn.state,
        serverPart,
        combine(c.auth.deviceSetup, c.session.state) { setup, session -> setup to ((session as? SessionState.SignedIn)?.device != null) },
        combine(c.apiConfig.endpoint, c.vpn.excludedApps) { endpoint, excluded -> endpoint to excluded.size },
        notice,
    ) { vpn, (list, latency, selected), (setup, hasDevice), (endpoint, excluded), notice ->
        DashboardUi(
            vpn = vpn,
            selected = selected,
            selectedServer = selected?.let { s -> list.servers.firstOrNull { it.id == s.id } },
            recommended = ServerCatalog.recommended(list.servers, latency),
            latency = latency,
            servers = list,
            map = WorldMapLayout.of(list.servers, latency),
            deviceSetup = setup,
            hasDevice = hasDevice,
            endpoint = endpoint,
            notice = notice,
            excludedApps = excluded,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DashboardUi())

    init {
        refresh()
        if (c.session.device == null && c.auth.deviceSetup.value !is DeviceSetup.InProgress) retryDevice()
        // Measure latency again whenever the VPN goes down (probes need it down).
        viewModelScope.launch {
            c.vpn.state.map { it.phase }.distinctUntilChanged().collect { phase ->
                if (phase == VpnPhase.Disconnected) c.servers.probe()
            }
        }
    }

    fun refresh() {
        viewModelScope.launch {
            try {
                c.servers.refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Shown from ServerListState.error.
            }
            c.servers.probe()
        }
    }

    fun consentIntent(): Intent? = c.vpn.consentIntent()

    /** Connects to the selected server, or the recommended one. */
    fun connect() {
        notice.value = null
        viewModelScope.launch {
            when (val p = c.preferredServer()) {
                is PreferredServer.Found -> c.vpn.connect(p.server)
                is PreferredServer.Unavailable -> notice.value = DashboardNotice.CannotConnect(p.error)
            }
        }
    }

    fun disconnect() = c.vpn.disconnect()

    fun retryDevice() {
        viewModelScope.launch { c.auth.ensureDevice() }
    }

    fun use(server: Server) {
        val ref = ServerRef.of(server)
        c.prefs.setSelectedServer(ref)
        if (c.vpn.state.value.phase == VpnPhase.Connected) c.vpn.connect(ref)
    }

    fun onPermissionDenied() {
        notice.value = DashboardNotice.PermissionDenied
    }

    fun dismissNotice() {
        notice.value = null
    }

    /** True once per app start when auto-connect is on and nothing is running. */
    fun takeAutoConnect(): Boolean {
        if (!c.consumeAutoConnect()) return false
        return c.session.device != null && !c.vpn.state.value.isBusy
    }

    /** True for a recent Connect from the tile or widget, when nothing is running. */
    fun takeConnectRequest(): Boolean {
        if (!c.consumeConnectRequest()) return false
        return c.session.device != null && !c.vpn.state.value.isBusy
    }

    /** Whether to ask for the notification permission now (Android 13+, asked once). */
    fun takeNotificationPermissionRequest(): Boolean {
        if (c.prefs.notificationPermissionRequested) return false
        c.prefs.notificationPermissionRequested = true
        return true
    }
}
