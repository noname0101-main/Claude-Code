package dk.familietavlen.logik

import dk.familietavlen.data.Lager
import dk.familietavlen.data.eksempelFamilie
import dk.familietavlen.model.Begivenhed
import dk.familietavlen.model.Beloenning
import dk.familietavlen.model.FamilieData
import dk.familietavlen.model.Medlem
import dk.familietavlen.model.Opgave
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.LocalTime

class FamilielogikTest {

    @get:Rule
    val mappe = TemporaryFolder()

    // Fredag den 4. december 2026
    private val fredag = LocalDate.of(2026, 12, 4)
    private val emma = Medlem("emma", "Emma", "👧", 0, erBarn = true)
    private val oskar = Medlem("oskar", "Oskar", "👦", 1, erBarn = true)
    private val familie = FamilieData(medlemmer = listOf(emma, oskar))

    @Test
    fun `fast opgave er kun med på sine ugedage`() {
        val opvask = Opgave("o", "Opvask", listOf(emma.id), ugedage = setOf(5)) // fredag
        val d = familie.gemOpgave(opvask)
        assertTrue(d.erAktuel(opvask, emma.id, fredag))
        assertFalse(d.erAktuel(opvask, emma.id, fredag.plusDays(1)))
        assertTrue(d.erAktuel(opvask, emma.id, fredag.plusDays(7)))
    }

    @Test
    fun `fast opgave starter forfra hver dag`() {
        val seng = Opgave("s", "Red seng", listOf(emma.id), ugedage = (1..7).toSet())
        val d = familie.gemOpgave(seng).markerUdfoert(seng, emma.id, fredag)
        assertNotNull(d.udfoertPaa(seng, emma.id, fredag))
        assertNull(d.udfoertPaa(seng, emma.id, fredag.plusDays(1)))
    }

    @Test
    fun `engangsopgave forsvinder dagen efter den er lavet`() {
        val garage = Opgave("g", "Ryd garagen", listOf(emma.id))
        val d = familie.gemOpgave(garage).markerUdfoert(garage, emma.id, fredag)
        assertTrue(d.erAktuel(garage, emma.id, fredag))
        assertFalse(d.erAktuel(garage, emma.id, fredag.plusDays(1)))
        // Indtil den er lavet, bliver den på listen.
        assertTrue(familie.gemOpgave(garage).erAktuel(garage, emma.id, fredag.plusDays(30)))
    }

    @Test
    fun `opgave til flere skal laves af hver af dem`() {
        val seng = Opgave("s", "Red seng", listOf(emma.id, oskar.id), point = 2, ugedage = (1..7).toSet())
        val d = familie.gemOpgave(seng).markerUdfoert(seng, emma.id, fredag)
        val dagens = d.dagensOpgaver(fredag)
        assertEquals(2, dagens.size)
        assertTrue(dagens.single { it.medlemId == emma.id }.erFaerdig)
        assertFalse(dagens.single { it.medlemId == oskar.id }.erFaerdig)
    }

    @Test
    fun `hvem som helst-opgave giver point til den, der gjorde den`() {
        val hund = Opgave("h", "Gå tur med hunden", emptyList(), point = 5, ugedage = (1..7).toSet())
        val d = familie.gemOpgave(hund).markerUdfoert(hund, oskar.id, fredag)
        assertEquals(5, d.saldo(oskar.id))
        assertEquals(0, d.saldo(emma.id))
        // Når den er taget, kan den ikke tages igen samme dag.
        val igen = d.markerUdfoert(hund, emma.id, fredag)
        assertEquals(0, igen.saldo(emma.id))
        assertTrue(igen.dagensOpgaver(fredag).single().erFaerdig)
    }

    @Test
    fun `afkrydsning kan fortrydes, og point forsvinder igen`() {
        val bord = Opgave("b", "Dæk bord", listOf(emma.id), point = 5, ugedage = (1..7).toSet())
        val d = familie.gemOpgave(bord).markerUdfoert(bord, emma.id, fredag)
        assertEquals(5, d.saldo(emma.id))
        val fortrudt = d.fortrydUdfoert(bord, emma.id, fredag)
        assertEquals(0, fortrudt.saldo(emma.id))
        // To klik samme dag giver ikke dobbelt point.
        assertEquals(5, d.markerUdfoert(bord, emma.id, fredag).saldo(emma.id))
    }

    @Test
    fun `belønning trækker point, men kun hvis der er nok`() {
        val bord = Opgave("b", "Dæk bord", listOf(emma.id), point = 10, ugedage = (1..7).toSet())
        val is_ = Beloenning("is", "Is", "🍦", 15)
        var d = familie.gemOpgave(bord).gemBeloenning(is_).markerUdfoert(bord, emma.id, fredag)
        assertFalse(d.kanIndloese(emma.id, is_))
        assertEquals(d, d.indloes(emma.id, is_, fredag))
        d = d.markerUdfoert(bord, emma.id, fredag.plusDays(1)).indloes(emma.id, is_, fredag.plusDays(1))
        assertEquals(5, d.saldo(emma.id))
        assertEquals(listOf(-15, 10, 10), d.pointhistorik(emma.id).map { it.point }.sorted())
    }

    @Test
    fun `ugens point tæller fra mandag til søndag`() {
        val bord = Opgave("b", "Dæk bord", listOf(emma.id), point = 5, ugedage = (1..7).toSet())
        var d = familie.gemOpgave(bord)
        // Søndag i sidste uge, mandag og fredag i denne uge
        for (dag in listOf(LocalDate.of(2026, 11, 29), LocalDate.of(2026, 11, 30), fredag)) {
            d = d.markerUdfoert(bord, emma.id, dag)
        }
        assertEquals(10, d.pointIUgen(emma.id, fredag))
        assertEquals(15, d.saldo(emma.id))
    }

    @Test
    fun `varer kommer ikke på listen to gange`() {
        var d = familie.tilfoejVare("Mælk").tilfoejVare("  mælk ").tilfoejVare("Ost")
        assertEquals(listOf("Mælk", "Ost"), d.varer.map { it.navn })
        assertEquals(2, d.varehistorik["mælk"])

        // En købt vare kommer tilbage på listen i stedet for at stå der to gange.
        val maelk = d.varer.first().id
        d = d.skiftVare(maelk).tilfoejVare("Mælk")
        assertEquals(1, d.varer.count { it.navn == "Mælk" })
        assertFalse(d.varer.single { it.navn == "Mælk" }.koebt)

        assertEquals(d, d.tilfoejVare("   "))
    }

    @Test
    fun `forslag viser ofte købte varer, som ikke står på listen`() {
        val d = familie.copy(varehistorik = mapOf("mælk" to 9, "æg" to 5, "ost" to 7)).tilfoejVare("Mælk")
        assertEquals(listOf("Ost", "Æg"), d.vareforslag())
    }

    @Test
    fun `ryd købte fjerner kun det, der er købt`() {
        var d = familie.tilfoejVare("Mælk").tilfoejVare("Ost")
        d = d.skiftVare(d.varer.first().id).rydKoebte()
        assertEquals(listOf("Ost"), d.varer.map { it.navn })
    }

    @Test
    fun `ugentlig aftale kommer igen samme ugedag`() {
        val fodbold = Begivenhed("f", "Fodbold", fredag, LocalTime.of(16, 30), ugentlig = true)
        val tandlaege = Begivenhed("t", "Tandlæge", fredag, LocalTime.of(8, 0))
        val d = familie.gemBegivenhed(fodbold).gemBegivenhed(tandlaege)
        assertEquals(listOf("Tandlæge", "Fodbold"), d.begivenhederPaa(fredag).map { it.titel })
        assertEquals(listOf("Fodbold"), d.begivenhederPaa(fredag.plusWeeks(3)).map { it.titel })
        assertTrue(d.begivenhederPaa(fredag.minusWeeks(1)).isEmpty())
        assertEquals(listOf(fredag, fredag.plusWeeks(1)), d.kommendeDage(fredag, 8).map { it.first })
    }

    @Test
    fun `når et medlem fjernes, forsvinder dets egne opgaver, men fælles bliver`() {
        val egen = Opgave("e", "Fodre fisken", listOf(emma.id))
        val faelles = Opgave("f", "Red seng", listOf(emma.id, oskar.id), ugedage = (1..7).toSet())
        val d = familie.gemOpgave(egen).gemOpgave(faelles).markerUdfoert(faelles, emma.id, fredag).sletMedlem(emma.id)
        assertEquals(listOf("Red seng"), d.opgaver.map { it.titel })
        assertEquals(listOf(oskar.id), d.opgaver.single().ansvarlige)
        assertTrue(d.udfoersler.isEmpty())
    }

    @Test
    fun `data gemmes og hentes igen uden at ændre sig`() {
        val fil = File(mappe.root, "familie.json")
        val lager = Lager(fil)
        assertEquals(FamilieData(), lager.hent())

        val data = eksempelFamilie(fredag)
        lager.gem(data)
        assertEquals(data, Lager(fil).hent())
        assertTrue(fil.readText().contains("\"2026-12-04\""))
        assertTrue(fil.readText().contains("\"16:30\""))
    }

    @Test
    fun `en ødelagt fil gemmes til side i stedet for at blive overskrevet`() {
        val fil = File(mappe.root, "familie.json")
        fil.writeText("{ det her er ikke json")
        assertEquals(FamilieData(), Lager(fil).hent())
        assertTrue(mappe.root.listFiles()!!.any { it.name.startsWith("familie.json.fejl-") })
    }

    @Test
    fun `eksempelfamilien hænger sammen`() {
        val d = eksempelFamilie(fredag)
        val ids = d.medlemmer.map { it.id }.toSet()
        assertTrue(d.opgaver.all { o -> o.ansvarlige.all { it in ids } })
        assertTrue(d.udfoersler.all { it.medlemId in ids && d.opgaver.any { o -> o.id == it.opgaveId } })
        assertTrue(d.medlemmer.filter { it.erBarn }.all { d.saldo(it.id) > 0 })
        assertTrue(d.dagensOpgaver(fredag).isNotEmpty())
        assertTrue(d.begivenhederPaa(fredag).isNotEmpty())
    }
}
