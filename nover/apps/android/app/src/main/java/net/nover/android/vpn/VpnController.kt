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

    private var service: VpnServiceHandle? = null

    /** The intent for the system VPN consent dialog, or null when consent was already given. */
    fun consentIntent(): Intent? = VpnService.prepare(context)

    fun connect(server: ServerRef) {
        val running = service
        if (running != null) {
            running.connect(server)
            return
        }
        _state.value = VpnState(phase = VpnPhase.Connecting, server = server)
        try {
            ContextCompat.startForegroundService(context, NoverVpnService.connectIntent(context, server))
        } catch (e: RuntimeException) {
            // E.g. ForegroundServiceStartNotAllowedException when started from the background.
            _state.value = VpnState(phase = VpnPhase.Error, server = server, error = VpnError.EngineFailed("service"))
        }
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
}
