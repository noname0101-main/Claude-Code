package dk.skaermro.opsaetning

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * Når appen er bygget med app/google-services.json, skal forælderen ikke vælge
 * filen: projektet er bygget ind. Uden filen springes testen over.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35])
class IndbyggetTest {

    @Test
    fun `projektet fra google-services_json er bygget ind`() {
        val fil = File("google-services.json")
        assumeTrue("Appen er bygget uden google-services.json", fil.exists())
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val konfig = indbyggetKonfig(ctx)
        assertNotNull("Appen fandt ikke det indbyggede projekt", konfig)
        val projekt = Regex("\"project_id\"\\s*:\\s*\"([^\"]+)\"").find(fil.readText())!!.groupValues[1]
        assertEquals(projekt, konfig!!.projektId)
        assertNotNull("Google-login mangler default_web_client_id", konfig.webKlientId)
        // Uden noget gemt på telefonen er det den indbyggede, appen bruger.
        assertEquals(konfig, aktuelKonfig(ctx))
    }
}
