package net.nover.android.core.servers

import net.nover.android.core.api.NoverJson
import net.nover.android.core.api.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WorldMapTest {
    private fun server(id: String, lat: Double?, lon: Double?, status: String = Server.STATUS_ONLINE, load: Int? = null) =
        Server(id = id, countryCode = "DK", country = "Denmark", city = "Copenhagen", status = status, load = load, latitude = lat, longitude = lon)

    @Test
    fun `location is read from the API and null when missing`() {
        val placed = NoverJson.decodeFromString(Server.serializer(), """{"id":"x","latitude":55.6761,"longitude":12.5683}""")
        assertEquals(55.6761, placed.latitude!!, 0.0)
        assertEquals(12.5683, placed.longitude!!, 0.0)
        val unplaced = NoverJson.decodeFromString(Server.serializer(), """{"id":"y","latitude":null,"longitude":null}""")
        assertNull(unplaced.latitude)
        assertNull(NoverJson.decodeFromString(Server.serializer(), """{"id":"z"}""").longitude)
    }

    @Test
    fun `projection matches the map picture`() {
        assertEquals(MapPoint(0f, 0f), WorldMapProjection.project(84.0, -180.0))
        assertEquals(MapPoint(1f, 1f), WorldMapProjection.project(-58.0, 180.0))
        assertEquals(MapPoint(0.5f, 0.5f), WorldMapProjection.project(13.0, 0.0))
        // Beyond the picture's latitude range: drawn at the edge.
        assertEquals(0f, WorldMapProjection.project(89.9, 0.0)!!.y)
        assertEquals(1f, WorldMapProjection.project(-80.0, 0.0)!!.y)
        assertEquals(2.535f, WorldMapProjection.ASPECT_RATIO, 0.001f)
    }

    @Test
    fun `missing or invalid coordinates are not placed`() {
        assertNull(WorldMapProjection.project(null, 12.0))
        assertNull(WorldMapProjection.project(55.0, null))
        assertNull(WorldMapProjection.project(91.0, 0.0))
        assertNull(WorldMapProjection.project(0.0, -180.5))
        assertNull(WorldMapProjection.project(Double.NaN, 0.0))
        assertNull(WorldMapProjection.project(0.0, Double.POSITIVE_INFINITY))
    }

    @Test
    fun `only servers with a location are placed and the rest are counted`() {
        val layout = WorldMapLayout.of(listOf(server("dk-1", 55.68, 12.57), server("se-1", null, null), server("nl-1", null, 4.9)), emptyMap())
        assertEquals(listOf("dk-1"), layout.places.map { it.key })
        assertEquals(2, layout.unplaced)
        assertEquals("Copenhagen, Denmark", layout.places.single().title)
    }

    @Test
    fun `servers at one place share a marker that uses the best online one`() {
        val layout = WorldMapLayout.of(
            listOf(
                server("dk-1", 55.68, 12.57, status = Server.STATUS_MAINTENANCE),
                server("dk-2", 55.68, 12.57, load = 10),
                server("dk-3", 55.68, 12.57, load = 80),
            ),
            mapOf("dk-2" to 30, "dk-3" to 9),
        )
        val place = layout.places.single()
        assertEquals(listOf("dk-3", "dk-2", "dk-1"), place.servers.map { it.id })
        assertEquals("dk-3", place.best?.id)
        assertEquals(true, place.contains("dk-1"))
        assertEquals(false, place.contains(null))
    }

    @Test
    fun `a place with nothing online has no server to use`() {
        val place = WorldMapLayout.of(listOf(server("x", 1.0, 1.0, status = Server.STATUS_OFFLINE)), emptyMap()).places.single()
        assertNull(place.best)
    }

    @Test
    fun `places under the finger are all offered, nearest first`() {
        val layout = WorldMapLayout.of(
            listOf(
                server("dk-cph", 55.68, 12.57),
                server("se-sto", 59.33, 18.07),
                server("nl-ams", 52.37, 4.90),
                server("us-nyc", 40.71, -74.01),
            ),
            emptyMap(),
        )
        val cph = layout.places.first { it.key == "dk-cph" }
        // A phone-sized map (360 × 142 dp) and a 16 dp touch radius: Europe overlaps.
        assertEquals(listOf("dk-cph", "se-sto", "nl-ams"), layout.near(cph, 360f, 142f, 16f).map { it.key })
        // A wide map separates them.
        assertEquals(listOf("dk-cph"), layout.near(cph, 2000f, 789f, 14f).map { it.key })
    }
}
