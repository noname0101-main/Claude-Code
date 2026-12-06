package net.nover.android.vpn

import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.nover.android.AppContainer
import net.nover.android.MainActivity
import net.nover.android.core.api.ConnectionCheck
import net.nover.android.core.api.NotSignedInException
import net.nover.android.core.api.TunnelConfig
import net.nover.android.core.net.ApiUrlPolicy
import net.nover.android.core.net.Endpoints
import net.nover.android.core.tunnel.EngineConfig
import net.nover.android.core.tunnel.EngineTunnel
import net.nover.android.core.tunnel.ServerRef
import net.nover.android.core.tunnel.SplitTunnel
import net.nover.android.core.tunnel.TunnelFailure
import net.nover.android.core.tunnel.TunnelPlatform
import net.nover.android.core.tunnel.TunnelSetup
import net.nover.android.core.tunnel.VpnError
import net.nover.android.engine.EngineStartException
import net.nover.android.engine.RunningTunnel
import net.nover.android.ui.text.serverLabel
import java.net.InetAddress
import java.net.UnknownHostException

/** [TunnelPlatform] on Android: API, DNS, VpnService.Builder and the engine. */
class AndroidTunnelPlatform(
    private val service: NoverVpnService,
    private val container: AppContainer,
    onNetworkChanged: () -> Unit,
) : TunnelPlatform {
    private val monitor = UnderlyingNetworkMonitor(service, onNetworkChanged)
    private var current: RunningTunnel? = null

    override suspend fun fetchConfig(server: ServerRef): TunnelConfig {
        if (!container.session.hasSession()) throw NotSignedInException()
        val device = container.session.device ?: throw TunnelFailure(VpnError.DeviceNotRegistered)
        val config = container.api.deviceConfig(device.id, server.id)
        val allowCleartext = container.apiConfig.allowDevCleartext
        val problem = TunnelSetup.validate(config, server.id) { ApiUrlPolicy.isAllowedCheckUrl(it, allowCleartext) }
        if (problem != null) throw TunnelFailure(VpnError.InvalidConfig)
        return config
    }

    override suspend fun resolveEndpoint(endpoint: String): String {
        val hp = Endpoints.parse(endpoint) ?: throw TunnelFailure(VpnError.InvalidConfig)
        if (hp.isLiteral) return Endpoints.format(hp.host, hp.port)
        val addresses = withContext(Dispatchers.IO) {
            try {
                InetAddress.getAllByName(hp.host).toList()
            } catch (e: UnknownHostException) {
                throw TunnelFailure(VpnError.ResolveFailed, e)
            } catch (e: SecurityException) {
                throw TunnelFailure(VpnError.ResolveFailed, e)
            }
        }
        val chosen = Endpoints.choose(addresses) ?: throw TunnelFailure(VpnError.ResolveFailed)
        return Endpoints.format(Endpoints.ipText(chosen), hp.port)
    }

    override fun startTunnel(config: TunnelConfig, resolvedEndpoint: String, server: ServerRef): EngineTunnel {
        val privateKey = container.session.privateKey() ?: throw TunnelFailure(VpnError.DeviceNotRegistered)
        val prefs = container.prefs
        val spec = TunnelSetup.interfaceSpec(config, prefs.dnsMode.value, prefs.customDns.value)

        val builder = service.Builder()
            .setSession(serverLabel(server))
            .setMtu(spec.mtu)
            .setConfigureIntent(
                PendingIntent.getActivity(
                    service,
                    0,
                    Intent(service, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            // Follow the system's default network; the VPN inherits its metered state.
            .setUnderlyingNetworks(null)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)
        try {
            spec.addresses.forEach { builder.addAddress(it.address, it.prefixLength) }
            // 0.0.0.0/0 and ::/0 always, so nothing (IPv6 included) bypasses the tunnel.
            spec.routes.forEach { builder.addRoute(it.address, it.prefixLength) }
            spec.dnsServers.forEach { builder.addDnsServer(it) }
        } catch (e: IllegalArgumentException) {
            throw TunnelFailure(VpnError.InvalidConfig, e)
        }
        // Split tunnelling: the apps the user chose bypass the tunnel. An
        // app uninstalled since it was chosen is skipped.
        val excluded = SplitTunnel.packagesToExclude(prefs.excludedApps.value, service.packageName).filter { pkg ->
            try {
                builder.addDisallowedApplication(pkg)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false
            }
        }

        val pfd = try {
            builder.establish()
        } catch (e: IllegalStateException) {
            throw TunnelFailure(VpnError.EngineFailed("establish"), e)
        } catch (e: SecurityException) {
            throw TunnelFailure(VpnError.PermissionDenied, e)
        } ?: throw TunnelFailure(VpnError.PermissionDenied)

        // From here on the engine owns the fd and closes it on stop.
        val fd = pfd.detachFd()
        val engineConfig = EngineConfig(
            privateKey = privateKey,
            serverPublicKey = config.server.publicKey,
            endpoint = resolvedEndpoint,
            mtu = spec.mtu,
            keepalive = TunnelSetup.keepalive(config),
        )
        val tunnel = try {
            container.engine.start(fd, engineConfig.toJson()) { socket -> service.protect(socket) }
        } catch (e: EngineStartException) {
            throw TunnelFailure(VpnError.EngineFailed(e.reason), e)
        }
        current = tunnel
        container.vpn.publishExcludedApps(excluded)
        monitor.start()
        return tunnel
    }

    override suspend fun check(checkUrl: String): ConnectionCheck =
        container.api.connectionCheck(container.checkClient, checkUrl)

    override fun stopTunnel(tunnel: EngineTunnel) {
        try {
            (tunnel as RunningTunnel).stop()
        } finally {
            if (tunnel === current) {
                current = null
                container.vpn.publishExcludedApps(emptyList())
                monitor.stop()
            }
        }
    }

    fun release() {
        monitor.stop()
    }
}
