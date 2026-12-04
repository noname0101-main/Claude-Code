package net.nover.android.core.net

import java.net.Inet4Address
import java.net.InetAddress

/** A server endpoint split into host and port. */
data class HostPort(val host: String, val port: Int) {
    val isLiteral: Boolean get() = IpLiterals.isIp(host)
}

object Endpoints {
    /**
     * Parses "host:port", "a.b.c.d:port" or "[v6]:port" (the API's
     * `endpoint` field). Returns null when malformed.
     */
    fun parse(endpoint: String): HostPort? {
        val s = endpoint.trim()
        if (s.isEmpty() || s.any { it.isWhitespace() }) return null
        val host: String
        val portText: String
        if (s.startsWith("[")) {
            val close = s.indexOf(']')
            if (close < 0 || close + 1 >= s.length || s[close + 1] != ':') return null
            host = s.substring(1, close)
            portText = s.substring(close + 2)
            if (!IpLiterals.isIpv6(host)) return null
        } else {
            val colon = s.lastIndexOf(':')
            if (colon <= 0 || s.indexOf(':') != colon) return null
            host = s.substring(0, colon)
            portText = s.substring(colon + 1)
            if (!isHostname(host) && !IpLiterals.isIpv4(host)) return null
        }
        val port = portText.toIntOrNull() ?: return null
        if (port !in 1..65535 || portText.length > 5 || portText.startsWith("+")) return null
        return HostPort(host, port)
    }

    /** Formats an IP and port the way the engine's netip.ParseAddrPort expects. */
    fun format(ip: String, port: Int): String =
        if (IpLiterals.isIpv6(ip)) "[$ip]:$port" else "$ip:$port"

    /**
     * Picks the address to connect to from a DNS answer: the first IPv4
     * address if there is one (works on IPv4-only and, through 464XLAT, most
     * IPv6-only mobile networks), otherwise the first address.
     */
    fun choose(addresses: List<InetAddress>): InetAddress? =
        addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull()

    /** The textual IP of an InetAddress without scope suffix or slash. */
    fun ipText(address: InetAddress): String = address.hostAddress.orEmpty().substringBefore('%')

    private fun isHostname(h: String): Boolean {
        if (h.isEmpty() || h.length > 253) return false
        val labels = h.trimEnd('.').split('.')
        // An all-numeric last label is a malformed IPv4 address, not a name.
        if (labels.last().all { it in '0'..'9' }) return false
        return labels.all { label ->
            label.length in 1..63 && label.first() != '-' && label.last() != '-' &&
                label.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' }
        }
    }
}
