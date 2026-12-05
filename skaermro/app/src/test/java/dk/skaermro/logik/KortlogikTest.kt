package dk.skaermro.logik

import dk.skaermro.model.Placering
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt

/** Udsnittet af kortet, nøjagtighedscirklen og teksterne under kortet. */
class KortlogikTest {

    private val aarhus = Placering(56.1572, 10.2107, 12f, 0)
    private val kbh = Placering(55.6761, 12.5683, 40f, 0)

    /** Afstand i meter mellem to nære punkter (fladt kort er nøjagtigt nok her). */
    private fun meter(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val y = (lat2 - lat1) * PI / 180 * 6_371_000
        val x = (lng2 - lng1) * PI / 180 * 6_371_000 * cos(lat1 * PI / 180)
        return sqrt(x * x + y * y)
    }

    @Test
    fun `cirklen har den rigtige radius og er lukket`() {
        val ring = cirkel(aarhus.lat, aarhus.lng, 250.0)
        assertEquals(65, ring.size)
        assertEquals(ring.first(), ring.last())
        ring.forEach { (lat, lng) -> assertEquals(250.0, meter(aarhus.lat, aarhus.lng, lat, lng), 1.0) }
    }

    @Test
    fun `udsnittet viser alle telefoner med luft omkring`() {
        assertNull(omraade(emptyList()))

        // Én nøjagtig placering: mindst 120 m til hver side, så kortet ikke zoomer helt ind.
        val en = omraade(listOf(aarhus))!!
        assertEquals(120.0, meter(aarhus.lat, aarhus.lng, en.nord, aarhus.lng), 0.5)
        assertEquals(120.0, meter(aarhus.lat, aarhus.lng, aarhus.lat, en.oest), 0.5)

        // En omtrentlig placering: hele cirklen skal kunne ses.
        val omtrent = omraade(listOf(aarhus.copy(noejagtighedMeter = 2000f)))!!
        assertEquals(2000.0, meter(aarhus.lat, aarhus.lng, omtrent.syd, aarhus.lng), 1.0)

        // To byer: udsnittet går fra København til Aarhus.
        val begge = omraade(listOf(aarhus, kbh))!!
        assertTrue(begge.nord > aarhus.lat && begge.syd < kbh.lat)
        assertTrue(begge.vest < aarhus.lng && begge.oest > kbh.lng)
    }

    @Test
    fun `omtrentlig placering`() {
        assertFalse(aarhus.erOmtrentlig())
        assertFalse(aarhus.copy(noejagtighedMeter = 500f).erOmtrentlig())
        assertTrue(aarhus.copy(noejagtighedMeter = 1600f).erOmtrentlig())
    }

    @Test
    fun `tekster under kortet`() {
        assertEquals("± 12 m", noejagtighedTekst(12.4f))
        assertEquals("± 1 m", noejagtighedTekst(0.2f))
        assertEquals("± 1,6 km", noejagtighedTekst(1600f))
        assertEquals("Vestergade 12, 8000 Aarhus C", adresseTekst("Vestergade", "12", "8000", "Aarhus C"))
        assertEquals("Vestergade, 8000 Aarhus C", adresseTekst("Vestergade", null, "8000", "Aarhus C"))
        assertEquals("Aarhus C", adresseTekst(null, "", null, "Aarhus C"))
        assertNull(adresseTekst(null, null, " ", null))
        assertEquals("56.15720, 10.21070", koordinatTekst(56.1572, 10.2107))
    }
}
