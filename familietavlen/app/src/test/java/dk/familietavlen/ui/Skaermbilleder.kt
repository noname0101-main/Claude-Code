@file:OptIn(ExperimentalRoborazziApi::class)

package dk.familietavlen.ui

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import dk.familietavlen.Handlinger
import dk.familietavlen.data.eksempelFamilie
import dk.familietavlen.model.Begivenhed
import dk.familietavlen.model.Beloenning
import dk.familietavlen.model.FamilieData
import dk.familietavlen.model.Medlem
import dk.familietavlen.model.Opgave
import dk.familietavlen.ui.tema.FamilietavlenTema
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate

/**
 * Tegner appens skærme med eksempelfamilien og gemmer dem som billeder i
 * familietavlen/skaermbilleder. Kør: ./gradlew recordRoborazziDebug
 * (Uden "record" springes billederne over, og testene gør ingenting.)
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class Skaermbilleder {

    @get:Rule
    val compose = createComposeRule()

    private val idag = LocalDate.of(2026, 12, 4)
    private val familie = eksempelFamilie(idag)

    private fun vis(fane: Fane, data: FamilieData = familie, moerk: Boolean = false) {
        compose.setContent {
            FamilietavlenTema(moerk = moerk) {
                FamilietavlenApp(data, idag, IngenHandlinger, startFane = fane)
            }
        }
    }

    @Test
    fun idag() {
        vis(Fane.IDAG)
        compose.onRoot().captureRoboImage("../skaermbilleder/1-idag.png")
    }

    @Test
    fun opgaver() {
        vis(Fane.OPGAVER)
        compose.onRoot().captureRoboImage("../skaermbilleder/2-opgaver.png")
    }

    @Test
    fun indkoeb() {
        vis(Fane.INDKOEB)
        compose.onRoot().captureRoboImage("../skaermbilleder/3-indkoeb.png")
    }

    @Test
    fun kalender() {
        vis(Fane.KALENDER)
        compose.onRoot().captureRoboImage("../skaermbilleder/4-kalender.png")
    }

    @Test
    fun familien() {
        vis(Fane.FAMILIE)
        compose.onRoot().captureRoboImage("../skaermbilleder/5-familien.png")
    }

    @Test
    fun brugPoint() {
        vis(Fane.FAMILIE)
        compose.onAllNodesWithText("Brug point")[0].performClick()
        compose.waitForIdle()
        captureScreenRoboImage("../skaermbilleder/6-brug-point.png")
    }

    @Test
    fun velkomst() {
        vis(Fane.IDAG, data = FamilieData())
        compose.onRoot().captureRoboImage("../skaermbilleder/7-velkomst.png")
    }

    @Test
    fun moerkIdag() {
        vis(Fane.IDAG, moerk = true)
        compose.onRoot().captureRoboImage("../skaermbilleder/8-moerk.png")
    }
}

private object IngenHandlinger : Handlinger {
    override fun gemOpgave(o: Opgave) {}
    override fun sletOpgave(id: String) {}
    override fun markerUdfoert(o: Opgave, medlemId: String) {}
    override fun fortrydUdfoert(o: Opgave, medlemId: String?) {}
    override fun rydKlarede(ids: Collection<String>) {}
    override fun tilfoejVare(navn: String) {}
    override fun skiftVare(id: String) {}
    override fun sletVare(id: String) {}
    override fun rydKoebte() {}
    override fun gemBegivenhed(b: Begivenhed) {}
    override fun sletBegivenhed(id: String) {}
    override fun gemMedlem(m: Medlem) {}
    override fun sletMedlem(id: String) {}
    override fun gemBeloenning(b: Beloenning) {}
    override fun sletBeloenning(id: String) {}
    override fun indloes(medlemId: String, b: Beloenning) {}
    override fun indlaesEksempler() {}
    override fun startForfra() {}
}
