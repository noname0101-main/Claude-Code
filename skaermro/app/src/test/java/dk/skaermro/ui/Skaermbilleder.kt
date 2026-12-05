@file:OptIn(ExperimentalRoborazziApi::class)

package dk.skaermro.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Accessibility
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.QueryStats
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.ChatBubble
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dk.skaermro.foraelder.Bruger
import dk.skaermro.foraelder.Parring
import dk.skaermro.foraelder.SmsVenter
import dk.skaermro.logik.Anmodning
import dk.skaermro.logik.AppValg
import dk.skaermro.logik.Grund
import dk.skaermro.logik.Kategori
import dk.skaermro.logik.Spaerring
import dk.skaermro.model.AppBrug
import dk.skaermro.model.AppInfo
import dk.skaermro.model.Barn
import dk.skaermro.model.Beskyttelse
import dk.skaermro.model.Enhed
import dk.skaermro.model.Familie
import dk.skaermro.model.Haendelse
import dk.skaermro.model.HaendelsesType
import dk.skaermro.model.Placering
import dk.skaermro.model.Regler
import dk.skaermro.model.Status
import dk.skaermro.ui.tema.SkaermroTema
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * Tegner appens skærme med en eksempelfamilie og gemmer dem i skaermro/skaermbilleder.
 * Kør: ./gradlew recordRoborazziDebug
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class Skaermbilleder {

    @get:Rule
    val compose = createComposeRule()

    private val zone = ZoneId.systemDefault()
    private fun ms(t: Int, m: Int = 0, dag: Int = 4) = LocalDateTime.of(2026, 12, dag, t, m).atZone(zone).toInstant().toEpochMilli()
    private val nu = ms(16, 10)

    private val apps = listOf(
        AppInfo("com.google.android.youtube", "YouTube", "video"),
        AppInfo("com.zhiliaoapp.musically", "TikTok", "sociale"),
        AppInfo("com.roblox.client", "Roblox", "spil"),
        AppInfo("com.snapchat.android", "Snapchat", "sociale"),
        AppInfo("com.supercell.brawlstars", "Brawl Stars", "spil"),
        AppInfo("com.spotify.music", "Spotify"),
        AppInfo("dk.skoleintra", "SkoleIntra"),
        AppInfo("com.duolingo", "Duolingo"),
    )

    private val ugen = mapOf(
        "2026-11-28" to 95, "2026-11-29" to 142, "2026-11-30" to 62,
        "2026-12-01" to 75, "2026-12-02" to 118, "2026-12-03" to 88,
    )

    private val emma = Barn(
        id = "emma", navn = "Emma", emoji = "🦊",
        regler = Regler(
            dagligGraense = 120,
            appGraenser = mapOf("com.google.android.youtube" to 45),
            blokerede = listOf("com.zhiliaoapp.musically"),
            sengetidFra = "20:30", sengetidTil = "07:00",
            altidTilladte = listOf("dk.skoleintra"),
            nyeAppsFra = ms(8, 0, dag = 1),
            butikLaast = true,
            spaerredeKategorier = listOf("sociale"),
            skoletidFra = "08:00", skoletidTil = "14:00",
        ),
        status = Status(
            opdateret = nu - 6 * 60_000,
            skaermtidMinutter = 84,
            apps = listOf(
                AppBrug("com.google.android.youtube", "YouTube", 38),
                AppBrug("com.roblox.client", "Roblox", 27),
                AppBrug("com.snapchat.android", "Snapchat", 12),
                AppBrug("com.spotify.music", "Spotify", 7),
            ),
            batteri = 64,
            beskyttelse = Beskyttelse(true, true, true, true, true),
            version = "1.3",
            uge = ugen + ("2026-12-04" to 84),
            venter = listOf("com.supercell.brawlstars"),
        ),
        apps = apps,
        placering = Placering(55.6761, 12.5683, 18f, nu - 9 * 60_000),
        enhed = Enhed("Samsung Galaxy A35", 35),
        parret = true,
    )

    private val oliver = Barn(
        id = "oliver", navn = "Oliver", emoji = "🐻",
        regler = Regler(dagligGraense = 60, pauseTil = nu + 25 * 60_000),
        status = Status(
            opdateret = nu - 2 * 60_000,
            skaermtidMinutter = 41,
            apps = listOf(AppBrug("com.roblox.client", "Roblox", 41)),
            batteri = 22,
            beskyttelse = Beskyttelse(true, false, true, false, true),
        ),
        enhed = Enhed("Motorola moto g54", 34),
        placering = Placering(56.1572, 10.2107, 25f, nu - 3 * 60_000),
        parret = true,
    )

    private val familie = Familie(
        "f", "Familien Jensen", listOf("far", "mor"),
        mapOf("far" to "Jonas Jensen", "mor" to "Sara Jensen"),
        listOf("mormor.hansen@gmail.com", "+4522334455"),
    )

    private val haendelser = listOf(
        Haendelse("7", HaendelsesType.BUTIK, "Emma beder om lov til at hente en app i Play Butik.", nu - 60_000, "com.android.vending"),
        Haendelse("6", HaendelsesType.GODKEND_APP, "Emma beder om lov til at bruge Brawl Stars.", nu - 2 * 60_000, "com.supercell.brawlstars"),
        Haendelse("5", HaendelsesType.NY_APP, "Emma har installeret Brawl Stars. Den kan først bruges, når I siger ja.", nu - 3 * 60_000, "com.supercell.brawlstars"),
        Haendelse("1", HaendelsesType.ANMODNING, "Emma beder om mere tid i YouTube.", nu - 4 * 60_000, "com.google.android.youtube"),
        Haendelse("2", HaendelsesType.GRAENSE_NAAET, "Emma har brugt al tiden i YouTube i dag.", nu - 5 * 60_000),
        Haendelse("3", HaendelsesType.NY_APP, "Emma har installeret Duolingo.", ms(9, 12)),
        Haendelse("4", HaendelsesType.PARRET, "Emmas telefon (Samsung Galaxy A35) er forbundet.", ms(18, 40, dag = 3)),
    )

    /**
     * Det rigtige kort hentes fra internettet og tegnes af telefonens grafikkort,
     * så skærmbillederne viser prikkortet, som appen også viser uden internet.
     */
    private val eksempelKort = Prikkortkilde(note = null) { _, lat, _ ->
        if (lat > 56) "Banegårdspladsen 1, 8000 Aarhus C" else "Rådhuspladsen 1, 1550 København V"
    }

    private fun vis(indhold: @Composable () -> Unit) {
        compose.setContent {
            SkaermroTema {
                CompositionLocalProvider(LocalIkonKilde provides eksempelLogoer(), LocalKortkilde provides eksempelKort) {
                    Surface { indhold() }
                }
            }
        }
    }

    /**
     * Stand-in-logoer til skærmbillederne. På en rigtig telefon vises appernes
     * egne logoer; her er der kun et symbol på en farvet cirkel.
     */
    @Composable
    private fun eksempelLogoer(): IkonKilde {
        val tegninger = listOf(
            Triple("com.google.android.youtube", Icons.Rounded.PlayArrow, Color(0xFFE53935) to Color.White),
            Triple("com.zhiliaoapp.musically", Icons.Rounded.MusicNote, Color(0xFF161823) to Color.White),
            Triple("com.roblox.client", Icons.Rounded.SportsEsports, Color(0xFF455A64) to Color.White),
            Triple("com.snapchat.android", Icons.Rounded.ChatBubble, Color(0xFFFFEB3B) to Color(0xFF212121)),
            Triple("com.spotify.music", Icons.Rounded.Headphones, Color(0xFF1DB954) to Color(0xFF0B2E16)),
            Triple("dk.skoleintra", Icons.Rounded.School, Color(0xFF1E88E5) to Color.White),
            Triple("com.duolingo", Icons.Rounded.Translate, Color(0xFF58CC02) to Color.White),
            Triple("com.supercell.brawlstars", Icons.Rounded.Star, Color(0xFFFFC107) to Color(0xFF212121)),
            Triple("com.android.vending", Icons.Rounded.Storefront, Color(0xFF1A73E8) to Color.White),
        ).map { (p, ikon, farver) -> Triple(p, rememberVectorPainter(ikon), farver) }
        val taethed = LocalDensity.current
        return remember {
            val billeder = tegninger.associate { (pakke, maler, farver) ->
                val px = 144f
                val billede = ImageBitmap(px.toInt(), px.toInt())
                CanvasDrawScope().draw(taethed, LayoutDirection.Ltr, Canvas(billede), Size(px, px)) {
                    drawCircle(farver.first)
                    translate(px * 0.24f, px * 0.24f) {
                        with(maler) { draw(Size(px * 0.52f, px * 0.52f), colorFilter = ColorFilter.tint(farver.second)) }
                    }
                }
                pakke to billede
            }
            object : IkonKilde {
                override fun straks(pakke: String) = billeder[pakke]
                override suspend fun hent(pakke: String) = billeder[pakke]
            }
        }
    }

    private fun gem(navn: String) = compose.onRoot().captureRoboImage("../skaermbilleder/$navn.png")

    @Test
    fun velkomst() {
        vis { VelkomstSkaerm({}, {}) }
        gem("01-velkomst")
    }

    @Test
    fun opsaetning() {
        vis {
            OpsaetningSkaerm(
                "78:FB:9B:DB:BF:B1:A9:DB:31:85:DD:A2:6B:7B:A5:CB:CC:12:76:61", false, null,
                {}, {}, { _, _ -> }, {}, {}, {},
            )
        }
        gem("02-opsaetning")
    }

    /** Høj nok til at vise hele forsiden med prikkortet. */
    @Config(qualifiers = "w412dp-h1750dp-xhdpi")
    @Test
    fun boernene() {
        vis { BoernSkaerm(listOf(emma, oliver), nu, false, null, {}, {}, {}, {}) }
        gem("03-boern")
    }

    /** Begge telefoner er beskyttet og sat på pause med den store knap: den grønne ring. */
    @Test
    fun boerneneEfterPause() {
        val beskyttet = Beskyttelse(true, true, true, true, true)
        val boern = listOf(
            emma.copy(regler = emma.regler.copy(pauseTil = nu + 24 * 60_000 + 13_000)),
            oliver.copy(regler = oliver.regler.copy(pauseTil = nu + 24 * 60_000 + 13_000), status = oliver.status!!.copy(beskyttelse = beskyttet)),
        )
        vis { BoernSkaerm(boern, nu, false, null, {}, {}, {}, {}) }
        gem("29-boern-pause")
    }

    /** Kortet over hele skærmen med Emma valgt. Hendes placering er 9 minutter gammel, så telefonen bedes om en ny. */
    @Test
    fun kortet() {
        vis { KortSkaerm(listOf(emma, oliver), "emma", nu, false, {}, {}, {}, {}) }
        gem("31-kort")
    }

    /** Telefonen har kun fået lov til at sige omtrent, hvor den er. */
    @Test
    fun kortetOmtrentlig() {
        val omtrent = oliver.copy(placering = Placering(56.16, 10.2, 1800f, nu - 2 * 60_000))
        vis { KortSkaerm(listOf(emma, omtrent), "oliver", nu, false, {}, {}, {}, {}) }
        gem("32-kort-omtrentlig")
    }

    @Config(qualifiers = "w1280dp-h800dp-xhdpi")
    @Test
    fun boerneneTablet() {
        vis { BoernSkaerm(listOf(emma, oliver), nu, false, null, {}, {}, {}, {}) }
        gem("30-boern-tablet")
    }

    @Test
    fun boerneneBeskederForsinkes() {
        vis {
            BoernSkaerm(
                listOf(emma, oliver), nu, false, null, {}, {}, {}, {},
                banner = { BeskedBanner(BeskedProblem.BATTERI, onRet = {}, onIkkeNu = {}) },
            )
        }
        gem("27-boern-beskeder-forsinkes")
    }

    @Test
    fun boerneneUdenNotifikationer() {
        vis {
            BoernSkaerm(
                listOf(emma, oliver), nu, false, null, {}, {}, {}, {},
                banner = { BeskedBanner(BeskedProblem.NOTIFIKATIONER, onRet = {}, onIkkeNu = {}) },
            )
        }
        gem("28-boern-uden-notifikationer")
    }

    @Config(qualifiers = "w412dp-h3300dp-xhdpi")
    @Test
    fun barnet() {
        vis { BarnDetalje(emma, haendelser, nu, null, {}, {}, {}, {}, { _, _ -> }, {}, {}, {}) }
        gem("04-barnet")
    }

    @Test
    fun barnetUdenBeskyttelse() {
        vis { BarnDetalje(oliver, emptyList(), nu, null, {}, {}, {}, {}, { _, _ -> }, {}, {}, {}) }
        gem("05-pause-og-advarsel")
    }

    @Test
    fun appDialog() {
        vis { AppArk(apps[0], 38, AppValg.Graense(45), {}, {}) }
        captureScreenRoboImage("../skaermbilleder/06-app.png")
    }

    @Test
    fun qrKode() {
        vis {
            ParringSkaermForaelder(
                Parring("lea", "Lea", "SKAERMRO:{\"c\":{\"k\":\"AIzaEksempel\",\"a\":\"1:2:android:3\",\"p\":\"familien-jensen\"},\"f\":\"f\",\"b\":\"lea\",\"t\":\"abcdefghjkmnpqrstuvwxyz2\"}", nu + 30 * 60_000),
                forbundet = false,
                onLuk = {},
            )
        }
        gem("07-qr-kode")
    }

    @Config(qualifiers = "w412dp-h1200dp-xhdpi")
    @Test
    fun indstillinger() {
        vis {
            IndstillingerSkaerm(
                familie, Bruger("far", "Jonas Jensen", "jonas.jensen@gmail.com"), "familien-jensen", null,
                false, null, {}, {}, {}, {}, {}, {}, {},
                beskeder = { BeskederGruppe(straks = true, status = BeskedStatus(batteriFri = false), onStraks = {}, onNotifikationer = {}, onBatteri = {}) },
            )
        }
        gem("08-indstillinger")
    }

    @Test
    fun login() {
        vis { LoginSkaerm("familien-jensen", false, null, null, null, LoginHandlinger(), onGlem = null, onTilbage = {}, onBarn = {}) }
        gem("14-login")
    }

    @Config(qualifiers = "w1280dp-h752dp-land-mdpi")
    @Test
    fun loginTablet() {
        vis { LoginSkaerm("familien-jensen", false, null, null, null, LoginHandlinger(), onGlem = null, onTilbage = {}, onBarn = {}) }
        gem("19-login-tablet")
    }

    @Test
    fun loginEmail() {
        vis { LoginSkaerm("familien-jensen", false, null, null, null, LoginHandlinger(), onGlem = null, start = LoginSide.EMAIL) }
        gem("15-login-email")
    }

    @Test
    fun loginTelefon() {
        vis { LoginSkaerm("familien-jensen", false, null, null, null, LoginHandlinger(), onGlem = null, start = LoginSide.TELEFON) }
        gem("16-login-telefon")
    }

    @Test
    fun loginSmsKode() {
        vis {
            LoginSkaerm(
                "familien-jensen", false, null, null, SmsVenter("+4512345678", sendt = true), LoginHandlinger(),
                onGlem = null,
            )
        }
        gem("17-login-sms-kode")
    }

    @Test
    fun bekraeftEmail() {
        vis {
            FamilieStartSkaerm(
                // Invitationer kan først ses, når e-mailen er bekræftet.
                Bruger("mor", "Sara Jensen", "sara.jensen@outlook.dk", emailBekraeftet = false),
                emptyList(), false, null, {}, {}, {}, {},
            )
        }
        gem("18-familie-bekraeft-email")
    }

    // ---------------- Barnets telefon ----------------

    @Test
    fun forbind() {
        vis { ParringSkaerm(arbejder = false, fejl = null, onScan = {}, onTilbage = {}) }
        gem("09-barn-forbind")
    }

    @Test
    fun spaerret() {
        vis { SpaerreSkaerm("YouTube", Grund.APP_GRAENSE, null, Anmodning.MERE_TID, { true }, {}, pakke = "com.google.android.youtube") }
        gem("10-barn-spaerret")
    }

    @Test
    fun nyApp() {
        vis { SpaerreSkaerm("Brawl Stars", Grund.IKKE_GODKENDT, null, Anmodning.LOV, { true }, {}, pakke = "com.supercell.brawlstars") }
        gem("20-barn-ny-app")
    }

    @Test
    fun appButik() {
        vis { SpaerreSkaerm("Play Butik", Grund.APP_BUTIK, null, Anmodning.BUTIK, { true }, {}, pakke = "com.android.vending") }
        gem("21-barn-app-butik")
    }

    @Test
    fun kategori() {
        vis { SpaerreSkaerm("Snapchat", Grund.KATEGORI, null, Anmodning.LOV, { true }, {}, pakke = "com.snapchat.android", kategori = Kategori.SOCIALE) }
        gem("22-barn-kategori")
    }

    @Test
    fun skoletid() {
        vis { SpaerreSkaerm("Roblox", Grund.SKOLETID, LocalTime.of(14, 0), null, { true }, {}) }
        gem("23-barn-skoletid")
    }

    @Test
    fun skoletidArk() {
        vis { SkoletidArk(emma.regler, {}, {}) }
        captureScreenRoboImage("../skaermbilleder/24-skoletid.png")
    }

    @Test
    fun kategoriArk() {
        vis { KategoriArk(emma.regler, emma.apps, {}, {}) }
        captureScreenRoboImage("../skaermbilleder/25-kategorier.png")
    }

    @Test
    fun appVenter() {
        vis { AppArk(apps[4], null, AppValg.Tilladt, {}, {}, spaerring = Spaerring.VENTER) }
        captureScreenRoboImage("../skaermbilleder/26-app-venter.png")
    }

    @Test
    fun sengetid() {
        vis { SpaerreSkaerm("Roblox", Grund.SENGETID, LocalTime.of(7, 0), null, { true }, {}) }
        gem("11-barn-sengetid")
    }

    @Test
    fun tilladelser() {
        vis {
            TilladelserSkaerm(
                "Emma",
                listOf(
                    Trin("Brugsadgang", "Så Skærmro kan se, hvor lang tid der bruges i hver app.", true, "Åbn", true, {}, ikon = Icons.Rounded.QueryStats),
                    Trin("Tilgængelighed", "Så Skærmro kan spærre apps.", false, "Åbn tilgængelighed", true, {}, ikon = Icons.Rounded.Accessibility),
                    Trin("Beskyttelse mod afinstallation", "Så Skærmro ikke kan slettes uden videre.", false, "Slå til", true, {}, ikon = Icons.Rounded.Shield),
                    Trin("Placering", "Så forældrene kan se, hvor telefonen er.", false, "Tillad placering", false, {}, ikon = Icons.Rounded.LocationOn),
                ),
                onFaerdig = {},
            )
        }
        gem("12-barn-tilladelser")
    }

    @Test
    fun barnetsForside() {
        vis {
            BarnHjem(
                navn = "Emma",
                regler = emma.regler,
                brugtMinutter = 84,
                tilbageMinutter = 36,
                apps = emma.status!!.apps,
                appTilbage = mapOf("com.google.android.youtube" to 7),
                sengetidNu = false,
                mangler = emptyList(),
                onTilladelser = {},
                onBedOmTid = { true },
                idag = java.time.LocalDate.of(2026, 12, 4),
                uge = ugen,
            )
        }
        gem("13-barn-forside")
    }
}
