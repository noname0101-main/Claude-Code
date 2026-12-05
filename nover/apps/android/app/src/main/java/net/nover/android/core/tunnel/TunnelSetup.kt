package net.nover.android.core.tunnel

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.nover.android.core.api.NoverJson
import net.nover.android.core.api.TunnelConfig
import net.nover.android.core.net.Endpoints
import net.nover.android.core.net.IpLiterals
import java.util.Base64

/** An address or route with prefix length, as VpnService.Builder takes it. */
data class IpPrefix(val address: String, val prefixLength: Int) {
    val isIpv6: Boolean get() = IpLiterals.isIpv6(address)
    override fun toString(): String = "$address/$prefixLength"
}

enum class DnsMode { Nover, Custom }

/** What NoverVpnService puts on the VpnService.Builder. */
data class InterfaceSpec(
    val addresses: List<IpPrefix>,
    val routes: List<IpPrefix>,
    val dnsServers: List<String>,
    val mtu: Int,
)

/** Why a tunnel config from the API cannot be used. */
enum class ConfigProblem { WRONG_SERVER, BAD_ENDPOINT, BAD_SERVER_KEY, NO_ADDRESSES, BAD_ADDRESS, BAD_DNS, BAD_CHECK_URL }

/** JSON accepted by the engine's Start (mobile/mobile.go). Contains the private key: never log it. */
@Serializable
data class EngineConfig(
    @SerialName("private_key") val privateKey: String,
    @SerialName("server_public_key") val serverPublicKey: String,
    /** Resolved "ip:port". */
    val endpoint: String,
    val mtu: Int,
    val keepalive: Int,
) {
    fun toJson(): String = NoverJson.encodeToString(serializer(), this)
    override fun toString(): String = "EngineConfig(<redacted>, endpoint=$endpoint, mtu=$mtu, keepalive=$keepalive)"
}

object TunnelSetup {
    /** IPv6 minimum MTU; used when the config's MTU is missing or out of range. */
    const val FALLBACK_MTU = 1280
    const val MAX_MTU = 9000
    const val DEFAULT_KEEPALIVE = 25

    /**
     * Always both default routes, whatever the config says, so that IPv6
     * can never leak outside the tunnel (docs/API.md).
     */
    val FULL_TUNNEL_ROUTES: List<IpPrefix> = listOf(IpPrefix("0.0.0.0", 0), IpPrefix("::", 0))

    /** Parses "10.64.0.2/32" or "fd6e:7672::2/128"; a bare address gets the host prefix. */
    fun parsePrefix(text: String): IpPrefix? {
        val s = text.trim()
        val slash = s.indexOf('/')
        val addr = if (slash >= 0) s.substring(0, slash) else s
        val v4 = IpLiterals.isIpv4(addr)
        val v6 = !v4 && IpLiterals.isIpv6(addr)
        if (!v4 && !v6) return null
        val max = if (v4) 32 else 128
        val len = if (slash >= 0) s.substring(slash + 1).toIntOrNull() ?: return null else max
        if (len !in 0..max) return null
        return IpPrefix(addr, len)
    }

    /** NOVER keys: standard base64 of 32 bytes (44 characters). */
    fun isValidKey(key: String): Boolean {
        if (key.length != 44) return false
        return try {
            Base64.getDecoder().decode(key).size == 32
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    fun validate(config: TunnelConfig, expectedServerId: String, isCheckUrlAllowed: (String) -> Boolean): ConfigProblem? = when {
        config.server.id != expectedServerId -> ConfigProblem.WRONG_SERVER
        Endpoints.parse(config.server.endpoint) == null -> ConfigProblem.BAD_ENDPOINT
        !isValidKey(config.server.publicKey) -> ConfigProblem.BAD_SERVER_KEY
        config.addresses.isEmpty() -> ConfigProblem.NO_ADDRESSES
        config.addresses.any { parsePrefix(it) == null } -> ConfigProblem.BAD_ADDRESS
        config.dns.any { !IpLiterals.isIp(it.trim()) } -> ConfigProblem.BAD_DNS
        !isCheckUrlAllowed(config.checkUrl) -> ConfigProblem.BAD_CHECK_URL
        else -> null
    }

    fun mtu(config: TunnelConfig): Int = if (config.mtu in FALLBACK_MTU..MAX_MTU) config.mtu else FALLBACK_MTU

    fun keepalive(config: TunnelConfig): Int = if (config.keepalive > 0) config.keepalive else DEFAULT_KEEPALIVE

    /**
     * The interface for a validated [config]. With [DnsMode.Custom] and at
     * least one custom server, the user's DNS servers replace the config's;
     * they are still reached through the tunnel because both default routes
     * point into it.
     */
    fun interfaceSpec(config: TunnelConfig, dnsMode: DnsMode, customDns: List<String>): InterfaceSpec {
        val custom = customDns.map(String::trim).filter(IpLiterals::isIp)
        val dns = if (dnsMode == DnsMode.Custom && custom.isNotEmpty()) custom else config.dns.map(String::trim)
        return InterfaceSpec(
            addresses = config.addresses.mapNotNull(::parsePrefix),
            routes = FULL_TUNNEL_ROUTES,
            dnsServers = dns.distinct(),
            mtu = mtu(config),
        )
    }
}
