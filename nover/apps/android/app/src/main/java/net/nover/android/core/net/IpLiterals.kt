package net.nover.android.core.net

/**
 * Strict IP literal checks. Deliberately does not use InetAddress, which
 * would fall back to a DNS lookup for anything that is not a literal.
 */
object IpLiterals {
    fun isIpv4(s: String): Boolean {
        val parts = s.split('.')
        if (parts.size != 4) return false
        return parts.all { p ->
            p.isNotEmpty() && p.length <= 3 && p.all { it.isAsciiDigit() } &&
                (p.length == 1 || p[0] != '0') && p.toInt() <= 255
        }
    }

    fun isIpv6(s: String): Boolean {
        if (s.length < 2 || s.length > 45 || ':' !in s) return false
        var str = s
        val lastColon = str.lastIndexOf(':')
        val tail = str.substring(lastColon + 1)
        if ('.' in tail) {
            // Embedded IPv4 (::ffff:192.0.2.1) counts as two groups.
            if (!isIpv4(tail)) return false
            str = str.substring(0, lastColon + 1) + "0:0"
        }
        val dbl = str.indexOf("::")
        if (dbl != str.lastIndexOf("::")) return false
        return if (dbl >= 0) {
            val left = str.substring(0, dbl)
            val right = str.substring(dbl + 2)
            val l = if (left.isEmpty()) emptyList() else left.split(':')
            val r = if (right.isEmpty()) emptyList() else right.split(':')
            l.size + r.size <= 7 && (l + r).all(::isHexGroup)
        } else {
            val groups = str.split(':')
            groups.size == 8 && groups.all(::isHexGroup)
        }
    }

    fun isIp(s: String): Boolean = isIpv4(s) || isIpv6(s)

    /** Parses "a.b.c.d" into 4 octets, or null. */
    fun ipv4Octets(s: String): IntArray? =
        if (isIpv4(s)) s.split('.').map(String::toInt).toIntArray() else null

    /**
     * True for loopback and private-use addresses that a developer may run a
     * local API on: 127.0.0.0/8, 10.0.0.0/8 (includes the emulator's
     * 10.0.2.2), 172.16.0.0/12, 192.168.0.0/16, ::1 and fc00::/7.
     */
    fun isLoopbackOrPrivate(s: String): Boolean {
        ipv4Octets(s)?.let { o ->
            return o[0] == 127 || o[0] == 10 || (o[0] == 172 && o[1] in 16..31) || (o[0] == 192 && o[1] == 168)
        }
        if (!isIpv6(s)) return false
        val lower = s.lowercase()
        if (lower == "::1" || lower == "0:0:0:0:0:0:0:1") return true
        val first = lower.substringBefore(':')
        if (first.isEmpty()) return false
        val group = first.toIntOrNull(16) ?: return false
        return first.length == 4 && (group and 0xFE00) == 0xFC00
    }

    private fun isHexGroup(g: String): Boolean =
        g.length in 1..4 && g.all { it.isAsciiDigit() || it in 'a'..'f' || it in 'A'..'F' }

    private fun Char.isAsciiDigit(): Boolean = this in '0'..'9'
}
