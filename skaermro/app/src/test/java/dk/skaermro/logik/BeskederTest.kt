package dk.skaermro.logik

import dk.skaermro.model.Barn
import dk.skaermro.model.Haendelse
import dk.skaermro.model.HaendelsesType
import dk.skaermro.model.Regler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Skærmro 1.4: beskeder med det samme og svar direkte fra notifikationen. */
class BeskederTest {

    private val nu = 1_765_000_000_000L
    private val dag = LocalDate.of(2026, 12, 5)
    private val min = 60_000L
    private val time = 60 * min

    private fun h(
        id: String,
        type: HaendelsesType = HaendelsesType.ANMODNING,
        tid: Long = nu - min,
        pakke: String? = "com.google.android.youtube",
        svar: String? = null,
    ) = Haendelse(id, type, "tekst", tid, pakke, svar)

    // ---------------- Hvad der vises ----------------

    @Test
    fun enNyAnmodningVisesMedDetSamme() {
        assertTrue(skalVises(h("a"), vist = emptySet(), efter = nu, live = true, nuMs = nu))
    }

    @Test
    fun liveVirkerOgsaaNaarBarnetsUrGaarBagud() {
        // Barnets ur går 5 minutter bagud, så hændelsen ser ud til at være fra før den sidste viste.
        assertTrue(skalVises(h("a", tid = nu - 5 * min), vist = emptySet(), efter = nu - min, live = true, nuMs = nu))
    }

    @Test
    fun detSammeVisesIkkeToGange() {
        assertFalse(skalVises(h("a"), vist = setOf("a"), efter = 0, live = true, nuMs = nu))
        assertFalse(skalVises(h("a"), vist = setOf("a"), efter = 0, live = false, nuMs = nu))
    }

    @Test
    fun parringOgBesvaredeVisesIkke() {
        assertFalse(skalVises(h("p", type = HaendelsesType.PARRET, pakke = null), emptySet(), 0, true, nu))
        assertFalse(skalVises(h("a", svar = JA), emptySet(), 0, true, nu))
    }

    @Test
    fun detDerLaaIForvejenVisesKunEfterGraensen() {
        assertFalse(skalVises(h("gammel", tid = nu - 2 * time), emptySet(), efter = nu - time, live = false, nuMs = nu))
        assertTrue(skalVises(h("ny", tid = nu - 10 * min), emptySet(), efter = nu - time, live = false, nuMs = nu))
    }

    @Test
    fun forGamleAnmodningerVisesIkkeBagefter() {
        // Telefonen har været slukket. Mere tid for 4 timer siden er ikke aktuelt længere; lov til en app er.
        assertFalse(skalVises(h("tid", tid = nu - 4 * time), emptySet(), efter = 0, live = false, nuMs = nu))
        assertTrue(skalVises(h("lov", type = HaendelsesType.GODKEND_APP, tid = nu - 4 * time), emptySet(), efter = 0, live = false, nuMs = nu))
        assertFalse(skalVises(h("lov", type = HaendelsesType.GODKEND_APP, tid = nu - 25 * time), emptySet(), efter = 0, live = false, nuMs = nu))
    }

    @Test
    fun gamleHaendelserDerDukkerOpVisesIkke() {
        assertFalse(skalVises(h("a", type = HaendelsesType.NY_APP, tid = nu - 2 * BESKED_GAELDER_MS), emptySet(), 0, live = true, nuMs = nu))
    }

    // ---------------- Notifikationernes nøgler ----------------

    @Test
    fun gentagneAnmodningerDelerNotifikation() {
        assertEquals(beskedNoegle("emma", h("a")), beskedNoegle("emma", h("b")))
        assertTrue(beskedNoegle("emma", h("a")) != beskedNoegle("emma", h("a", pakke = "com.roblox.client")))
        assertTrue(beskedNoegle("emma", h("a")) != beskedNoegle("oliver", h("a")))
        // Almindelige hændelser har hver sin.
        val g1 = h("g1", type = HaendelsesType.GRAENSE_NAAET)
        val g2 = h("g2", type = HaendelsesType.GRAENSE_NAAET)
        assertTrue(beskedNoegle("emma", g1) != beskedNoegle("emma", g2))
    }

    @Test
    fun bedOmLovErstatterBeskedenOmDenNyeApp() {
        val ny = h("n", type = HaendelsesType.NY_APP, pakke = "com.supercell.brawlstars")
        val lov = h("l", type = HaendelsesType.GODKEND_APP, pakke = "com.supercell.brawlstars")
        assertEquals(beskedNoegle("emma", ny), erstatter("emma", lov))
        assertNull(erstatter("emma", ny))
        assertNull(erstatter("emma", h("a")))
    }

    @Test
    fun beskederOmNyeAppsRyddesNaarDeErKlaret() {
        val p = "com.supercell.brawlstars"
        val venter = Regler(nyeAppsFra = 1)
        val emma = Barn(id = "emma", navn = "Emma", emoji = "🦊", regler = venter)
        val noegler = listOf("emma|ny|$p", "emma|anmodning|x", "oliver|ny|$p", "emma|abc")
        assertEquals(emptyList<String>(), klaredeBeskeder(noegler, listOf(emma)))
        assertEquals(listOf("emma|ny|$p"), klaredeBeskeder(noegler, listOf(emma.copy(regler = venter.givLov(p)))))
        assertEquals(listOf("emma|ny|$p"), klaredeBeskeder(noegler, listOf(emma.copy(regler = venter.spaerApp(p)))))
    }

    // ---------------- Knapperne ----------------

    @Test
    fun knapperPrAnmodning() {
        val r = Regler(nyeAppsFra = 1)
        assertEquals(listOf(HurtigtSvar.AFVIS, HurtigtSvar.PLUS_15, HurtigtSvar.PLUS_30), hurtigeSvar(h("a"), r))
        assertEquals(listOf(HurtigtSvar.AFVIS, HurtigtSvar.TILLAD), hurtigeSvar(h("a", type = HaendelsesType.GODKEND_APP), r))
        assertEquals(listOf(HurtigtSvar.AFVIS, HurtigtSvar.AABN_BUTIK), hurtigeSvar(h("a", type = HaendelsesType.BUTIK, pakke = "com.android.vending"), r))
        assertEquals(listOf(HurtigtSvar.SPAER, HurtigtSvar.TILLAD), hurtigeSvar(h("a", type = HaendelsesType.NY_APP), r))
        assertEquals(emptyList<HurtigtSvar>(), hurtigeSvar(h("a", type = HaendelsesType.GRAENSE_NAAET), r))
        assertEquals(emptyList<HurtigtSvar>(), hurtigeSvar(h("a", svar = NEJ), r))
    }

    @Test
    fun nyAppUdenGodkendelseHarIngenKnapper() {
        val ny = h("a", type = HaendelsesType.NY_APP)
        assertEquals(emptyList<HurtigtSvar>(), hurtigeSvar(ny, Regler()))
        assertEquals(emptyList<HurtigtSvar>(), hurtigeSvar(ny, Regler(nyeAppsFra = 1).givLov(ny.pakke!!)))
    }

    @Test
    fun svaretAendrerReglerneSomIAppen() {
        val r = Regler(dagligGraense = 120, nyeAppsFra = 1, butikLaast = true)
        assertNull(r.medHurtigtSvar(HurtigtSvar.AFVIS, "x", dag, nu))
        assertEquals(15, ekstraMinutter(r.medHurtigtSvar(HurtigtSvar.PLUS_15, null, dag, nu)!!, dag))
        // Har barnet allerede fået ekstra tid i dag, lægges det oveni.
        val allerede = r.medEkstraTid(15, dag)
        assertEquals(45, ekstraMinutter(allerede.medHurtigtSvar(HurtigtSvar.PLUS_30, null, dag, nu)!!, dag))
        assertEquals(r.givLov("x"), r.medHurtigtSvar(HurtigtSvar.TILLAD, "x", dag, nu))
        assertEquals(AppValg.Spaerret, r.medHurtigtSvar(HurtigtSvar.SPAER, "x", dag, nu)!!.appValg("x"))
        assertFalse(erButikLaast(r.medHurtigtSvar(HurtigtSvar.AABN_BUTIK, null, dag, nu)!!, nu + 29 * min))
        assertNull(r.medHurtigtSvar(HurtigtSvar.TILLAD, null, dag, nu))
    }

    @Test
    fun svaretGaelderAlleAnmodningerOmDetSamme() {
        val a = h("a")
        val b = h("b", tid = nu - 20 * min)
        val andenApp = h("c", pakke = "com.roblox.client")
        val besvaret = h("d", svar = NEJ)
        assertEquals(setOf("a", "b"), besvares(a, listOf(a, b, andenApp, besvaret)).map { it.id }.toSet())
        // Hændelsen selv er med, også hvis den ikke er i listen.
        assertEquals(listOf("a"), besvares(a, emptyList()).map { it.id })
        // Svaret på en ny app gælder barnets anmodninger om lov til den.
        val p = "com.supercell.brawlstars"
        val ny = h("n", type = HaendelsesType.NY_APP, pakke = p)
        val lov = h("l", type = HaendelsesType.GODKEND_APP, pakke = p)
        assertEquals(listOf("l"), besvares(ny, listOf(ny, lov, a)).map { it.id })
        assertEquals(emptyList<Haendelse>(), besvares(h("g", type = HaendelsesType.GRAENSE_NAAET), listOf(a)))
    }

    @Test
    fun knappernesNoeglerErEntydige() {
        assertEquals(HurtigtSvar.entries.size, HurtigtSvar.entries.map { it.noegle }.toSet().size)
        HurtigtSvar.entries.forEach { assertEquals(it, HurtigtSvar.fra(it.noegle)) }
        assertNull(HurtigtSvar.fra("noget andet"))
        assertTrue(HurtigtSvar.entries.all { it.svar == JA || it.svar == NEJ })
    }

    @Test
    fun bekraeftelser() {
        assertEquals("Emma har fået 30 minutter mere i dag.", svarTekst(HurtigtSvar.PLUS_30, "Emma", "YouTube"))
        assertEquals("Emma må nu bruge Brawl Stars.", svarTekst(HurtigtSvar.TILLAD, "Emma", "Brawl Stars"))
        assertEquals("Appen er spærret på Emmas telefon.", svarTekst(HurtigtSvar.SPAER, "Emma", null))
    }
}
