package net.nover.android.core.security

import net.nover.android.core.tunnel.DnsMode
import net.nover.android.core.tunnel.VpnPhase
import net.nover.android.core.tunnel.VpnState

/** How a security check item looks: fine, worth fixing, a real gap, or only information. */
enum class Level { Good, Warning, Bad, Info }

/** What the check reads from the app and from Android. */
data class SecurityInputs(
    val vpn: VpnState,
    /** Android 10+ reports always-on / lockdown, and only while the VPN service runs. */
    val systemFlagsSupported: Boolean,
    val alwaysOn: Boolean?,
    val lockdown: Boolean?,
    val dnsMode: DnsMode,
    val customDns: List<String>,
    /** Android's Private DNS host name in strict mode; null when off, automatic or unknown. */
    val privateDnsHost: String?,
    /** Apps the user chose to bypass the VPN. */
    val excludedSelected: Int,
    /** Apps the running tunnel actually lets bypass it. */
    val excludedApplied: Int,
    val deviceSecure: Boolean,
    val appLock: Boolean,
    val secureScreen: Boolean,
)

/** One line of the security check; the UI turns it into text. */
sealed interface Finding {
    val level: Level

    data class Tunnel(override val level: Level, val phase: VpnPhase, val exitIp: String?) : Finding
    data class AlwaysOn(override val level: Level, val state: AlwaysOnState) : Finding
    data class Ipv6(override val level: Level, val connected: Boolean) : Finding
    data class Dns(override val level: Level, val mode: DnsMode, val custom: List<String>, val privateDnsHost: String?) : Finding
    data class SplitTunnel(override val level: Level, val selected: Int, val applied: Int, val connected: Boolean) : Finding
    data class ScreenLock(override val level: Level) : Finding
    data class AppLock(override val level: Level, val available: Boolean) : Finding
    data class SecureScreen(override val level: Level) : Finding
}

enum class AlwaysOnState { NotReported, UnknownUntilConnected, Off, OnWithoutLockdown, OnWithLockdown }

object SecurityCheck {
    fun evaluate(i: SecurityInputs): List<Finding> {
        val connected = i.vpn.phase == VpnPhase.Connected
        val busy = i.vpn.isBusy
        return listOf(
            Finding.Tunnel(
                level = when {
                    connected -> Level.Good
                    busy -> Level.Info
                    else -> Level.Bad
                },
                phase = i.vpn.phase,
                exitIp = if (connected) i.vpn.exitIp else null,
            ),
            alwaysOn(i, busy),
            Finding.Ipv6(if (connected) Level.Good else Level.Info, connected),
            Finding.Dns(
                level = if (i.privateDnsHost != null || i.dnsMode == DnsMode.Custom) Level.Info else Level.Good,
                mode = i.dnsMode,
                custom = if (i.dnsMode == DnsMode.Custom) i.customDns else emptyList(),
                privateDnsHost = i.privateDnsHost,
            ),
            Finding.SplitTunnel(
                level = if (i.excludedSelected > 0 || (busy && i.excludedApplied > 0)) Level.Warning else Level.Good,
                selected = i.excludedSelected,
                applied = i.excludedApplied,
                connected = busy,
            ),
            Finding.ScreenLock(if (i.deviceSecure) Level.Good else Level.Bad),
            Finding.AppLock(
                level = if (i.appLock) Level.Good else Level.Info,
                available = i.deviceSecure,
            ),
            Finding.SecureScreen(if (i.secureScreen) Level.Good else Level.Info),
        )
    }

    private fun alwaysOn(i: SecurityInputs, busy: Boolean): Finding.AlwaysOn {
        val state = when {
            !i.systemFlagsSupported -> AlwaysOnState.NotReported
            !busy || i.alwaysOn == null -> AlwaysOnState.UnknownUntilConnected
            i.alwaysOn != true -> AlwaysOnState.Off
            i.lockdown == true -> AlwaysOnState.OnWithLockdown
            else -> AlwaysOnState.OnWithoutLockdown
        }
        val level = when (state) {
            AlwaysOnState.OnWithLockdown -> Level.Good
            AlwaysOnState.Off, AlwaysOnState.OnWithoutLockdown -> Level.Warning
            AlwaysOnState.NotReported, AlwaysOnState.UnknownUntilConnected -> Level.Info
        }
        return Finding.AlwaysOn(level, state)
    }

    /** Items worth acting on. */
    fun toFix(findings: List<Finding>): Int = findings.count { it.level == Level.Warning || it.level == Level.Bad }
}
