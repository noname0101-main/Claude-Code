package net.nover.android.core.servers

import net.nover.android.core.api.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class ServerCatalogTest {
    private fun server(
        id: String,
        cc: String = "DK",
        country: String = "Denmark",
        city: String = "Copenhagen",
        status: String = Server.STATUS_ONLINE,
        load: Int? = null,
        recommended: Boolean = false,
    ) = Server(id = id, countryCode = cc, country = country, city = city, status = status, load = load, recommended = recommended)

    @Test
    fun `no recommendation when nothing is online`() {
        assertNull(ServerCatalog.recommended(emptyList(), emptyMap()))
        assertNull(ServerCatalog.recommended(listOf(server("a", status = Server.STATUS_OFFLINE)), emptyMap()))
    }

    @Test
    fun `recommendation prefers API-flagged online servers, then lowest latency`() {
        val servers = listOf(
            server("fast-unflagged"),
            server("flagged-slow", recommended = true),
            server("flagged-fast", recommended = true),
            server("flagged-offline", recommended = true, status = Server.STATUS_MAINTENANCE),
        )
        val latency = mapOf("fast-unflagged" to 5, "flagged-slow" to 80, "flagged-fast" to 20, "flagged-offline" to 1)
        assertEquals("flagged-fast", ServerCatalog.recommended(servers, latency)?.id)
    }

    @Test
    fun `measured servers beat unmeasured ones, then load, then API order`() {
        val servers = listOf(
            server("unmeasured", recommended = true, load = 1),
            server("measured", recommended = true, load = 90),
        )
        assertEquals("measured", ServerCatalog.recommended(servers, mapOf("measured" to 150))?.id)

        val byLoad = listOf(server("busy", load = 70), server("quiet", load = 10), server("unknown-load"))
        assertEquals("quiet", ServerCatalog.recommended(byLoad, emptyMap())?.id)

        val tie = listOf(server("first"), server("second"))
        assertEquals("first", ServerCatalog.recommended(tie, emptyMap())?.id)
    }

    @Test
    fun `falls back to all online servers when none is flagged online`() {
        val servers = listOf(server("a", load = 50), server("b", load = 20), server("c", recommended = true, status = Server.STATUS_OFFLINE))
        assertEquals("b", ServerCatalog.recommended(servers, emptyMap())?.id)
    }

    @Test
    fun `search ignores case and accents and matches country, city, code and id`() {
        val s = server("se-sto-1", cc = "SE", country = "Sverige", city = "Malmö")
        assertTrue(ServerCatalog.matches(s, "malmo"))
        assertTrue(ServerCatalog.matches(s, "MALMÖ"))
        assertTrue(ServerCatalog.matches(s, "sverige"))
        assertTrue(ServerCatalog.matches(s, "se"))
        assertTrue(ServerCatalog.matches(s, "sto-1"))
        assertTrue(ServerCatalog.matches(s, "  "))
        assertFalse(ServerCatalog.matches(s, "oslo"))
    }

    @Test
    fun `groups by country sorted by name, servers by city then id`() {
        val servers = listOf(
            server("dk-2", city = "Copenhagen"),
            server("de-1", cc = "DE", country = "Germany", city = "Frankfurt"),
            server("dk-1", city = "Copenhagen"),
            server("dk-3", city = "Aarhus"),
            server("at-1", cc = "at", country = "Austria", city = "Vienna"),
        )
        val groups = ServerCatalog.group(servers, locale = Locale.US)
        assertEquals(listOf("Austria", "Denmark", "Germany"), groups.map { it.country })
        assertEquals("AT", groups[0].countryCode)
        assertEquals(listOf("dk-3", "dk-1", "dk-2"), groups[1].servers.map { it.id })

        val filtered = ServerCatalog.group(servers, query = "frank", locale = Locale.US)
        assertEquals(listOf("de-1"), filtered.flatMap { g -> g.servers.map { it.id } })
    }

    @Test
    fun `flag emoji only for two-letter codes`() {
        assertEquals("🇩🇰", ServerCatalog.flagEmoji("dk"))
        assertNull(ServerCatalog.flagEmoji("DNK"))
        assertNull(ServerCatalog.flagEmoji("D1"))
        assertNull(ServerCatalog.flagEmoji(""))
    }
}
