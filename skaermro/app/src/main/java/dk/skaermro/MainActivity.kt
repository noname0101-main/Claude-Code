package dk.skaermro

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import dk.skaermro.opsaetning.Lager
import dk.skaermro.opsaetning.Rolle
import dk.skaermro.ui.BarnApp
import dk.skaermro.ui.ForaelderApp
import dk.skaermro.ui.VelkomstSkaerm
import dk.skaermro.ui.tema.Farvevalg
import dk.skaermro.ui.tema.LocalFarvevalg
import dk.skaermro.ui.tema.SkaermroTema

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val lager = remember { Lager(this) }
            var dynamisk by remember { mutableStateOf(lager.dynamiskeFarver) }
            val valg = remember(dynamisk) { Farvevalg(dynamisk) { lager.dynamiskeFarver = it; dynamisk = it } }
            SkaermroTema(dynamisk = dynamisk) {
                CompositionLocalProvider(LocalFarvevalg provides valg) {
                    Surface { Rod() }
                }
            }
        }
    }
}

/** Er det forælderens eller barnets telefon? Det huskes, når opsætningen er færdig. */
@Composable
private fun Rod() {
    val ctx = LocalContext.current
    var rolle by rememberSaveable { mutableStateOf(Lager(ctx).rolle) }
    AnimatedContent(rolle, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "rolle") { r ->
        when (r) {
            null -> VelkomstSkaerm(onForaelder = { rolle = Rolle.FORAELDER }, onBarn = { rolle = Rolle.BARN })
            // Forælderen er ikke logget ind endnu: telefonen er ikke låst til at være forælderens.
            Rolle.FORAELDER -> ForaelderApp(
                onTilbage = { Lager(ctx).rolle = null; rolle = null },
                onBarn = { Lager(ctx).rolle = null; rolle = Rolle.BARN },
            )
            Rolle.BARN -> BarnApp(onTilbage = { rolle = null })
        }
    }
}
