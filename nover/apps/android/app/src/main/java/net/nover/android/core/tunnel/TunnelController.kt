package net.nover.android.core.tunnel

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.nover.android.core.api.ApiException
import net.nover.android.core.api.ApiNotConfiguredException
import net.nover.android.core.api.BadResponseException
import net.nover.android.core.api.ConnectionCheck
import net.nover.android.core.api.NotSignedInException
import net.nover.android.core.api.TunnelConfig
import java.io.IOException

/** A running engine tunnel (net.nover.engine.mobile.Tunnel behind an interface). */
interface EngineTunnel {
    /** Current engine status; throws if the engine cannot be queried. */
    fun status(): EngineStatus

    /** The underlying network changed: re-validate the session now. */
    fun networkChanged()
}

/** A failure with a specific, user-presentable reason. */
class TunnelFailure(val error: VpnError, cause: Throwable? = null) : Exception(error.toString(), cause)

/**
 * What the controller needs from Android. Implemented by the VpnService
 * (AndroidTunnelPlatform); faked in unit tests.
 */
interface TunnelPlatform {
    /** `GET /v1/devices/{id}/config?server_id=…`, validated (see TunnelSetup.validate). */
    suspend fun fetchConfig(server: ServerRef): TunnelConfig

    /** Resolves the endpoint host to "ip:port"; called before the VPN interface exists. */
    suspend fun resolveEndpoint(endpoint: String): String

    /**
     * Establishes the VPN interface for [config] (replacing any earlier one)
     * and starts the engine on it. Blocking.
     */
    fun startTunnel(config: TunnelConfig, resolvedEndpoint: String, server: ServerRef): EngineTunnel

    /** `GET check_url`, sent through the tunnel. */
    suspend fun check(checkUrl: String): ConnectionCheck

    /** Stops the engine, which closes its interface; releases what [startTunnel] set up. Blocking. */
    fun stopTunnel(tunnel: EngineTunnel)
}

data class TunnelTiming(
    val pollIntervalMs: Long = 1_000,
    /** Initial NOVER handshake must complete within this time. */
    val handshakeTimeoutMs: Long = 30_000,
    /** Connection check: attempts and the pause between them (docs/API.md: 3 × 5 s). */
    val checkAttempts: Int = 3,
    val checkRetryDelayMs: Long = 5_000,
    /** Engine "not connected" for longer than this after being connected → Reconnecting. */
    val lossGraceMs: Long = 30_000,
    /** Reconnecting for this long → Error. */
    val giveUpMs: Long = 120_000,
)

/**
 * The connection state machine shared by NoverVpnService:
 *
 * Connecting: fetch config → resolve endpoint → interface + engine →
 * wait for the NOVER handshake → connection check through the tunnel
 * (3 attempts, 5 s apart) → Connected. Any failure → Error (tunnel torn down).
 *
 * Connected: poll the engine every second; not connected for > 30 s →
 * Reconnecting (engine keeps retrying); session back → check again →
 * Connected; still down 2 min later → Error.
 *
 * Not thread-safe: call every method from [scope]'s (single) thread.
 * [blockingDispatcher] runs the platform's blocking calls.
 */
class TunnelController(
    private val scope: CoroutineScope,
    private val platform: TunnelPlatform,
    private val blockingDispatcher: CoroutineDispatcher,
    private val clock: () -> Long,
    private val timing: TunnelTiming = TunnelTiming(),
) {
    private val _state = MutableStateFlow(VpnState())
    val state: StateFlow<VpnState> = _state.asStateFlow()

    private var job: Job? = null
    private var generation = 0L
    @Volatile
    private var tunnel: EngineTunnel? = null

    /** Connects to [server], replacing the current connection (if it is healthy, without a gap). */
    fun connect(server: ServerRef) {
        val previous = job
        previous?.cancel()
        val handover = _state.value.phase == VpnPhase.Connected && tunnel != null
        val gen = ++generation
        _state.value = VpnState(phase = VpnPhase.Connecting, server = server)
        job = scope.launch {
            previous?.join()
            if (!handover) stopTunnel()
            runSession(gen, server)
        }
    }

    /** Disconnects; from Error it just clears the error. */
    fun disconnect() {
        val previous = job
        val running = previous?.isActive == true
        previous?.cancel()
        val gen = ++generation
        if (!running && tunnel == null) {
            _state.value = VpnState()
            return
        }
        _state.value = _state.value.copy(phase = VpnPhase.Disconnecting, error = null, throughput = null)
        job = scope.launch {
            previous?.join()
            stopTunnel()
            if (gen == generation) _state.value = VpnState()
        }
    }

    /** Ends the connection with [error] (e.g. VpnService.onRevoke). */
    fun fail(error: VpnError, server: ServerRef? = _state.value.server) {
        val previous = job
        previous?.cancel()
        val gen = ++generation
        job = scope.launch {
            previous?.join()
            stopTunnel()
            if (gen == generation) _state.value = VpnState(phase = VpnPhase.Error, server = server, error = error)
        }
    }

    /** The underlying network changed (Wi-Fi ↔ mobile data). */
    fun networkChanged() {
        try {
            tunnel?.networkChanged()
        } catch (_: Exception) {
            // The status poll notices a dead engine.
        }
    }

    /** Stops everything immediately (service destroyed). Blocks while the engine stops. */
    fun shutdown() {
        job?.cancel()
        job = null
        generation++
        val t = tunnel
        tunnel = null
        if (t != null) platform.stopTunnel(t)
        if (_state.value.phase != VpnPhase.Error) _state.value = VpnState()
    }

    private suspend fun runSession(gen: Long, server: ServerRef) {
        try {
            val config = platform.fetchConfig(server)
            val endpoint = platform.resolveEndpoint(config.server.endpoint)
            val old = tunnel
            tunnel = null
            val fresh = try {
                // Recorded inside the non-cancellable block: withContext drops
                // its result if this job is cancelled meanwhile, and the
                // running tunnel must still be found (and stopped) later.
                blocking { platform.startTunnel(config, endpoint, server).also { tunnel = it } }
            } finally {
                // The new interface replaces the old one first, so a server
                // switch while connected leaves no unprotected gap.
                if (old != null) blocking { platform.stopTunnel(old) }
            }
            currentCoroutineContext().ensureActive()
            publish(gen) { it.copy(tunnelAddresses = config.addresses) }

            awaitHandshake(gen, fresh)
            val exitIp = verify(config.checkUrl, server.id)
            publish(gen) {
                it.copy(phase = VpnPhase.Connected, connectedSince = clock(), exitIp = exitIp, error = null)
            }
            monitor(gen, fresh, config, server)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            stopTunnel()
            publish(gen) { VpnState(phase = VpnPhase.Error, server = server, error = e.toVpnError()) }
        }
    }

    private suspend fun awaitHandshake(gen: Long, t: EngineTunnel) {
        val deadline = clock() + timing.handshakeTimeoutMs
        while (true) {
            val st = readStatus(t)
            publishCounters(gen, st)
            if (st.connected) return
            if (clock() >= deadline) throw TunnelFailure(VpnError.HandshakeTimeout)
            delay(timing.pollIntervalMs)
        }
    }

    /**
     * Runs the connection check; returns the exit IP or throws
     * VerificationFailed with the reason the last attempt failed.
     */
    private suspend fun verify(checkUrl: String, serverId: String): String? {
        var last: CheckFailure? = null
        repeat(timing.checkAttempts) { attempt ->
            if (attempt > 0) delay(timing.checkRetryDelayMs)
            val outcome = try {
                ConnectionVerifier.evaluate(platform.check(checkUrl), serverId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CheckOutcome.Failed(ConnectionVerifier.failure(e))
            }
            if (outcome is CheckOutcome.Verified) return outcome.exitIp
            last = outcome.failure
        }
        throw TunnelFailure(VpnError.VerificationFailed(last))
    }

    private suspend fun monitor(gen: Long, t: EngineTunnel, config: TunnelConfig, server: ServerRef) {
        val link = LinkMonitor(timing.lossGraceMs, timing.giveUpMs)
        val meter = ThroughputMeter()
        while (true) {
            delay(timing.pollIntervalMs)
            val st = readStatus(t)
            val speed = meter.sample(clock(), st.rxBytes, st.txBytes)
            publish(gen) {
                it.copy(rxBytes = st.rxBytes, txBytes = st.txBytes, throughput = if (it.phase == VpnPhase.Connected) speed else null)
            }
            when (link.sample(clock(), st.connected)) {
                LinkEvent.None -> Unit
                LinkEvent.Lost -> {
                    publish(gen) { it.copy(phase = VpnPhase.Reconnecting, throughput = null) }
                    networkChanged()
                }
                LinkEvent.Restored -> {
                    val exitIp = verify(config.checkUrl, server.id)
                    publish(gen) { it.copy(phase = VpnPhase.Connected, exitIp = exitIp, error = null) }
                }
                LinkEvent.GiveUp -> throw TunnelFailure(VpnError.ConnectionLost)
            }
        }
    }

    private fun readStatus(t: EngineTunnel): EngineStatus = try {
        t.status()
    } catch (_: Exception) {
        EngineStatus.Unknown
    }

    private fun publishCounters(gen: Long, st: EngineStatus) =
        publish(gen) { it.copy(rxBytes = st.rxBytes, txBytes = st.txBytes) }

    private inline fun publish(gen: Long, update: (VpnState) -> VpnState) {
        if (gen == generation) _state.value = update(_state.value)
    }

    private suspend fun stopTunnel() {
        val t = tunnel ?: return
        tunnel = null
        blocking { platform.stopTunnel(t) }
    }

    private suspend fun <T> blocking(block: () -> T): T =
        withContext(NonCancellable + blockingDispatcher) { block() }
}

/** Maps a failure to the reason shown to the user. */
fun Throwable.toVpnError(): VpnError = when (this) {
    is TunnelFailure -> error
    is ApiException -> VpnError.Api(status, code, serverMessage, retryAfterSeconds)
    is ApiNotConfiguredException -> VpnError.ApiNotConfigured
    is NotSignedInException -> VpnError.NotSignedIn
    is BadResponseException -> VpnError.InvalidConfig
    is IOException -> VpnError.Network
    else -> VpnError.EngineFailed(javaClass.simpleName)
}
