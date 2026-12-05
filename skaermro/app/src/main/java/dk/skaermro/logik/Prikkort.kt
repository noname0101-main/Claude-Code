package dk.skaermro.logik

import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Et kort over Danmark tegnet med prikker, som serverkortet i Nover. Kysterne
 * er tegnet i hånden og er kun omtrentlige; det er nok til at se, hvilken del
 * af landet en telefon er i. Sverige og Tyskland er med, men tegnes svagere.
 */
object Prikkort {
    const val VEST = 8.0
    const val OEST = 15.25
    const val SYD = 54.5
    const val NORD = 57.8
    const val KOLONNER = 64

    /** Længdegrader er kortere end breddegrader så langt mod nord. */
    private val k = cos(Math.toRadians((SYD + NORD) / 2))

    /** Afstanden mellem to prikker, målt i breddegrader. */
    private val skridt = (OEST - VEST) * k / KOLONNER
    val raekker: Int = ((NORD - SYD) / skridt).roundToInt()

    const val HAV: Byte = 0
    const val NABO: Byte = 1
    const val DANMARK: Byte = 2

    /** Prikkerne, række for række fra nord: [HAV], [NABO] eller [DANMARK]. */
    val prikker: List<ByteArray> by lazy {
        List(raekker) { r ->
            val lat = NORD - (r + 0.5) * skridt
            ByteArray(KOLONNER) { kol ->
                val lng = VEST + (kol + 0.5) * skridt / k
                hvad(lat, lng)
            }
        }
    }

    /** Hvor et sted ligger på kortet, målt i prikker fra kortets øverste venstre hjørne, eller null uden for kortet. */
    fun sted(lat: Double, lng: Double): Pair<Float, Float>? {
        if (lat !in SYD..NORD || lng !in VEST..OEST) return null
        return ((lng - VEST) * k / skridt).toFloat() to ((NORD - lat) / skridt).toFloat()
    }

    /** Er der land, og i så fald hvilket? */
    fun hvad(lat: Double, lng: Double): Byte = when {
        danmark.any { inde(lat, lng, it) } -> if (vand.any { afstand(lat, lng, it) < skridt * 0.55 }) HAV else DANMARK
        naboer.any { inde(lat, lng, it) } -> NABO
        else -> HAV
    }

    private fun inde(lat: Double, lng: Double, kyst: DoubleArray): Boolean {
        var inde = false
        val n = kyst.size / 2
        var j = n - 1
        for (i in 0 until n) {
            val yi = kyst[2 * i]
            val xi = kyst[2 * i + 1]
            val yj = kyst[2 * j]
            val xj = kyst[2 * j + 1]
            if ((yi > lat) != (yj > lat) && lng < (xj - xi) * (lat - yi) / (yj - yi) + xi) inde = !inde
            j = i
        }
        return inde
    }

    /** Afstanden fra et sted til en fjord, tegnet som en linje. */
    private fun afstand(lat: Double, lng: Double, linje: DoubleArray): Double {
        val px = lng * k
        var bedst = Double.MAX_VALUE
        for (i in 0 until linje.size / 2 - 1) {
            val ax = linje[2 * i + 1] * k
            val ay = linje[2 * i]
            val vx = linje[2 * i + 3] * k - ax
            val vy = linje[2 * i + 2] - ay
            val t = (((px - ax) * vx + (lat - ay) * vy) / (vx * vx + vy * vy)).coerceIn(0.0, 1.0)
            bedst = minOf(bedst, hypot(px - (ax + t * vx), lat - (ay + t * vy)))
        }
        return bedst
    }

    // Breddegrad og længdegrad på skift.

    private val danmark = listOf(
        // Jylland og Als, fra Skagen mod vest og syd
        doubleArrayOf(
            57.75, 10.64, 57.72, 10.58, 57.62, 10.35, 57.59, 9.96, 57.48, 9.80, 57.37, 9.71, 57.25, 9.58, 57.13, 9.20, 57.15, 9.03, 57.12, 8.60,
            57.04, 8.49, 56.85, 8.30, 56.70, 8.21, 56.37, 8.12, 56.00, 8.13, 55.81, 8.20, 55.56, 8.08, 55.47, 8.45, 55.33, 8.62, 55.10, 8.68,
            54.96, 8.68, 54.91, 8.65, 54.88, 9.00, 54.84, 9.25, 54.83, 9.42, 54.86, 9.60, 54.85, 9.95, 54.95, 10.05, 55.07, 9.95, 55.05, 9.75,
            55.04, 9.42, 55.10, 9.50, 55.25, 9.60, 55.40, 9.65, 55.49, 9.47, 55.57, 9.75, 55.71, 9.53, 55.72, 9.85, 55.71, 10.02, 55.86, 9.85,
            55.97, 10.25, 56.15, 10.21, 56.18, 10.45, 56.19, 10.68, 56.30, 10.95, 56.44, 10.96, 56.53, 10.82, 56.53, 10.60, 56.61, 10.30, 56.75, 10.33,
            56.99, 10.31, 57.10, 10.40, 57.33, 10.53, 57.44, 10.54,
        ),
        // Fyn
        doubleArrayOf(
            55.51, 9.73, 55.57, 10.09, 55.60, 10.30, 55.62, 10.62, 55.45, 10.66, 55.31, 10.80, 55.15, 10.75, 55.06, 10.61, 55.03, 10.40, 55.10, 10.24,
            55.13, 9.95, 55.27, 9.89, 55.40, 9.83,
        ),
        // Langeland og Ærø
        doubleArrayOf(55.13, 10.90, 55.08, 10.95, 54.90, 10.88, 54.73, 10.73, 54.78, 10.68, 54.95, 10.72, 55.05, 10.82),
        doubleArrayOf(54.92, 10.20, 54.88, 10.48, 54.84, 10.47, 54.86, 10.22),
        // Sjælland
        doubleArrayOf(
            55.33, 11.14, 55.45, 11.12, 55.52, 11.10, 55.68, 11.09, 55.74, 10.87, 55.72, 11.10, 55.80, 11.20, 55.90, 11.40, 55.99, 11.20, 55.97, 11.37,
            55.92, 11.67, 55.95, 11.76, 55.96, 11.85, 56.01, 11.96, 56.12, 12.31, 56.09, 12.46, 56.04, 12.61, 55.96, 12.54, 55.80, 12.58, 55.68, 12.60,
            55.62, 12.65, 55.60, 12.35, 55.46, 12.19, 55.35, 12.38, 55.30, 12.45, 55.20, 12.30, 55.12, 12.04, 55.01, 11.91, 55.03, 11.75, 55.18, 11.65,
            55.20, 11.40, 55.25, 11.29,
        ),
        // Lolland, Falster og Møn
        doubleArrayOf(54.83, 11.00, 54.92, 11.10, 54.95, 11.40, 54.90, 11.65, 54.80, 11.85, 54.66, 11.78, 54.69, 11.39, 54.65, 11.25, 54.72, 11.05),
        doubleArrayOf(54.95, 11.88, 54.88, 12.05, 54.70, 12.05, 54.56, 11.93, 54.68, 11.86, 54.85, 11.85),
        doubleArrayOf(55.00, 12.15, 55.03, 12.40, 54.97, 12.55, 54.93, 12.30),
        // Bornholm, Samsø og Læsø
        doubleArrayOf(55.30, 14.77, 55.24, 15.08, 55.10, 15.15, 54.99, 15.08, 55.05, 14.70, 55.20, 14.68),
        doubleArrayOf(55.98, 10.60, 55.85, 10.66, 55.75, 10.60, 55.85, 10.52),
        doubleArrayOf(57.32, 10.90, 57.30, 11.15, 57.22, 11.18, 57.24, 10.95),
    )

    private val naboer = listOf(
        // Sverige
        doubleArrayOf(
            57.80, 11.85, 57.70, 11.90, 57.40, 12.05, 57.10, 12.25, 56.90, 12.45, 56.67, 12.86, 56.50, 12.95, 56.43, 12.85, 56.30, 12.45, 56.20, 12.55,
            56.05, 12.69, 55.87, 12.83, 55.60, 12.98, 55.40, 12.85, 55.37, 13.15, 55.43, 13.82, 55.56, 14.35, 55.92, 14.29, 56.05, 14.58, 56.17, 14.86,
            56.15, 15.30, 57.80, 15.30,
        ),
        // Tyskland og Rügen
        doubleArrayOf(54.45, 8.85, 54.62, 8.82, 54.75, 8.62, 54.91, 8.65, 54.88, 9.00, 54.84, 9.25, 54.83, 9.42, 54.82, 9.85, 54.70, 10.03, 54.45, 10.10),
        doubleArrayOf(54.68, 13.43, 54.60, 13.65, 54.42, 13.70, 54.42, 13.10, 54.55, 13.15),
    )

    /** Limfjorden, Isefjord og Roskilde Fjord. */
    private val vand = listOf(
        doubleArrayOf(56.70, 8.22, 56.72, 8.50, 56.80, 8.85, 56.95, 9.10, 57.00, 9.40, 57.05, 9.75, 57.05, 9.92, 57.00, 10.15, 56.99, 10.30),
        doubleArrayOf(55.96, 11.82, 55.85, 11.80, 55.72, 11.75),
        doubleArrayOf(55.95, 11.92, 55.80, 12.02, 55.65, 12.08),
    )
}
