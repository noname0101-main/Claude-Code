package net.nover.android.core.tunnel

/**
 * Split tunnelling: apps the user chose to send outside the tunnel
 * (VpnService.Builder.addDisallowedApplication). NOVER itself is never
 * excluded, so its connection check always runs through the tunnel.
 */
object SplitTunnel {
    /** At most this many apps can be excluded. */
    const val MAX_APPS = 200

    /** The packages to exclude from a new tunnel, sorted, without NOVER and without blanks. */
    fun packagesToExclude(selected: Set<String>, ownPackage: String): List<String> =
        selected.asSequence()
            .map(String::trim)
            .filter { it.isNotEmpty() && it != ownPackage && isPackageName(it) }
            .distinct()
            .sorted()
            .take(MAX_APPS)
            .toList()

    /** A plausible Android package name (letters, digits, '_' and at least one '.'). */
    fun isPackageName(s: String): Boolean =
        s.length <= 255 && '.' in s && s.split('.').all { part ->
            part.isNotEmpty() && part[0].isLetter() && part.all { it.isLetterOrDigit() || it == '_' }
        }
}
