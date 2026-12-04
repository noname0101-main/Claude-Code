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
}
