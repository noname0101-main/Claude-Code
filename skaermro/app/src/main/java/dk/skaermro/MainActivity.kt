package dk.skaermro

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import dk.skaermro.opsaetning.Lager
import dk.skaermro.opsaetning.Rolle
import dk.skaermro.ui.BarnApp
import dk.skaermro.ui.ForaelderApp
import dk.skaermro.ui.VelkomstSkaerm
import dk.skaermro.ui.tema.SkaermroTema

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SkaermroTema {
                Surface { Rod() }
            }
        }
    }
}

/** Er det forælderens eller barnets telefon? Det huskes, når opsætningen er færdig. */
@Composable
private fun Rod() {
    val ctx = LocalContext.current
    var rolle by rememberSaveable { mutableStateOf(Lager(ctx).rolle) }
    when (rolle) {
        null -> VelkomstSkaerm(onForaelder = { rolle = Rolle.FORAELDER }, onBarn = { rolle = Rolle.BARN })
        Rolle.FORAELDER -> ForaelderApp(onTilbage = { rolle = null })
        Rolle.BARN -> BarnApp(onTilbage = { rolle = null })
    }
}
