package dk.skaermro.logik

import dk.skaermro.model.Placering
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * Regnestykkerne bag kortet: hvor meget af kortet der skal vises, cirklen om
 * en placering, der viser, hvor nøjagtig den er, og teksterne under kortet.
 */

private const val JORDRADIUS = 6_371_000.0

/** Placeringer, der er mindre nøjagtige end det her, kommer som regel fra "omtrentlig placering". */
const val OMTRENTLIG_METER = 500f

/** Telefonen har kun lov til at sige omtrent, hvor den er (typisk ± 1-3 km). */
fun Placering.erOmtrentlig(): Boolean = noejagtighedMeter > OMTRENTLIG_METER

/** Et udsnit af kortet i grader. */
data class Omraade(val syd: Double, val vest: Double, val nord: Double, val oest: Double)

/** Grader nord-syd og øst-vest, der svarer til [meter] ved breddegraden [lat]. */
private fun grader(lat: Double, meter: Double): Pair<Double, Double> {
    val dLat = meter / JORDRADIUS * 180 / PI
    return dLat to dLat / cos(lat * PI / 180)
}

/**
 * Det udsnit af kortet, der viser alle placeringerne og cirklerne om dem.
 * Hver placering får mindst [minMeter] luft, så kortet ikke zoomer helt ind
 * på en enkelt husmur.
 */
fun omraade(placeringer: List<Placering>, minMeter: Double = 120.0): Omraade? {
    if (placeringer.isEmpty()) return null
    var syd = 90.0
    var nord = -90.0
    var vest = 180.0
    var oest = -180.0
    for (p in placeringer) {
        val (dLat, dLng) = grader(p.lat, max(p.noejagtighedMeter.toDouble(), minMeter))
        syd = min(syd, p.lat - dLat)
        nord = max(nord, p.lat + dLat)
        vest = min(vest, p.lng - dLng)
        oest = max(oest, p.lng + dLng)
    }
    return Omraade(syd, vest, nord, oest)
}

/**
 * Punkter (breddegrad, længdegrad) på en cirkel med radius [meter] om et sted.
 * Det første punkt gentages til sidst, så ringen er lukket.
 */
fun cirkel(lat: Double, lng: Double, meter: Double, punkter: Int = 64): List<Pair<Double, Double>> {
    val (dLat, dLng) = grader(lat, meter)
    return (0..punkter).map { i ->
        val v = 2 * PI * (i % punkter) / punkter
        (lat + dLat * sin(v)) to (lng + dLng * cos(v))
    }
}

/** "± 12 m" eller "± 1,6 km". */
fun noejagtighedTekst(meter: Float): String =
    if (meter < 1000) "± ${meter.roundToInt().coerceAtLeast(1)} m" else "± " + String.format(dansk, "%.1f km", meter / 1000)

/** "Vestergade 12, 8000 Aarhus C". Null, hvis der hverken er vej eller by. */
fun adresseTekst(vej: String?, nummer: String?, postnummer: String?, by: String?): String? {
    val gade = listOfNotNull(vej?.takeIf { it.isNotBlank() }, nummer?.takeIf { it.isNotBlank() }).joinToString(" ")
    val sted = listOfNotNull(postnummer?.takeIf { it.isNotBlank() }, by?.takeIf { it.isNotBlank() }).joinToString(" ")
    return listOf(gade, sted).filter { it.isNotEmpty() }.joinToString(", ").ifEmpty { null }
}

/** Koordinaterne, hvis telefonen ikke kan finde en adresse: "56.15720, 10.21070". */
fun koordinatTekst(lat: Double, lng: Double): String = String.format(java.util.Locale.ROOT, "%.5f, %.5f", lat, lng)
