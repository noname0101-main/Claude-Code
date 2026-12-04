package net.nover.android.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import net.nover.android.core.api.Server
import net.nover.android.core.net.Endpoints
import net.nover.android.core.tunnel.TunnelSetup
import net.nover.android.data.api.NoverApi
import net.nover.android.engine.LatencyProber
import java.net.InetAddress

data class ServerListState(
    val servers: List<Server> = emptyList(),
    val updatedAt: String? = null,
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val error: Throwable? = null,
)

/**
 * The server list from `GET /v1/servers`, favourites, and latency measured
 * on this device with the engine's ProbeRTT (one NOVER handshake per
 * server). Probing only happens while the VPN is down ([vpnIdle]), because
 * the probe socket is not protected from the tunnel.
 */
class ServerRepository(
    private val api: NoverApi,
    private val prober: LatencyProber,
    private val session: SessionManager,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val vpnIdle: () -> Boolean,
    private val clock: () -> Long,
    private val resolver: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
) {
    private val _state = MutableStateFlow(ServerListState())
    val state: StateFlow<ServerListState> = _state.asStateFlow()

    private val _latency = MutableStateFlow<Map<String, Int>>(emptyMap())

    /** Milliseconds per server id; only servers whose last probe succeeded. */
    val latency: StateFlow<Map<String, Int>> = _latency.asStateFlow()

    private val _probing = MutableStateFlow(false)
    val probing: StateFlow<Boolean> = _probing.asStateFlow()

    private var probeJob: Job? = null
    private var lastProbeAt: Long? = null

    suspend fun refresh(): List<Server> {
        _state.update { it.copy(loading = true, error = null) }
        try {
            val response = api.servers()
            _state.value = ServerListState(response.servers, response.updatedAt, loaded = true)
            _latency.update { m -> m.filterKeys { id -> response.servers.any { it.id == id } } }
            return response.servers
        } catch (e: CancellationException) {
            _state.update { it.copy(loading = false) }
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(loading = false, error = e) }
            throw e
        }
    }

    /** Sets a favourite; the list updates at once and is reverted if the API refuses. */
    suspend fun setFavorite(serverId: String, favorite: Boolean) {
        val before = _state.value.servers
        _state.update { s -> s.copy(servers = s.servers.map { if (it.id == serverId) it.copy(favorite = favorite) else it }) }
        try {
            api.setFavorite(serverId, favorite)
        } catch (e: Exception) {
            _state.update { s -> s.copy(servers = before) }
            throw e
        }
    }

    /** Starts measuring latency to the online servers (at most every few minutes unless [force]). */
    fun probe(force: Boolean = false) {
        if (probeJob?.isActive == true || !vpnIdle()) return
        val last = lastProbeAt
        if (!force && last != null && clock() - last < PROBE_TTL_MS) return
        val key = session.privateKey() ?: return
        val targets = _state.value.servers.filter { it.isOnline && TunnelSetup.isValidKey(it.publicKey) }
        if (targets.isEmpty()) return
        probeJob = scope.launch {
            _probing.value = true
            try {
                val permits = Semaphore(PARALLEL_PROBES)
                coroutineScope {
                    for (server in targets) {
                        launch {
                            permits.withPermit {
                                if (!vpnIdle()) return@withPermit
                                val ms = measure(key, server)
                                _latency.update { if (ms != null) it + (server.id to ms) else it - server.id }
                            }
                        }
                    }
                }
                lastProbeAt = clock()
            } finally {
                _probing.value = false
            }
        }
    }

    /** Stops probing (the VPN is about to come up). Probes already in flight end within their timeout. */
    fun cancelProbe() {
        probeJob?.cancel()
    }

    fun clear() {
        cancelProbe()
        _state.value = ServerListState()
        _latency.value = emptyMap()
        lastProbeAt = null
    }

    private suspend fun measure(privateKey: String, server: Server): Int? = withContext(io) {
        val hp = Endpoints.parse(server.endpoint) ?: return@withContext null
        val ip = if (hp.isLiteral) {
            hp.host
        } else {
            val answer = try {
                resolver(hp.host)
            } catch (_: Exception) {
                emptyList()
            }
            Endpoints.choose(answer)?.let(Endpoints::ipText) ?: return@withContext null
        }
        try {
            prober.probeRtt(privateKey, server.publicKey, Endpoints.format(ip, hp.port), PROBE_TIMEOUT_MS)
        } catch (_: Exception) {
            null
        }
    }

    private companion object {
        const val PARALLEL_PROBES = 4
        const val PROBE_TIMEOUT_MS = 2_000
        const val PROBE_TTL_MS = 5 * 60_000L
    }
}
