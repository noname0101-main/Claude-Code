@file:OptIn(ExperimentalRoborazziApi::class)

package dk.skaermro.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Accessibility
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.QueryStats
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Surface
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
import dk.skaermro.logik.AppValg
import dk.skaermro.logik.Grund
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
        AppInfo("com.google.android.youtube", "YouTube"),
        AppInfo("com.zhiliaoapp.musically", "TikTok"),
        AppInfo("com.roblox.client", "Roblox"),
        AppInfo("com.snapchat.android", "Snapchat"),
        AppInfo("com.spotify.music", "Spotify"),
        AppInfo("dk.skoleintra", "SkoleIntra"),
        AppInfo("com.duolingo", "Duolingo"),
    )

    private val emma = Barn(
        id = "emma", navn = "Emma", emoji = "🦊",
        regler = Regler(
            dagligGraense = 120,
            appGraenser = mapOf("com.google.android.youtube" to 45),
            blokerede = listOf("com.zhiliaoapp.musically"),
            sengetidFra = "20:30", sengetidTil = "07:00",
            altidTilladte = listOf("dk.skoleintra"),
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
            version = "1.0",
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
        parret = true,
    )

    private val familie = Familie(
        "f", "Familien Jensen", listOf("far", "mor"),
        mapOf("far" to "Jonas Jensen", "mor" to "Sara Jensen"),
        listOf("mormor.hansen@gmail.com"),
    )

    private val haendelser = listOf(
        Haendelse("1", HaendelsesType.ANMODNING, "Emma beder om mere tid i YouTube.", nu - 4 * 60_000),
        Haendelse("2", HaendelsesType.GRAENSE_NAAET, "Emma har brugt al tiden i YouTube i dag.", nu - 5 * 60_000),
        Haendelse("3", HaendelsesType.NY_APP, "Emma har installeret Duolingo.", ms(9, 12)),
        Haendelse("4", HaendelsesType.PARRET, "Emmas telefon (Samsung Galaxy A35) er forbundet.", ms(18, 40, dag = 3)),
    )

    private fun vis(moerk: Boolean = false, indhold: @Composable () -> Unit) {
        compose.setContent { SkaermroTema(moerk = moerk) { Surface { indhold() } } }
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

    @Test
    fun boernene() {
        vis { BoernSkaerm(familie, "Jonas Jensen", listOf(emma, oliver), nu, false, null, {}, {}, {}, {}) }
        gem("03-boern")
    }

    @Test
    fun boerneneMoerk() {
        vis(moerk = true) { BoernSkaerm(familie, "Jonas Jensen", listOf(emma, oliver), nu, false, null, {}, {}, {}, {}) }
        gem("03-boern-moerk")
    }

    @Config(qualifiers = "w412dp-h2400dp-xhdpi")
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

    @Test
    fun indstillinger() {
        vis {
            IndstillingerSkaerm(
                familie, Bruger("far", "Jonas Jensen", "jonas.jensen@gmail.com"), "familien-jensen", null,
                false, null, {}, {}, {}, {}, {}, {}, {},
            )
        }
        gem("08-indstillinger")
    }

    // ---------------- Barnets telefon ----------------

    @Test
    fun forbind() {
        vis { ParringSkaerm(arbejder = false, fejl = null, onScan = {}, onTilbage = {}) }
        gem("09-barn-forbind")
    }

    @Test
    fun spaerret() {
        vis { SpaerreSkaerm("YouTube", Grund.APP_GRAENSE, null, true, { true }, {}) }
        gem("10-barn-spaerret")
    }

    @Test
    fun sengetid() {
        vis { SpaerreSkaerm("Roblox", Grund.SENGETID, LocalTime.of(7, 0), false, { true }, {}) }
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
            )
        }
        gem("13-barn-forside")
    }
}
