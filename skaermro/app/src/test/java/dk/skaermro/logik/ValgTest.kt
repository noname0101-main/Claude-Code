package dk.skaermro.logik

import dk.skaermro.model.Regler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

class ValgTest {

    private val zone = ZoneId.of("Europe/Copenhagen")

    @Test
    fun `en app står kun ét sted ad gangen`() {
        val r = Regler()
            .medAppValg("com.youtube", AppValg.Graense(30))
            .medAppValg("com.youtube", AppValg.Spaerret)
        assertEquals(AppValg.Spaerret, r.appValg("com.youtube"))
        assertTrue(r.appGraenser.isEmpty())

        val r2 = r.medAppValg("com.youtube", AppValg.AltidTilladt)
        assertEquals(listOf("com.youtube"), r2.altidTilladte)
        assertTrue(r2.blokerede.isEmpty())

        val r3 = r2.medAppValg("com.youtube", AppValg.Tilladt)
        assertEquals(Regler(), r3)
        assertEquals(AppValg.Graense(45), Regler().medAppValg("a", AppValg.Graense(45)).appValg("a"))
    }

    @Test
    fun `pause til i morgen rammer næste morgen`() {
        val aften = LocalDateTime.of(2026, 12, 4, 19, 0).atZone(zone)
        val nat = LocalDateTime.of(2026, 12, 5, 1, 0).atZone(zone)
        val syv = LocalTime.of(7, 0)
        assertEquals(LocalDateTime.of(2026, 12, 5, 7, 0).atZone(zone).toInstant().toEpochMilli(), naesteGang(syv, aften))
        // Klokken 1 om natten er "i morgen tidlig" samme dag.
        assertEquals(LocalDateTime.of(2026, 12, 5, 7, 0).atZone(zone).toInstant().toEpochMilli(), naesteGang(syv, nat))
        assertEquals(LocalTime.of(6, 30), morgen(Regler(sengetidFra = "20:00", sengetidTil = "06:30")))
        assertEquals(syv, morgen(Regler()))
    }

    @Test
    fun `pause og tavshed`() {
        assertTrue(erPaaPause(Regler(pauseTil = 2000), 1000))
        assertFalse(erPaaPause(Regler(pauseTil = 500), 1000))
        assertFalse(erPaaPause(Regler(), 1000))
        assertTrue(erTavs(null, 1000))
        assertTrue(erTavs(0, 1000))
        assertFalse(erTavs(1000, 1000 + TAVS_EFTER_MS))
        assertTrue(erTavs(1000, 1001 + TAVS_EFTER_MS))
    }

    @Test
    fun `appen har samme sikkerhedsregler som firebase-mappen`() {
        // Testene kører i app-mappen.
        val original = File("../firebase/firestore.rules").readText()
        val kopi = File("src/main/assets/firestore.rules").readText()
        assertEquals("Kopiér firebase/firestore.rules til app/src/main/assets/", original, kopi)
    }

    @Test
    fun `advarslen kommer, når der er 5 minutter eller mindre tilbage`() {
        val dag = java.time.LocalDate.of(2026, 12, 4)
        val r = Regler(dagligGraense = 60, appGraenser = mapOf("yt" to 30))
        // 26 minutter i YouTube: 4 minutter tilbage i appen.
        assertEquals("yt" to 4, snartBrugt("yt", dag, mapOf("yt" to 26 * MINUT), r, emptySet()))
        // 20 minutter i YouTube og 36 i spil: 4 tilbage af dagen, før appens grænse.
        assertEquals("dagen" to 4, snartBrugt("yt", dag, mapOf("yt" to 20 * MINUT, "spil" to 36 * MINUT), r, emptySet()))
        // Masser af tid tilbage, tiden er brugt, eller appen er altid tilladt: ingen advarsel.
        assertEquals(null, snartBrugt("yt", dag, mapOf("yt" to 10 * MINUT), r, emptySet()))
        assertEquals(null, snartBrugt("yt", dag, mapOf("yt" to 30 * MINUT), r, emptySet()))
        assertEquals(null, snartBrugt("yt", dag, mapOf("yt" to 26 * MINUT), r.copy(altidTilladte = listOf("yt")), emptySet()))
        // Ekstra tid flytter advarslen.
        assertEquals(null, snartBrugt("yt", dag, mapOf("yt" to 26 * MINUT), r.medEkstraTid(15, dag), emptySet()))
    }

    @Test
    fun `ugen har syv dage med i dag til sidst`() {
        val idag = java.time.LocalDate.of(2026, 12, 4)
        val uge = mapOf("2026-12-03" to 90, "2026-12-01" to 30, "2026-11-20" to 999)
        val dage = dk.skaermro.ui.ugeData(uge, idag, 45)
        assertEquals(7, dage.size)
        assertEquals(idag.minusDays(6), dage.first().first)
        assertEquals(idag to 45, dage.last())
        assertEquals(90, dage[5].second)
        assertEquals(null, dage[4].second)
        // Gennemsnittet er kun for hele dage, der er målt.
        assertEquals(60, dk.skaermro.ui.gennemsnit(dage, idag))
    }
}
