package dk.skaermro.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.skaermro.logik.Grund
import dk.skaermro.logik.grundTekst
import dk.skaermro.logik.klokkenTekst
import dk.skaermro.logik.varighed
import dk.skaermro.model.AppBrug
import dk.skaermro.model.Regler
import kotlinx.coroutines.launch
import java.time.LocalTime

// ---------------- Spærreskærmen ----------------

@Composable
fun SpaerreSkaerm(
    appNavn: String,
    grund: Grund,
    til: LocalTime?,
    kanBedeOmTid: Boolean,
    onBedOmTid: suspend () -> Boolean,
    onHjem: () -> Unit,
) {
    val (titel, tekst) = grundTekst(grund, appNavn, til)
    var sendt by remember { mutableStateOf<Boolean?>(null) }
    var sender by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.primaryContainer) {
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(titel.substringBefore(' '), fontSize = 72.sp)
            Spacer(Modifier.height(16.dp))
            Text(
                titel.substringAfter(' '),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Spacer(Modifier.height(12.dp))
            Text(
                tekst,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Spacer(Modifier.height(32.dp))
            if (kanBedeOmTid) {
                when (sendt) {
                    true -> Text("✅ Dine forældre har fået besked.", textAlign = TextAlign.Center)
                    false -> Text("Beskeden kunne ikke sendes. Er telefonen på nettet?", textAlign = TextAlign.Center)
                    null -> {}
                }
                if (sendt != true) {
                    Button(
                        onClick = { scope.launch { sender = true; sendt = onBedOmTid(); sender = false } },
                        enabled = !sender,
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    ) { Text(if (sender) "Sender …" else "Bed om mere tid") }
                }
            }
            OutlinedButton(onClick = onHjem, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Text("Til startskærmen")
            }
        }
    }
}

// ---------------- Parring ----------------

@Composable
fun ParringSkaerm(arbejder: Boolean, fejl: String?, onScan: () -> Unit, onTilbage: () -> Unit) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(24.dp))
        Text("📱", fontSize = 56.sp)
        Text("Forbind barnets telefon", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(
            "På forælderens telefon: åbn Skærmro, tryk på \"Tilføj barn\", og skriv barnets navn. " +
                "Så vises en QR-kode. Tryk på knappen herunder, og ret kameraet mod QR-koden.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (fejl != null) Besked(fejl)
        Button(onClick = onScan, enabled = !arbejder, modifier = Modifier.fillMaxWidth()) {
            if (arbejder) {
                CircularProgressIndicator(Modifier.padding(end = 8.dp).height(18.dp).width(18.dp), strokeWidth = 2.dp)
                Text("Forbinder …")
            } else {
                Text("Scan QR-koden")
            }
        }
        OutlinedButton(onClick = onTilbage, modifier = Modifier.fillMaxWidth()) { Text("Tilbage") }
    }
}

// ---------------- Tilladelser ----------------

data class Trin(
    val titel: String,
    val forklaring: String,
    val ok: Boolean,
    val knap: String,
    val noedvendig: Boolean,
    val onAabn: () -> Unit,
    val ekstra: Pair<String, () -> Unit>? = null,
)

@Composable
fun TilladelserSkaerm(navn: String, trin: List<Trin>, onFaerdig: () -> Unit) {
    val mangler = trin.count { it.noedvendig && !it.ok }
    LazyColumn(
        Modifier.fillMaxSize().safeDrawingPadding(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("Næsten færdig, $navn", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                "En voksen skal give Skærmro lov til et par ting på telefonen. Tryk på hver knap, slå Skærmro til, og tryk tilbage.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        items(trin) { t ->
            Kort {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (t.ok) "✅" else if (t.noedvendig) "⬜" else "◻️", fontSize = 20.sp)
                        Spacer(Modifier.width(10.dp))
                        Text(t.titel, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        if (!t.noedvendig) Maerke("Valgfri")
                    }
                    Text(t.forklaring, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!t.ok) {
                        FilledTonalButton(onClick = t.onAabn) { Text(t.knap) }
                        t.ekstra?.let { (tekst, handling) ->
                            OutlinedButton(onClick = handling) { Text(tekst) }
                        }
                    }
                }
            }
        }
        item {
            Button(onClick = onFaerdig, enabled = mangler == 0, modifier = Modifier.fillMaxWidth()) {
                Text(if (mangler == 0) "Færdig" else "Mangler $mangler nødvendige")
            }
        }
    }
}

// ---------------- Barnets forside ----------------

@Composable
fun BarnHjem(
    navn: String,
    regler: Regler,
    brugtMinutter: Int,
    tilbageMinutter: Int?,
    apps: List<AppBrug>,
    appTilbage: Map<String, Int>,
    sengetidNu: Boolean,
    mangler: List<String>,
    onTilladelser: () -> Unit,
    onBedOmTid: suspend () -> Boolean,
) {
    var sendt by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LazyColumn(
        Modifier.fillMaxSize().safeDrawingPadding(),
        contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("Hej $navn 👋", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        }
        if (mangler.isNotEmpty()) {
            item {
                Kort(onClick = onTilladelser) {
                    Column(Modifier.padding(16.dp)) {
                        Text("⚠️ Skærmro mangler tilladelser", fontWeight = FontWeight.Bold)
                        Text("Mangler: ${mangler.joinToString(", ")}. Tryk her, og bed en voksen om hjælp.", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        item {
            Kort {
                Column(Modifier.padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Skærmtid i dag", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(varighed(brugtMinutter), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
                    if (tilbageMinutter != null && regler.dagligGraense != null) {
                        Spacer(Modifier.height(8.dp))
                        Tidsbjaelke(brugtMinutter.toFloat() / (brugtMinutter + tilbageMinutter).coerceAtLeast(1))
                        Spacer(Modifier.height(8.dp))
                        Text(
                            if (tilbageMinutter > 0) "${varighed(tilbageMinutter)} tilbage" else "Tiden er brugt for i dag",
                            fontWeight = FontWeight.SemiBold,
                            color = if (tilbageMinutter > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
                        )
                    } else {
                        Text("Ingen grænse for den samlede tid", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        if (sengetidNu) {
            item { Besked("Det er sengetid. Du kan stadig ringe og skrive beskeder.", titel = "🌙 Sengetid", fejl = false) }
        }
        item {
            val regelLinjer = buildList {
                if (regler.sengetidFra != null && regler.sengetidTil != null) {
                    add("🌙 Sengetid" to "${klokkenTekst(regler.sengetidFra)}–${klokkenTekst(regler.sengetidTil)}")
                }
                regler.appGraenser.forEach { (p, m) ->
                    val navnPaaApp = apps.firstOrNull { it.pakke == p }?.navn ?: p.substringAfterLast('.')
                    add("⏱️ $navnPaaApp" to (appTilbage[p]?.let { "${varighed(it)} af ${varighed(m)} tilbage" } ?: "${varighed(m)} om dagen"))
                }
                if (regler.blokerede.isNotEmpty()) add("⛔ Spærrede apps" to "${regler.blokerede.size}")
            }
            if (regelLinjer.isNotEmpty()) {
                Kort {
                    Column(Modifier.padding(16.dp)) {
                        Text("Dine regler", fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(4.dp))
                        regelLinjer.forEach { (a, b) -> Linje(a, b) }
                    }
                }
            }
        }
        if (apps.isNotEmpty()) {
            item { Afsnit("Mest brugt i dag") }
            items(apps.take(8), key = { it.pakke }) { a ->
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Text(a.navn, Modifier.weight(1f))
                    Text(varighed(a.minutter), fontWeight = FontWeight.Medium)
                }
            }
        }
        item {
            Spacer(Modifier.height(4.dp))
            if (sendt) {
                Text("✅ Dine forældre har fået besked.", Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
            } else {
                OutlinedButton(onClick = { scope.launch { sendt = onBedOmTid() } }, modifier = Modifier.fillMaxWidth()) {
                    Text("Bed om mere tid")
                }
            }
        }
        item {
            Box(Modifier.padding(top = 8.dp)) {
                Besked(
                    "Dine forældre kan se, hvor lang tid du bruger i hver app, hvilke apps der er på telefonen, " +
                        "hvor telefonen er, og hvor meget strøm der er tilbage. De kan ikke se dine beskeder, billeder " +
                        "eller hvad du skriver.",
                    titel = "Hvad kan mine forældre se?",
                    fejl = false,
                )
            }
        }
    }
}
