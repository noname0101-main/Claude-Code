package net.nover.android.vpn

import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import net.nover.android.AppContainer
import net.nover.android.NoverApplication
import net.nover.android.PreferredServer
import net.nover.android.core.api.NoverJson
import net.nover.android.core.tunnel.ServerRef
import net.nover.android.core.tunnel.TunnelController
import net.nover.android.core.tunnel.VpnError
import net.nover.android.core.tunnel.VpnPhase
import net.nover.android.core.tunnel.VpnState

/**
 * The NOVER VpnService: a foreground service holding the tunnel. The
 * connection logic is in [TunnelController]; this class wires it to
 * Android (intents, notification, always-on start, revocation).
 */
class NoverVpnService : VpnService(), VpnServiceHandle {
    private lateinit var container: AppContainer
    private lateinit var controller: TunnelController
    private lateinit var platform: AndroidTunnelPlatform
    private lateinit var notifications: VpnNotifications
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** A connection was requested since the service started; before that the idle state is not published. */
    private var active = false
    private var lastState: VpnState? = null

    override fun onCreate() {
        super.onCreate()
        container = (application as NoverApplication).container
        notifications = VpnNotifications(this)
        platform = AndroidTunnelPlatform(this, container) { scope.launch { controller.networkChanged() } }
        controller = TunnelController(scope, platform, Dispatchers.IO, SystemClock::elapsedRealtime)
        container.vpn.attach(this)
        scope.launch { controller.state.collect(::onState) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        container.vpn.attach(this)
        reportSystemFlags()
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                disconnect()
                return START_NOT_STICKY
            }
            ACTION_CONNECT -> {
                val server = intent.getStringExtra(EXTRA_SERVER)?.let(::decodeServer)
                if (server == null) {
                    if (!active) {
                        // Started with startForegroundService: Android requires startForeground first.
                        enterForeground(VpnState())
                        stopNow()
                    }
                    return START_NOT_STICKY
                }
                connect(server)
            }
            // SERVICE_INTERFACE: started by the system (always-on VPN, boot);
            // null: restarted after the process was killed while connected.
            else -> if (active && controller.state.value.isBusy) {
                // Already connected or connecting (e.g. always-on was just switched on).
                enterForeground(controller.state.value)
            } else {
                connectPreferred()
            }
        }
        return START_STICKY
    }

    override fun connect(server: ServerRef) {
        active = true
        container.servers.cancelProbe()
        notifications.cancelAlert()
        enterForeground(VpnState(phase = VpnPhase.Connecting, server = server))
        container.prefs.setSelectedServer(server)
        controller.connect(server)
    }

    override fun disconnect() {
        if (active && controller.state.value.isBusy) {
            controller.disconnect()
        } else {
            controller.disconnect()
            stopNow()
        }
    }

    /** Always-on / restart: the last server, or the recommended one. */
    private fun connectPreferred() {
        active = true
        container.servers.cancelProbe()
        val pending = VpnState(phase = VpnPhase.Connecting, server = container.prefs.selectedServer.value)
        enterForeground(pending)
        container.vpn.publish(pending)
        scope.launch {
            when (val p = container.preferredServer()) {
                is PreferredServer.Found -> {
                    container.prefs.setSelectedServer(p.server)
                    controller.connect(p.server)
                }
                is PreferredServer.Unavailable -> controller.fail(p.error, server = null)
            }
        }
    }

    override fun onRevoke() {
        // Another VPN app took over or the user revoked the permission.
        controller.fail(VpnError.Revoked)
    }

    override fun onDestroy() {
        controller.shutdown()
        platform.release()
        container.vpn.detach(this)
        container.vpn.publishSystemFlags(null)
        if (container.vpn.state.value.isBusy) container.vpn.publish(VpnState())
        scope.cancel()
        super.onDestroy()
    }

    private fun onState(state: VpnState) {
        if (!active) return
        val previous = lastState
        lastState = state
        container.vpn.publish(state)
        if (previous?.phase != state.phase) {
            notifications.alert(container.prefs.connectionAlerts.value, previous?.phase, state)
        }
        if (state.isBusy) {
            if (previous == null || previous.phase != state.phase || previous.server != state.server) {
                notifications.updateOngoing(state)
            }
        } else {
            stopNow()
        }
    }

    private fun enterForeground(state: VpnState) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED
        } else {
            0
        }
        try {
            ServiceCompat.startForeground(this, VpnNotifications.ID_ONGOING, notifications.ongoing(state), type)
        } catch (_: RuntimeException) {
            // The VPN still runs (the system binds an established VpnService),
            // only without the persistent notification.
        }
    }

    private fun stopNow() {
        // New commands go through startForegroundService (and a fresh start) from now on.
        container.vpn.detach(this)
        active = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun reportSystemFlags() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            container.vpn.publishSystemFlags(SystemVpnFlags(isAlwaysOn, isLockdownEnabled))
        }
    }

    companion object {
        private const val ACTION_CONNECT = "net.nover.android.action.CONNECT"
        private const val ACTION_DISCONNECT = "net.nover.android.action.DISCONNECT"
        private const val EXTRA_SERVER = "server"

        fun connectIntent(context: Context, server: ServerRef): Intent =
            Intent(context, NoverVpnService::class.java)
                .setAction(ACTION_CONNECT)
                .putExtra(EXTRA_SERVER, NoverJson.encodeToString(ServerRef.serializer(), server))

        fun disconnectIntent(context: Context): Intent =
            Intent(context, NoverVpnService::class.java).setAction(ACTION_DISCONNECT)

        private fun decodeServer(text: String): ServerRef? = try {
            NoverJson.decodeFromString(ServerRef.serializer(), text)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
