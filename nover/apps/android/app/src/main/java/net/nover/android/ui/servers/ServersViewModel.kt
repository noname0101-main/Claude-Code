package net.nover.android.ui.servers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import net.nover.android.AppContainer
import net.nover.android.core.api.Server
import net.nover.android.core.servers.CountryGroup
import net.nover.android.core.servers.ServerCatalog
import net.nover.android.core.servers.WorldMapLayout
import net.nover.android.core.tunnel.ServerRef
import net.nover.android.core.tunnel.VpnPhase
import net.nover.android.core.tunnel.VpnState

data class ServersUi(
    val query: String = "",
    val groups: List<CountryGroup> = emptyList(),
    val favorites: List<Server> = emptyList(),
    val recommended: Server? = null,
    val latency: Map<String, Int> = emptyMap(),
    val selectedId: String? = null,
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val error: Throwable? = null,
    val probing: Boolean = false,
    val vpnActive: Boolean = false,
    val actionError: Throwable? = null,
    /** Servers with an entered location, for the map. */
    val map: WorldMapLayout = WorldMapLayout(emptyList(), 0),
    val vpn: VpnState = VpnState(),
)

class ServersViewModel(private val c: AppContainer) : ViewModel() {
    private val query = MutableStateFlow("")
    private val actionError = MutableStateFlow<Throwable?>(null)

    private val status = combine(c.servers.probing, c.vpn.state, actionError) { probing, vpn, err -> Triple(probing, vpn, err) }

    val ui: StateFlow<ServersUi> = combine(c.servers.state, c.servers.latency, c.prefs.selectedServer, query, status) { list, latency, selected, q, (probing, vpn, err) ->
        ServersUi(
            query = q,
            groups = ServerCatalog.group(list.servers, q),
            favorites = list.servers.filter { it.favorite && ServerCatalog.matches(it, q) },
            recommended = ServerCatalog.recommended(list.servers, latency),
            latency = latency,
            selectedId = selected?.id,
            loading = list.loading,
            loaded = list.loaded,
            error = list.error,
            probing = probing,
            vpnActive = vpn.isBusy,
            actionError = err,
            map = WorldMapLayout.of(list.servers, latency),
            vpn = vpn,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), ServersUi())

    init {
        if (!c.servers.state.value.loaded) refresh() else c.servers.probe()
    }

    fun onQuery(q: String) {
        query.value = q
    }

    fun refresh(forceProbe: Boolean = false) {
        viewModelScope.launch {
            try {
                c.servers.refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Shown from the list state.
            }
            c.servers.probe(force = forceProbe)
        }
    }

    /** Selects [server]; while connected (or connecting) the VPN moves to it. */
    fun select(server: Server) {
        val ref = ServerRef.of(server)
        c.prefs.setSelectedServer(ref)
        val phase = c.vpn.state.value.phase
        if ((phase == VpnPhase.Connected || phase == VpnPhase.Connecting || phase == VpnPhase.Reconnecting) && c.vpn.state.value.server?.id != server.id) {
            c.vpn.connect(ref)
        }
    }

    fun toggleFavorite(server: Server) {
        actionError.value = null
        viewModelScope.launch {
            try {
                c.servers.setFavorite(server.id, !server.favorite)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                actionError.value = e
            }
        }
    }

    fun dismissError() {
        actionError.value = null
    }
}
