@file:OptIn(ExperimentalMaterial3Api::class)

package dk.familietavlen.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import dk.familietavlen.Handlinger
import dk.familietavlen.logik.indkoebslisteSomTekst
import dk.familietavlen.model.FamilieData
import java.time.LocalDate

enum class Fane(val navn: String, val overskrift: String, val ikon: ImageVector) {
    IDAG("I dag", "Familietavlen", Icons.Filled.Home),
    OPGAVER("Opgaver", "Opgaver", Icons.Filled.CheckCircle),
    INDKOEB("Indkøb", "Indkøbsliste", Icons.Filled.ShoppingCart),
    KALENDER("Kalender", "Kalender", Icons.Filled.DateRange),
    FAMILIE("Familien", "Familien", Icons.Filled.Face),
}

@Composable
fun FamilietavlenApp(
    data: FamilieData,
    idag: LocalDate,
    h: Handlinger,
    startFane: Fane = Fane.IDAG,
) {
    var fane by rememberSaveable { mutableStateOf(startFane) }
    val context = LocalContext.current

    // Tilbage-knappen fører hjem til "I dag", før den lukker appen.
    BackHandler(enabled = fane != Fane.IDAG) { fane = Fane.IDAG }

    val manglerIndkoeb = data.varer.count { !it.koebt }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(fane.overskrift, fontWeight = FontWeight.Bold) },
                actions = {
                    if (fane == Fane.INDKOEB && manglerIndkoeb > 0) {
                        IconButton(onClick = { del(context, data.indkoebslisteSomTekst()) }) {
                            Icon(Icons.Filled.Share, contentDescription = "Del listen")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                for (f in Fane.entries) {
                    NavigationBarItem(
                        selected = f == fane,
                        onClick = { fane = f },
                        icon = {
                            if (f == Fane.INDKOEB && manglerIndkoeb > 0) {
                                BadgedBox(badge = { Badge { Text("$manglerIndkoeb") } }) {
                                    Icon(f.ikon, contentDescription = null)
                                }
                            } else {
                                Icon(f.ikon, contentDescription = null)
                            }
                        },
                        label = { Text(f.navn) },
                    )
                }
            }
        },
    ) { indre ->
        Box(Modifier.padding(indre).fillMaxSize()) {
            when (fane) {
                Fane.IDAG -> IdagSkaerm(data, idag, h, gaaTil = { fane = it })
                Fane.OPGAVER -> OpgaverSkaerm(data, idag, h)
                Fane.INDKOEB -> IndkoebSkaerm(data, h)
                Fane.KALENDER -> KalenderSkaerm(data, idag, h)
                Fane.FAMILIE -> FamilieSkaerm(data, idag, h)
            }
        }
    }
}

private fun del(context: Context, tekst: String) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, tekst)
    }
    context.startActivity(Intent.createChooser(send, "Del indkøbslisten"))
}
