package dk.skaermro.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.skaermro.foraelder.Bruger
import dk.skaermro.foraelder.Parring
import dk.skaermro.logik.erPaaPause
import dk.skaermro.logik.erSengetid
import dk.skaermro.logik.erTavs
import dk.skaermro.logik.klokkenTekst
import dk.skaermro.logik.sidenTekst
import dk.skaermro.logik.startAfDag
import dk.skaermro.logik.varighed
import dk.skaermro.model.Barn
import dk.skaermro.model.Familie
import java.time.Instant
import java.time.ZoneId

val boerneEmojis = listOf("🦊", "🐻", "🐼", "🐯", "🦁", "🐸", "🐙", "🦄", "🐧", "🐨", "🐬", "🦖")

/** Barnets skærmtid i dag. Er den seneste status fra i går, er der ikke brugt noget i dag endnu. */
fun Barn.minutterIDag(nuMs: Long, zone: ZoneId = ZoneId.systemDefault()): Int {
    val s = status ?: return 0
    val idag = Instant.ofEpochMilli(nuMs).atZone(zone).toLocalDate()
    return if (s.opdateret >= startAfDag(idag, zone)) s.skaermtidMinutter else 0
}

@Composable
fun FejlBoks(fejl: String?, onLuk: () -> Unit, modifier: Modifier = Modifier) {
    if (fejl == null) return
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Row(Modifier.padding(start = 14.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(fejl, Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
            IconButton(onClick = onLuk) { Icon(Icons.Default.Close, contentDescription = "Luk") }
        }
    }
}

@Composable
private fun Arbejder(arbejder: Boolean) {
    if (arbejder) LinearProgressIndicator(Modifier.fillMaxWidth())
}

@Composable
private fun Trinliste(trin: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        trin.forEachIndexed { i, t ->
            Row {
                Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(26.dp)) {
                    Text("${i + 1}", textAlign = TextAlign.Center, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 3.dp))
                }
                Spacer(Modifier.width(10.dp))
                Text(t, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

// ---------------- Velkomst ----------------

@Composable
fun VelkomstSkaerm(onForaelder: () -> Unit, onBarn: () -> Unit) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(24.dp))
        Text("🌙", fontSize = 56.sp)
        Text("Velkommen til Skærmro", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text(
            "Skærmtid, sengetid og spærrede apps på børnenes telefoner, styret fra jeres egen. " +
                "Ingen server og intet abonnement: alt ligger i jeres eget, gratis Firebase-projekt hos Google.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Text("Hvis telefon er det?", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Kort(onClick = onForaelder) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Ansigt("👩", 52.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text("Min telefon (forælder)", fontWeight = FontWeight.Bold)
                    Text("Se børnenes skærmtid, og bestem reglerne.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Kort(onClick = onBarn) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Ansigt("🧒", 52.dp, MaterialTheme.colorScheme.secondaryContainer)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text("Mit barns telefon", fontWeight = FontWeight.Bold)
                    Text("Forbind telefonen med en QR-kode fra forælderens telefon.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

// ---------------- Opsætning af Firebase ----------------

@Composable
fun OpsaetningSkaerm(
    sha1: String?,
    arbejder: Boolean,
    fejl: String?,
    onVaelgFil: () -> Unit,
    onScan: () -> Unit,
    onKopier: (titel: String, tekst: String) -> Unit,
    onKopierRegler: () -> Unit,
    onLukFejl: () -> Unit,
    onTilbage: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("🔧", fontSize = 48.sp)
        Text("Forbind til jeres Firebase", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(
            "Skærmro har ingen server. Familien bruger sit eget, gratis Firebase-projekt hos Google. " +
                "Det tager cirka 10 minutter, og det skal kun gøres én gang. Hele vejledningen står i README på GitHub.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Arbejder(arbejder)
        FejlBoks(fejl, onLukFejl)
        Kort {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Trinliste(
                    listOf(
                        "Gå til console.firebase.google.com på en computer, og opret et projekt (Google Analytics behøves ikke).",
                        "Under Authentication → Sign-in method: slå Google og Anonymous til.",
                        "Under Firestore Database: opret en database. Indsæt så sikkerhedsreglerne under Regler (Rules), og tryk Udgiv.",
                        "Under Projektindstillinger: tilføj en Android-app med pakkenavnet dk.skaermro og SHA-1-fingeraftrykket herunder.",
                        "Hent google-services.json, læg den på telefonen, og vælg den herunder.",
                    ),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = onKopierRegler) { Text("Kopiér regler") }
                    FilledTonalButton(onClick = { onKopier("Pakkenavn", "dk.skaermro") }) { Text("Kopiér pakkenavn") }
                }
                Text("SHA-1", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier.fillMaxWidth().clickable(enabled = sha1 != null) { sha1?.let { onKopier("SHA-1", it) } },
                ) {
                    Text(
                        sha1 ?: "Kunne ikke læses",
                        Modifier.padding(10.dp),
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text("Tryk på fingeraftrykket for at kopiere det.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Button(onClick = onVaelgFil, enabled = !arbejder, modifier = Modifier.fillMaxWidth()) { Text("Vælg google-services.json") }
        OutlinedButton(onClick = onScan, enabled = !arbejder, modifier = Modifier.fillMaxWidth()) { Text("Scan QR-kode fra den anden forælder") }
        Text(
            "Har den anden forælder allerede sat Skærmro op? Så kan de vise en QR-kode under Indstillinger → Den anden forælder.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = onTilbage) { Text("Tilbage") }
    }
}

// ---------------- Login ----------------

@Composable
fun LoginSkaerm(projekt: String, arbejder: Boolean, fejl: String?, onLogInd: () -> Unit, onLukFejl: () -> Unit, onGlem: () -> Unit) {
    var spoerg by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(32.dp))
        Text("👋", fontSize = 56.sp)
        Text("Log ind", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text(
            "Log ind med din Google-konto. Den bruges kun til at vise, at det er dig, så kun du og den anden forælder kan se børnenes telefoner.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Arbejder(arbejder)
        FejlBoks(fejl, onLukFejl)
        Button(onClick = onLogInd, enabled = !arbejder, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Text("G", fontWeight = FontWeight.Black, fontSize = 18.sp)
            Spacer(Modifier.width(10.dp))
            Text("Log ind med Google")
        }
        Text("Firebase-projekt: $projekt", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = { spoerg = true }) { Text("Brug et andet Firebase-projekt") }
    }
    if (spoerg) {
        BekraeftDialog(
            "Glem opsætningen?",
            "Telefonen glemmer forbindelsen til Firebase-projektet \"$projekt\". Data i projektet bliver ikke slettet.",
            "Glem",
            onJa = onGlem,
            onLuk = { spoerg = false },
        )
    }
}

// ---------------- Ingen familie endnu ----------------

@Composable
fun FamilieStartSkaerm(
    bruger: Bruger,
    invitationer: List<Familie>,
    arbejder: Boolean,
    fejl: String?,
    onOpret: (String) -> Unit,
    onTagImod: (String) -> Unit,
    onLukFejl: () -> Unit,
    onLogUd: () -> Unit,
) {
    var navn by rememberSaveable { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        Text("Hej, ${bruger.navn.substringBefore(' ')}", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Arbejder(arbejder)
        FejlBoks(fejl, onLukFejl)
        if (invitationer.isNotEmpty()) {
            Afsnit("Du er inviteret")
            invitationer.forEach { f ->
                Kort {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(f.navn, fontWeight = FontWeight.Bold)
                            Text(
                                "Fra ${f.foraeldreNavne.values.joinToString(" og ").ifBlank { "den anden forælder" }}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Button(onClick = { onTagImod(f.id) }, enabled = !arbejder) { Text("Tag imod") }
                    }
                }
            }
        }
        Afsnit("Opret jeres familie", undertekst = "Bagefter kan du tilføje børnene og invitere den anden forælder.")
        OutlinedTextField(
            value = navn,
            onValueChange = { navn = it.take(40) },
            label = { Text("Familiens navn") },
            placeholder = { Text("Familien Jensen") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(onClick = { onOpret(navn) }, enabled = !arbejder, modifier = Modifier.fillMaxWidth()) { Text("Opret familie") }
        Text(
            "Venter du på en invitation? Bed den anden forælder invitere ${bruger.email ?: "din Gmail-adresse"} under Indstillinger.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = onLogUd) { Text("Log ud") }
    }
}

// ---------------- Børnene ----------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BoernSkaerm(
    familie: Familie,
    boern: List<Barn>,
    nuMs: Long,
    arbejder: Boolean,
    fejl: String?,
    onBarn: (Barn) -> Unit,
    onTilfoej: () -> Unit,
    onIndstillinger: () -> Unit,
    onLukFejl: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(familie.navn, fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = onIndstillinger) { Icon(Icons.Default.Settings, contentDescription = "Indstillinger") }
                },
            )
        },
        floatingActionButton = {
            if (boern.isNotEmpty()) {
                ExtendedFloatingActionButton(
                    onClick = onTilfoej,
                    icon = { Icon(Icons.Default.Add, contentDescription = null) },
                    text = { Text("Tilføj barn") },
                )
            }
        },
    ) { indre ->
        LazyColumn(
            Modifier.fillMaxSize().padding(indre),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Arbejder(arbejder) }
            if (fejl != null) item { FejlBoks(fejl, onLukFejl) }
            if (boern.isEmpty()) {
                item {
                    TomTilstand("🧒", "Ingen børn endnu", "Tilføj et barn, og scan QR-koden med barnets telefon.")
                    Button(onClick = onTilfoej, modifier = Modifier.fillMaxWidth()) { Text("Tilføj barn") }
                }
            }
            items(boern, key = { it.id }) { b -> BarnKort(b, nuMs, onClick = { onBarn(b) }) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BarnKort(barn: Barn, nuMs: Long, onClick: () -> Unit) {
    val brugt = barn.minutterIDag(nuMs)
    val graense = barn.regler.dagligGraense
    val nu = Instant.ofEpochMilli(nuMs).atZone(ZoneId.systemDefault())
    Kort(onClick = onClick) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Ansigt(barn.emoji, 48.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(barn.navn, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        when {
                            !barn.parret -> "Telefonen er ikke forbundet"
                            barn.status == null -> barn.enhed?.model ?: "Venter på første besked"
                            else -> "${barn.enhed?.model ?: "Telefon"} · ${sidenTekst(barn.status.opdateret, nuMs)}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(varighed(brugt), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(if (graense != null) "af ${varighed(graense)}" else "i dag", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (graense != null) Tidsbjaelke(brugt / graense.toFloat())
            val maerker = buildList {
                if (erPaaPause(barn.regler, nuMs)) add("⏸️ Pause" to false)
                if (erSengetid(barn.regler, nu.toLocalTime())) add("🌙 Sengetid" to false)
                if (barn.regler.blokerede.isNotEmpty()) add("⛔ ${barn.regler.blokerede.size} spærret" to false)
                if (!barn.parret) add("Ikke forbundet" to true)
                else if (barn.status != null && !barn.status.beskyttelse.virker) add("⚠️ Beskyttelse slået fra" to true)
                else if (barn.status != null && erTavs(barn.status.opdateret, nuMs)) add("Ikke hørt fra i ${sidenTekst(barn.status.opdateret, nuMs).removePrefix("for ").removeSuffix(" siden")}" to true)
            }
            if (maerker.isNotEmpty()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    maerker.forEach { (t, a) -> Maerke(t, advarsel = a) }
                }
            }
        }
    }
}

// ---------------- Nyt barn ----------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BarnDialog(
    titel: String,
    knap: String,
    startNavn: String = "",
    startEmoji: String = boerneEmojis.first(),
    onGem: (navn: String, emoji: String) -> Unit,
    onLuk: () -> Unit,
) {
    var navn by rememberSaveable { mutableStateOf(startNavn) }
    var emoji by rememberSaveable { mutableStateOf(startEmoji) }
    AlertDialog(
        onDismissRequest = onLuk,
        title = { Text(titel) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = navn,
                    onValueChange = { navn = it.take(30) },
                    label = { Text("Barnets navn") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    boerneEmojis.forEach { e ->
                        Surface(
                            onClick = { emoji = e },
                            shape = RoundedCornerShape(50),
                            color = if (e == emoji) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.size(42.dp),
                        ) {
                            Text(e, fontSize = 22.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onGem(navn, emoji); onLuk() }, enabled = navn.isNotBlank()) { Text(knap) }
        },
        dismissButton = { TextButton(onClick = onLuk) { Text("Annuller") } },
    )
}

// ---------------- QR-kode til barnets telefon ----------------

@Composable
fun ParringSkaermForaelder(parring: Parring, forbundet: Boolean, onLuk: () -> Unit) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (forbundet) {
            Spacer(Modifier.height(48.dp))
            Text("✅", fontSize = 64.sp)
            Text("${parring.navn}s telefon er forbundet", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            Text(
                "Nu viser barnets telefon, hvilke tilladelser Skærmro skal have. Giv dem alle sammen, så virker det hele. " +
                    "Bagefter kan du sætte grænser her på din telefon.",
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = onLuk, modifier = Modifier.fillMaxWidth()) { Text("Færdig") }
        } else {
            Text("Scan med ${parring.navn}s telefon", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            QrKode(parring.qr, Modifier.fillMaxWidth(0.85f))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Text("Venter på barnets telefon …", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Kort {
                Column(Modifier.padding(16.dp)) {
                    Trinliste(
                        listOf(
                            "Installer Skærmro på barnets telefon (samme APK som din).",
                            "Åbn Skærmro, og vælg \"Mit barns telefon\".",
                            "Tryk \"Scan QR-koden\", og ret kameraet mod koden her.",
                        ),
                    )
                }
            }
            val udloeber = Instant.ofEpochMilli(parring.udloeber).atZone(ZoneId.systemDefault()).toLocalTime()
            Text(
                "Koden virker til kl. ${klokkenTekst(udloeber)}. Vis den ikke til andre: den giver adgang til at blive barnets telefon.",
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedButton(onClick = onLuk, modifier = Modifier.fillMaxWidth()) { Text("Luk") }
        }
    }
}

// ---------------- Indstillinger ----------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IndstillingerSkaerm(
    familie: Familie,
    bruger: Bruger,
    projekt: String,
    konfigQr: String?,
    arbejder: Boolean,
    fejl: String?,
    onInviter: (String) -> Unit,
    onFjernInvitation: (String) -> Unit,
    onKopierRegler: () -> Unit,
    onLogUd: () -> Unit,
    onGlem: () -> Unit,
    onLukFejl: () -> Unit,
    onTilbage: () -> Unit,
) {
    var email by rememberSaveable { mutableStateOf("") }
    var visQr by rememberSaveable { mutableStateOf(false) }
    var spoerg by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(familie.inviterede.size) { email = "" }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Indstillinger") },
                navigationIcon = { IconButton(onClick = onTilbage) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Tilbage") } },
            )
        },
    ) { indre ->
        Column(
            Modifier.fillMaxSize().padding(indre).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Arbejder(arbejder)
            FejlBoks(fejl, onLukFejl)

            Afsnit("Forældre")
            Kort {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    familie.foraeldre.forEach { uid ->
                        Linje(familie.foraeldreNavne[uid] ?: "Forælder", if (uid == bruger.uid) "Dig" else "")
                    }
                    familie.inviterede.forEach { e ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(e)
                                Text("Inviteret, har ikke taget imod endnu", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { onFjernInvitation(e) }) { Icon(Icons.Default.Close, contentDescription = "Fjern invitation") }
                        }
                    }
                }
            }

            Afsnit("Den anden forælder", undertekst = "Sådan får den anden forælder adgang til børnene.")
            Kort {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Trinliste(
                        listOf(
                            "Inviter deres Gmail-adresse herunder.",
                            "De installerer Skærmro, vælger \"Min telefon\" og scanner QR-koden med opsætningen.",
                            "De logger ind med Google og trykker \"Tag imod\".",
                        ),
                    )
                    OutlinedTextField(
                        value = email,
                        onValueChange = { email = it.trim() },
                        label = { Text("Gmail-adresse") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Done),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { onInviter(email) }, enabled = email.contains('@') && !arbejder) { Text("Inviter") }
                        OutlinedButton(onClick = { visQr = !visQr }, enabled = konfigQr != null) { Text(if (visQr) "Skjul QR-kode" else "Vis QR-kode") }
                    }
                    if (visQr && konfigQr != null) {
                        QrKode(konfigQr, Modifier.fillMaxWidth())
                        Text(
                            "QR-koden indeholder kun oplysningerne om Firebase-projektet, ikke adgang til børnene. Den adgang får man kun med en invitation.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Afsnit("Konto og Firebase")
            Kort {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Linje("Logget ind som", bruger.email ?: bruger.navn)
                    Linje("Firebase-projekt", projekt)
                }
            }
            FilledTonalButton(onClick = onKopierRegler, modifier = Modifier.fillMaxWidth()) { Text("Kopiér sikkerhedsreglerne") }
            OutlinedButton(onClick = onLogUd, modifier = Modifier.fillMaxWidth()) { Text("Log ud") }
            TextButton(onClick = { spoerg = true }, modifier = Modifier.fillMaxWidth()) {
                Text("Glem Firebase-opsætningen", color = MaterialTheme.colorScheme.error)
            }
            Text(
                "Skærmro 1.0 · Ingen server, ingen reklamer. Data ligger kun i jeres eget Firebase-projekt.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 16.dp),
            )
        }
    }
    if (spoerg) {
        BekraeftDialog(
            "Glem opsætningen?",
            "Telefonen logger ud og glemmer Firebase-projektet. Børnenes telefoner og data i projektet påvirkes ikke.",
            "Glem",
            onJa = onGlem,
            onLuk = { spoerg = false },
        )
    }
}

@Composable
fun Indlaeser() {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        CircularProgressIndicator()
    }
}
