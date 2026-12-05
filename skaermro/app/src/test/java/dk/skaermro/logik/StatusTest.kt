package dk.skaermro.logik

import dk.skaermro.model.Barn
import dk.skaermro.model.Beskyttelse
import dk.skaermro.model.Regler
import dk.skaermro.model.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** Den store status øverst, nedtællingen, "Pause alle" og prikkortet over Danmark. */
class StatusTest {

    private val zone = ZoneId.of("Europe/Copenhagen")
    private val nu = LocalDateTime.of(2026, 12, 4, 16, 10).atZone(zone).toInstant().toEpochMilli()
    private val alt = Beskyttelse(true, true, true, true, true)

    private fun barn(navn: String, parret: Boolean = true, status: Status? = Status(opdateret = nu - 60_000, beskyttelse = alt)) =
        Barn(id = navn.lowercase(), navn = navn, emoji = "🦊", regler = Regler(), status = status, parret = parret)

    @Test
    fun `alle telefoner beskyttet`() {
        val s = familiestatus(listOf(barn("Emma"), barn("Oliver")), nu)
        assertEquals(Niveau.BESKYTTET, s.niveau)
        assertEquals("Beskyttet", s.titel)
        assertEquals("Alle 2 telefoner er beskyttet", s.tekst)
        assertEquals("Emmas telefon er beskyttet", familiestatus(listOf(barn("Emma")), nu).tekst)
    }

    @Test
    fun `den værste telefon bestemmer`() {
        val fra = barn("Oliver", status = Status(opdateret = nu - 60_000, beskyttelse = Beskyttelse(brugsadgang = true)))
        val s = familiestatus(listOf(barn("Emma"), fra), nu)
        assertEquals(Niveau.IKKE_BESKYTTET, s.niveau)
        assertEquals("Ikke beskyttet", s.titel)
        assertEquals("Beskyttelsen er slået fra på Olivers telefon", s.tekst)

        // En forbundet telefon uden tilladelser er heller ikke beskyttet.
        assertEquals(Niveau.IKKE_BESKYTTET, familiestatus(listOf(barn("Emma"), barn("Oliver", status = null)), nu).niveau)
        assertEquals("2 telefoner er ikke beskyttet", familiestatus(listOf(fra, barn("Ida", status = null)), nu).tekst)
    }

    @Test
    fun `tavse og uforbundne telefoner giver delvis beskyttelse`() {
        val tavs = barn("Oliver", status = Status(opdateret = nu - 5 * 60 * 60_000L, beskyttelse = alt))
        val s = familiestatus(listOf(barn("Emma"), tavs), nu)
        assertEquals(Niveau.DELVIST, s.niveau)
        assertEquals("Delvist beskyttet", s.titel)
        assertEquals("Olivers telefon meldte sig sidst for 5 t siden", s.tekst)

        assertEquals(Niveau.DELVIST, familiestatus(listOf(barn("Emma"), barn("Ida", parret = false, status = null)), nu).niveau)
    }

    @Test
    fun `ingen børn eller ingen forbundne telefoner`() {
        assertEquals(Niveau.INGEN, familiestatus(emptyList(), nu).niveau)
        assertEquals("Ingen børn endnu", familiestatus(emptyList(), nu).titel)
        val s = familiestatus(listOf(barn("Ida", parret = false, status = null)), nu)
        assertEquals(Niveau.INGEN, s.niveau)
        assertEquals("Forbind Idas telefon med en QR-kode", s.tekst)
    }

    @Test
    fun `nedtælling til pausen slutter`() {
        assertEquals("00:24:13", nedtaelling(24 * 60_000L + 13_000))
        assertEquals("01:00:00", nedtaelling(60 * 60_000L))
        // Et halvt sekund tilbage er stadig et sekund, og bagefter er det nul.
        assertEquals("00:00:01", nedtaelling(500))
        assertEquals("00:00:00", nedtaelling(-3_000))
    }

    @Test
    fun `pause i minutter eller til i morgen`() {
        val aften = LocalDateTime.of(2026, 12, 4, 19, 0).atZone(zone)
        val start = aften.toInstant().toEpochMilli()
        assertEquals(start + 30 * 60_000L, Regler().medPause(30, aften).pauseTil)
        val morgen = LocalDateTime.of(2026, 12, 5, 7, 30).atZone(zone).toInstant().toEpochMilli()
        assertEquals(morgen, Regler(sengetidFra = "20:30", sengetidTil = "07:30").medPause(null, aften).pauseTil)
    }

    @Test
    fun `prikkortet kender Danmark`() {
        val kbh = 55.6761 to 12.5683
        val odense = 55.3959 to 10.3883
        val aarhus = 56.1572 to 10.2107
        val roenne = 55.1037 to 14.7065
        listOf(kbh, odense, aarhus, roenne, 56.4 to 9.2).forEach { (lat, lng) ->
            assertEquals("$lat, $lng", Prikkort.DANMARK, Prikkort.hvad(lat, lng))
        }
        // Kattegat, Nordsøen og Limfjorden er hav; Malmø og Flensborg er nabolande.
        assertEquals(Prikkort.HAV, Prikkort.hvad(56.6, 11.5))
        assertEquals(Prikkort.HAV, Prikkort.hvad(56.0, 7.5))
        assertEquals(Prikkort.HAV, Prikkort.hvad(57.05, 9.75))
        assertEquals(Prikkort.NABO, Prikkort.hvad(55.60, 13.10))
        assertEquals(Prikkort.NABO, Prikkort.hvad(54.70, 9.30))

        assertNotNull(Prikkort.sted(kbh.first, kbh.second))
        assertNull(Prikkort.sted(48.85, 2.35))
        assertEquals(Prikkort.raekker, Prikkort.prikker.size)
        assertEquals(Prikkort.KOLONNER, Prikkort.prikker.first().size)
    }
}
