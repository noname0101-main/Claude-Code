package net.nover.android.core.servers

import net.nover.android.core.api.Server
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

/** Servers of one country, as shown in the server list. */
data class CountryGroup(
    val countryCode: String,
    val country: String,
    val servers: List<Server>,
)

/**
 * Pure server-list logic: recommendation, grouping and search. Everything is
 * derived from `GET /v1/servers` plus latencies measured on this device;
 * nothing is invented.
 */
object ServerCatalog {
    /**
     * The recommended server: among online servers the API flags as
     * `recommended` (lowest load per country and overall), the one with the
     * lowest latency measured here; servers without a measurement come after
     * measured ones and are ordered by reported load. When the API flags no
     * online server, all online servers are ranked the same way.
     * Returns null when no server is online.
     */
    fun recommended(servers: List<Server>, latencyMs: Map<String, Int>): Server? {
        val online = servers.filter(Server::isOnline)
        if (online.isEmpty()) return null
        val pool = online.filter(Server::recommended).ifEmpty { online }
        return pool.withIndex().minWithOrNull(
            compareBy<IndexedValue<Server>>(
                { latencyMs[it.value.id] ?: Int.MAX_VALUE },
                { it.value.load ?: Int.MAX_VALUE },
                { it.index },
            ),
        )?.value
    }

    /** Whether [server] matches a search query (country, city, code or id; case and accents ignored). */
    fun matches(server: Server, query: String): Boolean {
        val q = fold(query)
        if (q.isEmpty()) return true
        return listOf(server.country, server.city, server.countryCode, server.id).any { fold(it).contains(q) }
    }

    /**
     * Servers matching [query], grouped by country. Countries are sorted by
     * name for [locale]; within a country by city, then id.
     */
    fun group(servers: List<Server>, query: String = "", locale: Locale = Locale.getDefault()): List<CountryGroup> {
        val collator = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
        return servers.asSequence()
            .filter { matches(it, query) }
            .groupBy { it.countryCode.uppercase(Locale.ROOT).ifEmpty { it.country } }
            .map { (code, list) ->
                CountryGroup(
                    countryCode = code,
                    country = list.first().country.ifEmpty { code },
                    servers = list.sortedWith { a, b ->
                        val c = collator.compare(a.city, b.city)
                        if (c != 0) c else a.id.compareTo(b.id)
                    },
                )
            }
            .sortedWith { a, b -> collator.compare(a.country, b.country) }
    }

    /**
     * The flag emoji for an ISO 3166-1 alpha-2 code ("DK" → 🇩🇰), or null for
     * anything else.
     */
    fun flagEmoji(countryCode: String): String? {
        val cc = countryCode.trim().uppercase(Locale.ROOT)
        if (cc.length != 2 || !cc.all { it in 'A'..'Z' }) return null
        val base = 0x1F1E6 - 'A'.code
        return String(Character.toChars(base + cc[0].code)) + String(Character.toChars(base + cc[1].code))
    }

    private val marks = Regex("\\p{Mn}+")

    private fun fold(s: String): String =
        marks.replace(Normalizer.normalize(s.trim(), Normalizer.Form.NFD), "").lowercase(Locale.ROOT)
}
