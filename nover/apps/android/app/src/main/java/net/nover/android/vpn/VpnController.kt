package net.nover.android.vpn

import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.nover.android.core.tunnel.ServerRef
import net.nover.android.core.tunnel.VpnError
import net.nover.android.core.tunnel.VpnPhase
import net.nover.android.core.tunnel.VpnState

/** What Android reports about always-on / lockdown for this app (API 29+, while the service runs). */
data class SystemVpnFlags(val alwaysOn: Boolean, val lockdown: Boolean)

/** The running NoverVpnService, as seen by [VpnController]. */
interface VpnServiceHandle {
    fun connect(server: ServerRef)
    fun disconnect()
}

/**
 * The app-wide view of the VPN for the UI. The state is published by
 * NoverVpnService's TunnelController; commands go to the service. Call from
 * the main thread.
 */
class VpnController(private val context: Context) {
    private val _state = MutableStateFlow(VpnState())
    val state: StateFlow<VpnState> = _state.asStateFlow()

    private val _systemFlags = MutableStateFlow<SystemVpnFlags?>(null)
    val systemFlags: StateFlow<SystemVpnFlags?> = _systemFlags.asStateFlow()

    private val _excludedApps = MutableStateFlow<List<String>>(emptyList())

    /** Apps the running tunnel lets bypass it (split tunnelling); empty without a tunnel. */
    val excludedApps: StateFlow<List<String>> = _excludedApps.asStateFlow()

    private var service: VpnServiceHandle? = null

    /** The intent for the system VPN consent dialog, or null when consent was already given. */
    fun consentIntent(): Intent? = VpnService.prepare(context)

    /**
     * Returns false when Android refused to start the service (from the
     * background). With [reportRefusal] that shows as an error; without, the
     * state stays as it was and the caller opens the app instead.
     */
    fun connect(server: ServerRef, reportRefusal: Boolean = true): Boolean {
        val running = service
        if (running != null) {
            running.connect(server)
            return true
        }
        return try {
            ContextCompat.startForegroundService(context, NoverVpnService.connectIntent(context, server))
            // The service runs its onStartCommand after this call returns.
            _state.value = VpnState(phase = VpnPhase.Connecting, server = server)
            true
        } catch (e: RuntimeException) {
            // E.g. ForegroundServiceStartNotAllowedException when started from the background.
            if (reportRefusal) {
                _state.value = VpnState(phase = VpnPhase.Error, server = server, error = VpnError.EngineFailed("service"))
            }
            false
        }
    }

    /** Shows why a connection could not start (widget), unless a tunnel is running. */
    fun showError(error: VpnError) {
        if (service == null && !_state.value.isBusy) _state.value = VpnState(phase = VpnPhase.Error, error = error)
    }

    /** Disconnects, or clears an error when nothing is running. */
    fun disconnect() {
        val running = service
        if (running != null) running.disconnect() else _state.value = VpnState()
    }

    internal fun attach(handle: VpnServiceHandle) {
        service = handle
    }

    internal fun detach(handle: VpnServiceHandle) {
        if (service === handle) service = null
    }

    internal fun publish(state: VpnState) {
        _state.value = state
    }

    internal fun publishSystemFlags(flags: SystemVpnFlags?) {
        _systemFlags.value = flags
    }

    internal fun publishExcludedApps(packages: List<String>) {
        _excludedApps.value = packages
    }
}
