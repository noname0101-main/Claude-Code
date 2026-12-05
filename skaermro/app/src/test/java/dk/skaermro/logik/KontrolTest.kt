package dk.skaermro.logik

import dk.skaermro.model.AppInfo
import dk.skaermro.model.Haendelse
import dk.skaermro.model.HaendelsesType
import dk.skaermro.model.Regler
import dk.skaermro.model.Status
import dk.skaermro.sky.barnFra
import dk.skaermro.sky.haendelseFra
import dk.skaermro.sky.reglerFra
import dk.skaermro.sky.statusFra
import dk.skaermro.sky.tilAppListe
import dk.skaermro.sky.tilMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset

/** Skærmro 1.3: nye apps, app-butikker, kategorier og skoletid. */
class KontrolTest {

    // Fredag den 4. december 2026
    private val fredag = LocalDate.of(2026, 12, 4)
    private fun kl(t: Int, m: Int = 0, dag: LocalDate = fredag) = LocalDateTime.of(dag, LocalTime.of(t, m))
    private fun ms(tid: LocalDateTime) = tid.toInstant(ZoneOffset.UTC).toEpochMilli()
    private val system = setOf("dk.skaermro", "com.android.launcher", "com.google.android.packageinstaller")

    private fun afgoer(pakke: String, tid: LocalDateTime, regler: Regler, fakta: AppFakta = AppFakta()) =
        afgoer(pakke, tid, ms(tid), emptyMap(), regler, system, fakta)

    // ---------------- Skoletid ----------------

    private val skole = Regler(skoletidFra = "08:00", skoletidTil = "14:00")

    @Test
    fun `skoletid spærrer på hverdage i tidsrummet`() {
        assertEquals(Afgoerelse.Spaerret(Grund.SKOLETID, LocalTime.of(14, 0)), afgoer("com.roblox.client", kl(10), skole))
        assertEquals(Afgoerelse.Tilladt, afgoer("com.roblox.client", kl(7, 59), skole))
        assertEquals(Afgoerelse.Tilladt, afgoer("com.roblox.client", kl(14), skole))
        // Lørdag er der ingen skole.
        assertEquals(Afgoerelse.Tilladt, afgoer("com.roblox.client", kl(10, dag = fredag.plusDays(1)), skole))
    }

    @Test
    fun `telefon og apps, der altid er tilladt, virker i skoletiden`() {
        assertEquals(Afgoerelse.Tilladt, afgoer("com.android.launcher", kl(10), skole))
        assertEquals(Afgoerelse.Tilladt, afgoer("dk.skole.app", kl(10), skole.copy(altidTilladte = listOf("dk.skole.app"))))
    }

    @Test
    fun `skoledage kan vælges`() {
        val kunMandag = skole.copy(skoledage = listOf(1))
        assertFalse(erSkoletid(kunMandag, kl(10)))
        assertTrue(erSkoletid(kunMandag, kl(10, dag = LocalDate.of(2026, 12, 7))))
    }

    @Test
    fun `skoletid hen over midnat hører til dagen, den startede`() {
        val nat = Regler(skoletidFra = "22:00", skoletidTil = "02:00", skoledage = listOf(5)) // fredag
        assertTrue(erSkoletid(nat, kl(23)))
        assertTrue(erSkoletid(nat, kl(1, dag = fredag.plusDays(1)))) // natten til lørdag
        assertFalse(erSkoletid(nat, kl(1))) // natten til fredag hører til torsdag
    }

    // ---------------- Kategorier ----------------

    private val spil = AppFakta(kategori = Kategori.SPIL)

    @Test
    fun `en spærret kategori spærrer appen`() {
        val r = Regler(spaerredeKategorier = listOf("spil"))
        assertEquals(Afgoerelse.Spaerret(Grund.KATEGORI, kategori = Kategori.SPIL), afgoer("com.roblox.client", kl(12), r, spil))
        assertEquals(Afgoerelse.Tilladt, afgoer("com.whatsapp", kl(12), r, AppFakta()))
        assertEquals(Afgoerelse.Tilladt, afgoer("com.youtube", kl(12), r, AppFakta(kategori = Kategori.VIDEO)))
    }

    @Test
    fun `godkendte apps og apps med tidsgrænse er undtaget fra kategorien`() {
        val r = Regler(spaerredeKategorier = listOf("spil"))
        assertEquals(Afgoerelse.Tilladt, afgoer("com.roblox.client", kl(12), r.copy(godkendte = listOf("com.roblox.client")), spil))
        assertEquals(Afgoerelse.Tilladt, afgoer("com.roblox.client", kl(12), r.copy(appGraenser = mapOf("com.roblox.client" to 30)), spil))
        assertEquals(Afgoerelse.Tilladt, afgoer("com.roblox.client", kl(12), r.copy(altidTilladte = listOf("com.roblox.client")), spil))
    }

    @Test
    fun `kategorien findes ud fra kendte apps og det, appen selv siger`() {
        assertEquals(Kategori.SOCIALE, kategoriFor("com.zhiliaoapp.musically", ANDROID_VIDEO, false, false, false))
        assertEquals(Kategori.VIDEO, kategoriFor("com.google.android.youtube", -1, false, false, false))
        assertEquals(Kategori.BROWSER, kategoriFor("org.example.browser", -1, false, true, false))
        assertEquals(Kategori.KAMERA, kategoriFor("org.example.kamera", -1, false, false, true))
        assertEquals(Kategori.SPIL, kategoriFor("org.example.spil", -1, true, false, false))
        assertEquals(Kategori.SPIL, kategoriFor("org.example.spil", ANDROID_SPIL, false, false, false))
        assertEquals(Kategori.SOCIALE, kategoriFor("org.example.chat", ANDROID_SOCIAL, false, false, false))
        assertNull(kategoriFor("org.example.lommeregner", -1, false, false, false))
        assertEquals(Kategori.SPIL, Kategori.fra("spil"))
        assertNull(Kategori.fra("ukendt"))
    }

    // ---------------- Nye apps ----------------

    private val godkendelse = Regler(nyeAppsFra = 1_000L)
    private val ny = AppFakta(ny = true)

    @Test
    fun `en ny app venter, til forældrene siger ja`() {
        assertEquals(Afgoerelse.Spaerret(Grund.IKKE_GODKENDT), afgoer("com.nyt.spil", kl(12), godkendelse, ny))
        assertEquals(Afgoerelse.Tilladt, afgoer("com.nyt.spil", kl(12), godkendelse.givLov("com.nyt.spil"), ny))
        assertEquals(Afgoerelse.Tilladt, afgoer("com.gammel.app", kl(12), godkendelse, AppFakta()))
        // Er godkendelse slået fra, er nye apps tilladt.
        assertEquals(Afgoerelse.Tilladt, afgoer("com.nyt.spil", kl(12), Regler(), ny))
        // Forældrene kan også spærre den.
        assertEquals(Afgoerelse.Spaerret(Grund.BLOKERET), afgoer("com.nyt.spil", kl(12), godkendelse.spaerApp("com.nyt.spil"), ny))
    }

    @Test
    fun `apps, der venter, set fra barnets og forældrenes telefon`() {
        val apps = listOf("com.gammel", "com.ny", "com.ny2", "com.godkendt")
        val r = godkendelse.copy(godkendte = listOf("com.godkendt"), blokerede = listOf("com.ny2"))
        assertEquals(listOf("com.ny"), venterPaaLov(apps, setOf("com.gammel"), r))
        assertEquals(emptyList<String>(), venterPaaLov(apps, emptySet(), Regler()))
        // Forælderen har lige sagt ja; barnets status er ikke opdateret endnu.
        assertEquals(emptyList<String>(), r.givLov("com.ny").venterStadig(listOf("com.ny")))
    }

    @Test
    fun `givLov fjerner en spærring og spaerApp fjerner lov`() {
        val r = Regler(blokerede = listOf("a"))
        val ja = r.givLov("a")
        assertEquals(AppValg.Tilladt, ja.appValg("a"))
        assertEquals(listOf("a"), ja.godkendte)
        assertEquals(ja, ja.givLov("a"))
        val nej = ja.spaerApp("a")
        assertEquals(AppValg.Spaerret, nej.appValg("a"))
        assertEquals(emptyList<String>(), nej.godkendte)
    }

    @Test
    fun `appens ark giver kun lov, når appen kræver det`() {
        val r = Regler()
        assertEquals(emptyList<String>(), r.gemAppValg("a", AppValg.Tilladt, kraeverLov = false).godkendte)
        assertEquals(listOf("a"), r.gemAppValg("a", AppValg.Tilladt, kraeverLov = true).godkendte)
        assertEquals(mapOf("a" to 30), r.gemAppValg("a", AppValg.Graense(30), kraeverLov = true).appGraenser)
    }

    @Test
    fun `godkendelse slået til husker tidspunktet`() {
        val til = Regler().medGodkendelse(true, 5_000L)
        assertEquals(5_000L, til.nyeAppsFra)
        assertEquals(5_000L, til.medGodkendelse(true, 9_000L).nyeAppsFra)
        assertNull(til.medGodkendelse(false, 9_000L).nyeAppsFra)
        assertEquals(Regler(nyeAppsFra = 7L, butikLaast = true), nyeRegler(7L))
    }

    // ---------------- App-butikker ----------------

    @Test
    fun `app-butikken kræver lov og kan åbnes en halv time`() {
        val butik = AppFakta(butik = true)
        val laast = Regler(butikLaast = true)
        val nu = kl(12)
        assertEquals(Afgoerelse.Spaerret(Grund.APP_BUTIK), afgoer("com.android.vending", nu, laast, butik))
        // Installationsprogrammet hører til systemet, men spærres alligevel.
        assertEquals(Afgoerelse.Spaerret(Grund.APP_BUTIK), afgoer("com.google.android.packageinstaller", nu, laast, butik))
        assertEquals(Afgoerelse.Tilladt, afgoer("com.android.vending", nu, Regler(), butik))
        val aaben = laast.aabnButik(ms(nu))
        assertEquals(Afgoerelse.Tilladt, afgoer("com.android.vending", nu, aaben, butik))
        assertEquals(Afgoerelse.Spaerret(Grund.APP_BUTIK), afgoer("com.android.vending", nu.plusMinutes(31), aaben, butik))
        assertEquals(Afgoerelse.Spaerret(Grund.APP_BUTIK), afgoer("com.android.vending", nu, aaben.lukButik(), butik))
        // Forældrenes eget "altid tilladt" går forud.
        assertEquals(Afgoerelse.Tilladt, afgoer("com.android.vending", nu, laast.copy(altidTilladte = listOf("com.android.vending")), butik))
    }

    // ---------------- Anmodninger ----------------

    private fun h(id: String, type: HaendelsesType, tid: Long, pakke: String? = null, svar: String? = null) =
        Haendelse(id, type, "tekst", tid, pakke, svar)

    @Test
    fun `barnet kan bede om det, der giver mening`() {
        assertEquals(Anmodning.MERE_TID, anmodningFor(Grund.DAGLIG_GRAENSE))
        assertEquals(Anmodning.LOV, anmodningFor(Grund.IKKE_GODKENDT))
        assertEquals(Anmodning.LOV, anmodningFor(Grund.KATEGORI))
        assertEquals(Anmodning.BUTIK, anmodningFor(Grund.APP_BUTIK))
        assertNull(anmodningFor(Grund.SKOLETID))
        assertNull(anmodningFor(Grund.SENGETID))
        assertEquals("Emma beder om lov til at bruge Roblox.", anmodningsTekst("Emma", Anmodning.LOV, "Roblox"))
    }

    @Test
    fun `ubesvarede anmodninger vises én gang og forsvinder igen`() {
        val nu = 100 * 60 * 60_000L
        val liste = listOf(
            h("1", HaendelsesType.GODKEND_APP, nu - 1000, "com.roblox.client"),
            h("2", HaendelsesType.GODKEND_APP, nu - 2000, "com.roblox.client"),
            h("3", HaendelsesType.ANMODNING, nu - 4 * 60 * 60_000L, "com.youtube"), // for gammel
            h("4", HaendelsesType.BUTIK, nu - 3000, "com.android.vending", svar = "nej"),
            h("5", HaendelsesType.NY_APP, nu - 500, "com.roblox.client"),
        )
        assertEquals(listOf("1"), ubesvarede(liste, nu).map { it.id })
        assertEquals(listOf("1", "2"), magen(liste[0], liste).map { it.id })
    }

    @Test
    fun `det, der venter på forældrene`() {
        val nu = 100 * 60 * 60_000L
        val r = Regler(nyeAppsFra = 1L, butikLaast = true, spaerredeKategorier = listOf("spil"))
        val liste = listOf(
            h("1", HaendelsesType.GODKEND_APP, nu - 1000, "com.ny"),
            h("2", HaendelsesType.GODKEND_APP, nu - 2000, "com.roblox.client"),
            h("3", HaendelsesType.BUTIK, nu - 3000, "com.android.vending"),
        )
        val s = spoergsmaal(r, listOf("com.ny"), liste, nu)
        assertEquals(listOf("a:2", "a:3", "ny:com.ny"), s.map { it.noegle })
        // Barnets anmodning om den nye app hører til appen.
        assertEquals(listOf("1"), s.last().anmodninger.map { it.id })
        // Er butikken åben, er anmodningen om butikken klaret.
        assertEquals(listOf("a:2", "ny:com.ny"), spoergsmaal(r.aabnButik(nu), listOf("com.ny"), liste, nu).map { it.noegle })
    }

    @Test
    fun `barnet får besked, når forældrene siger ja`() {
        val dag = fredag
        val foer = Regler(nyeAppsFra = 1L, butikLaast = true)
        val nu = foer.givLov("com.ny").aabnButik(1_000L).medEkstraTid(15, dag)
        assertEquals(
            listOf(Nyhed.AppGodkendt("com.ny"), Nyhed.ButikAaben(1_000L + 30 * MINUT), Nyhed.EkstraTid(15)),
            nyheder(foer, nu, dag, 1_000L),
        )
        assertEquals(emptyList<Nyhed>(), nyheder(nu, nu, dag, 1_000L))
    }

    // ---------------- Firestore ----------------

    @Test
    fun `de nye regler kommer helskindede gennem Firestore`() {
        val r = Regler(
            nyeAppsFra = 123L,
            godkendte = listOf("a"),
            butikLaast = true,
            butikAabenTil = 456L,
            spaerredeKategorier = listOf("spil", "sociale"),
            skoletidFra = "08:00",
            skoletidTil = "14:00",
            skoledage = listOf(1, 3, 5),
        )
        assertEquals(r, reglerFra(r.tilMap()))
        // Gamle regler uden de nye felter giver standardværdierne.
        assertEquals(Regler(), reglerFra(mapOf("dagligGraense" to null)))
        val s = Status(opdateret = 1, venter = listOf("com.ny"))
        assertEquals(s, statusFra(s.tilMap()))
        val apps = listOf(AppInfo("com.roblox.client", "Roblox", "spil"), AppInfo("com.lommeregner", "Lommeregner"))
        assertEquals(apps.sortedBy { it.navn.lowercase() }, barnFra("b", mapOf("apps" to apps.tilAppListe())).apps)
        assertEquals(
            Haendelse("h", HaendelsesType.BUTIK, "t", 5L, "com.android.vending", "ja"),
            haendelseFra("h", mapOf("type" to "butik", "tekst" to "t", "tid" to 5L, "pakke" to "com.android.vending", "svar" to "ja")),
        )
    }
}
