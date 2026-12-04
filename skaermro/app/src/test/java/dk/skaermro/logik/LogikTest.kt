package dk.skaermro.logik

import dk.skaermro.model.Beskyttelse
import dk.skaermro.model.Regler
import dk.skaermro.model.Status
import dk.skaermro.model.AppBrug
import dk.skaermro.opsaetning.FirebaseKonfig
import dk.skaermro.opsaetning.KonfigFejl
import dk.skaermro.opsaetning.QrIndhold
import dk.skaermro.opsaetning.laesGoogleServices
import dk.skaermro.sky.barnFra
import dk.skaermro.sky.reglerFra
import dk.skaermro.sky.statusFra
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

class LogikTest {

    private val dag = LocalDate.of(2026, 12, 4)
    private fun kl(t: Int, m: Int = 0) = LocalDateTime.of(dag, LocalTime.of(t, m))
    private fun ms(tid: LocalDateTime) = tid.toInstant(ZoneOffset.UTC).toEpochMilli()
    private val system = setOf("dk.skaermro", "com.android.launcher")
    private fun min(n: Int) = n * MINUT

    private fun afgoer(pakke: String, tid: LocalDateTime, forbrug: Map<String, Long>, regler: Regler) =
        afgoer(pakke, tid, ms(tid), forbrug, regler, system)

    @Test
    fun `uden regler er alt tilladt`() {
        assertEquals(Afgoerelse.Tilladt, afgoer("com.youtube", kl(12), mapOf("com.youtube" to min(600)), Regler()))
    }

    @Test
    fun `blokeret app spærres altid, men systemapps aldrig`() {
        val r = Regler(blokerede = listOf("com.tiktok", "com.android.launcher"))
        assertEquals(Afgoerelse.Spaerret(Grund.BLOKERET), afgoer("com.tiktok", kl(12), emptyMap(), r))
        assertEquals(Afgoerelse.Tilladt, afgoer("com.android.launcher", kl(12), emptyMap(), r))
    }

    @Test
    fun `app-grænse spærrer, når tiden er brugt, og ekstra tid i dag hjælper`() {
        val r = Regler(appGraenser = mapOf("com.youtube" to 30))
        assertEquals(Afgoerelse.Tilladt, afgoer("com.youtube", kl(12), mapOf("com.youtube" to min(29)), r))
        assertEquals(Afgoerelse.Spaerret(Grund.APP_GRAENSE), afgoer("com.youtube", kl(12), mapOf("com.youtube" to min(30)), r))
        val medEkstra = r.medEkstraTid(15, dag)
        assertEquals(Afgoerelse.Tilladt, afgoer("com.youtube", kl(12), mapOf("com.youtube" to min(40)), medEkstra))
        // Ekstra tid fra i går tæller ikke.
        val iGaar = r.medEkstraTid(15, dag.minusDays(1))
        assertEquals(Afgoerelse.Spaerret(Grund.APP_GRAENSE), afgoer("com.youtube", kl(12), mapOf("com.youtube" to min(40)), iGaar))
    }

    @Test
    fun `daglig grænse tæller alle apps undtagen systemapps`() {
        val r = Regler(dagligGraense = 60)
        val forbrug = mapOf("com.youtube" to min(40), "com.minecraft" to min(15), "com.android.launcher" to min(120))
        assertEquals(Afgoerelse.Tilladt, afgoer("com.minecraft", kl(12), forbrug, r))
        val mere = forbrug + ("com.minecraft" to min(20))
        assertEquals(Afgoerelse.Spaerret(Grund.DAGLIG_GRAENSE), afgoer("com.minecraft", kl(12), mere, r))
        assertEquals(Afgoerelse.Tilladt, afgoer("dk.skaermro", kl(12), mere, r))
        assertEquals(0, minutterTilbage(r, dag, samletForbrug(mere, system)))
        assertEquals(5, minutterTilbage(r, dag, samletForbrug(forbrug, system)))
    }

    @Test
    fun `sengetid går hen over midnat`() {
        val r = Regler(sengetidFra = "20:30", sengetidTil = "07:00")
        assertEquals(Afgoerelse.Tilladt, afgoer("com.youtube", kl(20, 29), emptyMap(), r))
        assertEquals(Afgoerelse.Spaerret(Grund.SENGETID, LocalTime.of(7, 0)), afgoer("com.youtube", kl(20, 30), emptyMap(), r))
        assertEquals(Afgoerelse.Spaerret(Grund.SENGETID, LocalTime.of(7, 0)), afgoer("com.youtube", kl(3), emptyMap(), r))
        assertEquals(Afgoerelse.Tilladt, afgoer("com.youtube", kl(7), emptyMap(), r))
        assertFalse(erSengetid(Regler(sengetidFra = "20:00"), LocalTime.of(22, 0)))
    }

    @Test
    fun `pause spærrer til tidspunktet, og altid-tilladte apps virker stadig`() {
        val r = Regler(pauseTil = ms(kl(13)), altidTilladte = listOf("dk.skole"))
        assertEquals(Afgoerelse.Spaerret(Grund.PAUSE, LocalTime.of(13, 0)), afgoer("com.youtube", kl(12), emptyMap(), r))
        assertEquals(Afgoerelse.Tilladt, afgoer("com.youtube", kl(13), emptyMap(), r))
        assertEquals(Afgoerelse.Tilladt, afgoer("dk.skole", kl(12), emptyMap(), r))
    }

    @Test
    fun `forbrug lægger tiden sammen mellem frem og væk`() {
        val fra = 0L
        val b = listOf(
            Brugsbegivenhed("a", Brugstype.FREM, 1_000),
            Brugsbegivenhed("a", Brugstype.VAEK, 61_000), // a: 60 s
            Brugsbegivenhed("b", Brugstype.FREM, 70_000),
            Brugsbegivenhed("c", Brugstype.FREM, 100_000), // b: 30 s (c tog over)
            Brugsbegivenhed("", Brugstype.SKAERM_SLUKKET, 130_000), // c: 30 s
            Brugsbegivenhed("a", Brugstype.FREM, 200_000), // a: +100 s (stadig åben ved "til")
        )
        assertEquals(mapOf("a" to 160_000L, "b" to 30_000L, "c" to 30_000L), forbrugPrApp(b, fra, 300_000))
    }

    @Test
    fun `app der allerede var åben ved midnat tæller fra midnat`() {
        val b = listOf(Brugsbegivenhed("a", Brugstype.VAEK, 50_000))
        assertEquals(mapOf("a" to 40_000L), forbrugPrApp(b, 10_000, 100_000))
    }

    @Test
    fun `varighed og klokken på dansk`() {
        assertEquals("0 min", varighed(0))
        assertEquals("45 min", varighed(45))
        assertEquals("2 t", varighed(120))
        assertEquals("1 t 15 min", varighed(75))
        assertEquals("07.05", klokkenTekst(LocalTime.of(7, 5)))
        val nu = ms(kl(12))
        assertEquals("lige nu", sidenTekst(nu - 30_000, nu, ZoneOffset.UTC))
        assertEquals("for 5 min siden", sidenTekst(nu - min(5), nu, ZoneOffset.UTC))
        assertEquals("i går kl. 18.10", sidenTekst(ms(kl(18, 10).minusDays(1)), nu, ZoneOffset.UTC))
    }

    @Test
    fun `google-services json læses`() {
        val fil = """
        {
          "project_info": {"project_number": "123", "project_id": "vores-familie"},
          "client": [
            {"client_info": {"mobilesdk_app_id": "1:123:android:aaa", "android_client_info": {"package_name": "dk.andet"}},
             "api_key": [{"current_key": "forkert"}]},
            {"client_info": {"mobilesdk_app_id": "1:123:android:bbb", "android_client_info": {"package_name": "dk.skaermro"}},
             "oauth_client": [
               {"client_id": "123-android.apps.googleusercontent.com", "client_type": 1},
               {"client_id": "123-web.apps.googleusercontent.com", "client_type": 3}
             ],
             "api_key": [{"current_key": "AIzaRIGTIG"}]}
          ]
        }
        """.trimIndent()
        val k = laesGoogleServices(fil, "dk.skaermro")
        assertEquals(FirebaseKonfig("AIzaRIGTIG", "1:123:android:bbb", "vores-familie", "123-web.apps.googleusercontent.com"), k)

        val fejl = runCatching { laesGoogleServices(fil, "dk.ukendt") }.exceptionOrNull()
        assertTrue(fejl is KonfigFejl)
        assertTrue(runCatching { laesGoogleServices("ikke json", "dk.skaermro") }.exceptionOrNull() is KonfigFejl)
    }

    @Test
    fun `qr-kode kan læses igen`() {
        val qr = QrIndhold(konfig = FirebaseKonfig("k", "a", "p"), familieId = "f", barnId = "b", kode = "hemmelig")
        val igen = QrIndhold.fraTekst(qr.tilTekst())
        assertEquals(qr, igen)
        assertTrue(igen.erParring)
        assertFalse(QrIndhold(konfig = FirebaseKonfig("k", "a", "p", "w")).erParring)
        assertTrue(runCatching { QrIndhold.fraTekst("https://example.com") }.exceptionOrNull() is KonfigFejl)
    }

    @Test
    fun `regler og status kommer uændret tilbage fra Firestore`() {
        val r = Regler(60, mapOf("com.youtube" to 30), listOf("com.tiktok"), "20:30", "07:00", 123L, "2026-12-04", 15, listOf("dk.skole"))
        // Firestore giver heltal tilbage som Long.
        val somFirestore = r.tilMap().mapValues { (_, v) ->
            when (v) {
                is Int -> v.toLong()
                is Map<*, *> -> v.mapValues { (it.value as? Int)?.toLong() ?: it.value }
                else -> v
            }
        }
        assertEquals(r, reglerFra(somFirestore))
        assertEquals(Regler(), reglerFra(null))

        val s = Status(99L, 75, listOf(AppBrug("com.youtube", "YouTube", 40)), 80, Beskyttelse(true, true, false, true, true), "1.0", mapOf("2026-12-03" to 95, "2026-12-04" to 75))
        assertEquals(s, statusFra(s.tilMap()))
        assertNull(statusFra(null))

        val barn = barnFra("b1", mapOf("navn" to "Emma", "emoji" to "👧", "enhedUid" to "x", "kommando" to mapOf("placering" to 5L)))
        assertTrue(barn.parret)
        assertEquals(5L, barn.placeringOenskes)
        assertFalse(barnFra("b2", emptyMap()).parret)
    }
}
