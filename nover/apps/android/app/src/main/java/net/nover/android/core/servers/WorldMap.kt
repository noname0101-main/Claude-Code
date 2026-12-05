package net.nover.android.core.servers

import net.nover.android.core.api.Server

/**
 * The projection of the world map picture (res/drawable-nodpi/world_map.png,
 * from brand/map/generate.py): equirectangular, longitude -180..180 across the
 * width and latitude 84..-58 down the height. Keep in step with the script.
 */
object WorldMapProjection {
    const val LAT_TOP = 84.0
    const val LAT_BOTTOM = -58.0

    /** Width divided by height of the map picture. */
    const val ASPECT_RATIO = (360.0 / (LAT_TOP - LAT_BOTTOM)).toFloat()

    /**
     * Position as a fraction (0..1) of the picture's width and height, or null
     * when a coordinate is missing or invalid. A latitude beyond the picture is
     * drawn at its top or bottom edge.
     */
    fun project(latitude: Double?, longitude: Double?): MapPoint? {
        if (latitude == null || longitude == null || !latitude.isFinite() || !longitude.isFinite()) return null
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
        val x = (longitude + 180.0) / 360.0
        val y = (LAT_TOP - latitude.coerceIn(LAT_BOTTOM, LAT_TOP)) / (LAT_TOP - LAT_BOTTOM)
        return MapPoint(x.toFloat(), y.toFloat())
    }
}

data class MapPoint(val x: Float, val y: Float)

/**
 * One place on the map: every server with the same entered coordinates,
 * online ones first, then by latency measured on this device and reported load.
 */
data class MapPlace(val key: String, val point: MapPoint, val servers: List<Server>) {
    /** The server choosing this place uses: the first online one, or null when none is online. */
    val best: Server? get() = servers.firstOrNull(Server::isOnline)

    val title: String
        get() = servers.first().let { s -> listOf(s.city, s.country).filter(String::isNotBlank).joinToString(", ").ifEmpty { s.id } }

    fun contains(serverId: String?): Boolean = serverId != null && servers.any { it.id == serverId }
}

/** The places to draw and how many servers have no location (and are not drawn). */
data class WorldMapLayout(val places: List<MapPlace>, val unplaced: Int) {
    /**
     * [place] and every other place drawn within [radius] of it on a map of
     * [width] × [height] (any one unit), nearest first. On a small screen
     * nearby cities overlap, so a tap shows all of them.
     */
    fun near(place: MapPlace, width: Float, height: Float, radius: Float): List<MapPlace> {
        fun distance(p: MapPlace): Float {
            val dx = (p.point.x - place.point.x) * width
            val dy = (p.point.y - place.point.y) * height
            return kotlin.math.sqrt(dx * dx + dy * dy)
        }
        return places.filter { it == place || distance(it) <= radius }.sortedWith(compareBy({ it != place }, ::distance))
    }

    companion object {
        fun of(servers: List<Server>, latencyMs: Map<String, Int>): WorldMapLayout {
            var unplaced = 0
            val byPoint = LinkedHashMap<MapPoint, MutableList<Server>>()
            for (s in servers) {
                val p = WorldMapProjection.project(s.latitude, s.longitude)
                if (p == null) unplaced++ else byPoint.getOrPut(p) { mutableListOf() } += s
            }
            val order = compareBy<Server>(
                { if (it.isOnline) 0 else 1 },
                { latencyMs[it.id] ?: Int.MAX_VALUE },
                { it.load ?: Int.MAX_VALUE },
                { it.id },
            )
            val places = byPoint.map { (point, list) ->
                val ranked = list.sortedWith(order)
                MapPlace(ranked.joinToString(",") { it.id }, point, ranked)
            }.sortedBy { it.key }
            return WorldMapLayout(places, unplaced)
        }
    }
}
