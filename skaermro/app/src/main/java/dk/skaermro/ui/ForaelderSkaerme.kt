package dk.skaermro.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChildCare
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.FamilyRestroom
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Mail
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.skaermro.R
import dk.skaermro.foraelder.Bruger
import dk.skaermro.foraelder.Parring
import dk.skaermro.logik.erOmtrentlig
import dk.skaermro.logik.noejagtighedTekst
import dk.skaermro.logik.erPaaPause
import dk.skaermro.logik.Niveau
import dk.skaermro.logik.familiestatus
import dk.skaermro.logik.morgen
import dk.skaermro.logik.erSengetid
import dk.skaermro.logik.erSkoletid
import dk.skaermro.logik.erTavs
import dk.skaermro.logik.klokken
import dk.skaermro.logik.klokkenTekst
import dk.skaermro.logik.minutterTilbage
import dk.skaermro.logik.ekstraMinutter
import dk.skaermro.logik.sidenTekst
import dk.skaermro.logik.startAfDag
import dk.skaermro.logik.invitationsadresse
import dk.skaermro.logik.varighed
import dk.skaermro.logik.venterStadig
import dk.skaermro.logik.visTelefon
import dk.skaermro.model.Barn
import dk.skaermro.model.Familie
import dk.skaermro.ui.tema.Farver
import dk.skaermro.ui.tema.Tal
import dk.skaermro.BuildConfig
import java.time.Instant
import java.time.ZoneId

val boerneEmojis = listOf("🦊", "🐻", "🐼", "🐯", "🦁", "🐸", "🐙", "🦄", "🐧", "🐨", "🐬", "🦖")

/** Barnets skærmtid i dag. Er den seneste status fra i går, er der ikke brugt noget i dag endnu. */
fun Barn.minutterIDag(nuMs: Long, zone: ZoneId = ZoneId.systemDefault()): Int {
    val s = status ?: return 0
    val idag = Instant.ofEpochMilli(nuMs).atZone(zone).toLocalDate()
    return if (s.opdateret >= startAfDag(idag, zone)) s.skaermtidMinutter else 0
}

/** Telefonens tilstand som en farvet prik og en kort tekst. */
@Composable
fun Barn.tilstandTekst(nuMs: Long): Pair<Color, String> = when {
    !parret -> MaterialTheme.colorScheme.outline to "Ikke forbundet endnu"
    status == null -> MaterialTheme.colorScheme.outline to "Venter på første besked"
    !status.beskyttelse.virker -> MaterialTheme.colorScheme.error to "Beskyttelsen er slået fra"
    erTavs(status.opdateret, nuMs) -> Farver.advarsel to "Ikke hørt fra ${sidenTekst(status.opdateret, nuMs)}"
    else -> Farver.god to "Aktiv ${sidenTekst(status.opdateret, nuMs)}"
}

@Composable
fun FejlBoks(fejl: String?, onLuk: () -> Unit, modifier: Modifier = Modifier) {
    if (fejl != null) Banner(fejl, modifier, tone = Tone.FEJL, onLuk = onLuk)
}

@Composable
internal fun Arbejder(arbejder: Boolean) {
    if (arbejder) LinearProgressIndicator(Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)))
}

/** Overskrift og forklaring øverst på en skærm. */
@Composable
internal fun Overskrift(titel: String, tekst: String?, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(titel, style = MaterialTheme.typography.headlineMedium)
        if (tekst != null) Text(tekst, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Knapperne nederst på en skærm, over navigationslinjen. */
@Composable
internal fun Bundknapper(indhold: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).navigationBarsPadding().padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) { indhold() }
}

/** Skærmros logo: skjoldet på mørk baggrund med et lilla skær, som app-ikonet. */
@Composable
fun AppIkon(stoerrelse: androidx.compose.ui.unit.Dp = 96.dp) {
    Box(
        Modifier
            .size(stoerrelse)
            .clip(RoundedCornerShape(stoerrelse * 0.3f))
            .background(Brush.radialGradient(listOf(Color(0xFF08060E), Color(0xFF221642)))),
        contentAlignment = Alignment.Center,
    ) {
        Image(painterResource(R.drawable.ic_launcher_foreground), contentDescription = null, modifier = Modifier.fillMaxSize())
    }
}

// ---------------- Velkomst ----------------

@Composable
fun VelkomstSkaerm(onForaelder: () -> Unit, onBarn: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val side = sidemargen().coerceAtLeast(24.dp)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = side)) {
            Ordmaerke(Modifier.padding(top = 8.dp))
            Spacer(Modifier.height(40.dp))
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                // Logoet lyser svagt, som knappen i Nover.
                Box(
                    Modifier.size(200.dp).drawBehind {
                        drawCircle(Brush.radialGradient(listOf(Color(0xFF7C4DFF).copy(alpha = 0.3f), Color.Transparent)))
                    },
                    contentAlignment = Alignment.Center,
                ) { AppIkon(112.dp) }
                Text("Skærmro", style = MaterialTheme.typography.displaySmall)
                Spacer(Modifier.height(8.dp))
                Text(
                    "Sund skærmtid for hele familien. Sæt grænser, sengetid og pauser på børnenes telefoner fra din egen.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
            Spacer(Modifier.height(24.dp))
            Sektion("Hvis telefon er det her?")
            Gruppe {
                Raekke(
                    "Min telefon",
                    undertekst = "Jeg er forælder og vil styre børnenes telefoner",
                    ikon = Icons.Rounded.Shield,
                    pil = true,
                    onClick = onForaelder,
                )
                Raekke(
                    "Mit barns telefon",
                    undertekst = "Forbind telefonen med en QR-kode",
                    ikon = Icons.Rounded.ChildCare,
                    pil = true,
                    onClick = onBarn,
                )
            }
            Spacer(Modifier.height(28.dp))
            listOf("Ingen server og intet abonnement", "Ingen reklamer", "Data kun i jeres eget Firebase-projekt").forEach {
                Row(Modifier.padding(start = 4.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Check, contentDescription = null, tint = Farver.god, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

// ---------------- Opsætning af Firebase ----------------

@OptIn(ExperimentalMaterial3Api::class)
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
    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { IconButton(onClick = onTilbage) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Tilbage") } },
                colors = topbjaelkeFarver(),
            )
        },
        bottomBar = {
            Bundknapper {
                StorKnap("Vælg google-services.json", onVaelgFil, arbejder = arbejder, ikon = Icons.Rounded.FolderOpen)
                TextButton(onClick = onScan, enabled = !arbejder) {
                    Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Scan QR-kode fra den anden forælder")
                }
            }
        },
    ) { indre ->
        Column(Modifier.fillMaxSize().padding(indre).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Column(Modifier.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                HeroIkon(Icons.Rounded.Cloud)
                Overskrift(
                    "Forbind til jeres Firebase",
                    "Skærmro har ingen server. I bruger jeres eget, gratis Firebase-projekt hos Google, så jeres data kun er jeres.",
                )
                Maerke("Ca. 10 minutter, kun én gang", ikon = Icons.Rounded.Schedule)
                Arbejder(arbejder)
                FejlBoks(fejl, onLukFejl)
            }

            Sektion("Sådan gør du, på en computer")
            Gruppe {
                Raekke("Opret et projekt", undertekst = "Gå til console.firebase.google.com, og tryk Opret et projekt.", foran = { Nummer(1) })
                Raekke("Slå login til", undertekst = "Authentication → Sign-in method: slå Google og Anonymous til.", foran = { Nummer(2) })
                Raekke(
                    "Opret databasen",
                    undertekst = "Firestore Database → Opret. Indsæt reglerne under Regler, og tryk Udgiv.",
                    foran = { Nummer(3) },
                ) {
                    FilledTonalIconButton(onClick = onKopierRegler) { Icon(Icons.Rounded.ContentCopy, contentDescription = "Kopiér regler", modifier = Modifier.size(20.dp)) }
                }
                Raekke("Tilføj Android-appen", undertekst = "Projektindstillinger → Tilføj app → Android, med oplysningerne herunder.", foran = { Nummer(4) })
                Raekke("Hent google-services.json", undertekst = "Læg filen på telefonen, og vælg den med knappen nederst.", foran = { Nummer(5) })
            }

            Sektion("Til trin 4")
            Gruppe {
                Raekke("Pakkenavn", undertekst = "dk.skaermro", ikon = Icons.Rounded.Android) {
                    IconButton(onClick = { onKopier("Pakkenavn", "dk.skaermro") }) { Icon(Icons.Rounded.ContentCopy, contentDescription = "Kopiér pakkenavn", modifier = Modifier.size(20.dp)) }
                }
                Raekke(
                    "SHA-1-fingeraftryk",
                    ikon = Icons.Rounded.Fingerprint,
                    under = {
                        Text(
                            sha1 ?: "Kunne ikke læses",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    },
                ) {
                    if (sha1 != null) {
                        IconButton(onClick = { onKopier("SHA-1", sha1) }) { Icon(Icons.Rounded.ContentCopy, contentDescription = "Kopiér SHA-1", modifier = Modifier.size(20.dp)) }
                    }
                }
            }
            Text(
                "Den fulde vejledning med billeder står i README på GitHub.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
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
    besked: String? = null,
    onLukBesked: () -> Unit = {},
    onTjekEmail: () -> Unit = {},
    onSendIgen: () -> Unit = {},
) {
    var navn by rememberSaveable { mutableStateOf("") }
    Scaffold(
        bottomBar = {
            Bundknapper {
                StorKnap("Opret familie", { onOpret(navn) }, arbejder = arbejder)
                TextButton(onClick = onLogUd) { Text("Log ud") }
            }
        },
    ) { indre ->
        Column(
            Modifier.fillMaxSize().padding(indre).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
        ) {
            Column(Modifier.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Spacer(Modifier.height(32.dp))
                HeroIkon(Icons.Rounded.FamilyRestroom)
                Overskrift("Hej, ${bruger.navn.substringBefore(' ')}", "Opret jeres familie. Bagefter tilføjer du børnene og inviterer den anden forælder.")
                FejlBoks(fejl, onLukFejl)
                if (besked != null) Banner(besked, tone = Tone.GOD, onLuk = onLukBesked)
                if (!bruger.emailBekraeftet && bruger.email != null) {
                    BekraeftEmailBanner(bruger.email, onTjek = onTjekEmail, onSendIgen = onSendIgen)
                }
            }
            if (invitationer.isNotEmpty()) {
                Sektion("Du er inviteret")
                Gruppe {
                    invitationer.forEach { f ->
                        Raekke(
                            f.navn,
                            undertekst = "Fra ${f.foraeldreNavne.values.joinToString(" og ").ifBlank { "den anden forælder" }}",
                            ikon = Icons.Rounded.Mail,
                            ikonFarve = MaterialTheme.colorScheme.primaryContainer,
                            ikonIndhold = MaterialTheme.colorScheme.onPrimaryContainer,
                        ) {
                            Button(onClick = { onTagImod(f.id) }, enabled = !arbejder) { Text("Tag imod") }
                        }
                    }
                }
            }
            Sektion("Ny familie")
            OutlinedTextField(
                value = navn,
                onValueChange = { navn = it.take(40) },
                label = { Text("Familiens navn") },
                placeholder = { Text("Familien Jensen") },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Venter du på en invitation? Bed den anden forælder invitere ${invitationsnavn(bruger)}.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

/** Det, den anden forælder skal invitere for at nå denne forælder. */
internal fun invitationsnavn(bruger: Bruger): String =
    bruger.email ?: bruger.telefon?.let(::visTelefon) ?: "din e-mail eller dit telefonnummer"

// ---------------- Børnene ----------------

/**
 * Forælderens forside, bygget som Nover: ordmærket og en statuspille
 * øverst, familiens status midt på skærmen, en stor rund knap, der sætter
 * alle telefoner på pause, og under den børnene og et prikkort over Danmark.
 */
@Composable
fun BoernSkaerm(
    boern: List<Barn>,
    nuMs: Long,
    arbejder: Boolean,
    fejl: String?,
    onBarn: (Barn) -> Unit,
    onTilfoej: () -> Unit,
    onIndstillinger: () -> Unit,
    onLukFejl: () -> Unit,
    /** Fx en advarsel om, at beskeder fra børnene ikke kommer, se [BeskedBanner]. */
    banner: (@Composable () -> Unit)? = null,
    /** Sæt alle forbundne telefoner på pause i så mange minutter, eller til i morgen tidlig (null). */
    onPause: (Int?) -> Unit = {},
    onStopPause: () -> Unit = {},
    /** Åbner kortet over hele skærmen med et bestemt barn, eller dem alle (null). */
    onVisKort: (Barn?) -> Unit = {},
) {
    val status = familiestatus(boern, nuMs)
    val parrede = boern.filter { it.parret }
    val paaPause = parrede.isNotEmpty() && parrede.all { erPaaPause(it.regler, nuMs) }
    var pauseArk by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Ordmaerke()
                Spacer(Modifier.weight(1f))
                // Pillen viser beskyttelsen; "På pause" kun, når pausen også kan håndhæves.
                val pillePause = paaPause && status.niveau == Niveau.BESKYTTET
                StatusPille(if (pillePause) "På pause" else status.titel, if (pillePause) Farver.god else niveauFarve(status.niveau))
                IconButton(onClick = onIndstillinger) { Icon(Icons.Rounded.Settings, contentDescription = "Indstillinger") }
            }
        },
    ) { indre ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(indre)) {
            val side = sidemargen()
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = side, end = side, top = 4.dp, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (arbejder) item { Arbejder(true) }
                if (fejl != null) item { FejlBoks(fejl, onLukFejl) }
                if (banner != null) item(key = "banner") { banner() }

                // ---- Familiens status og den store knap ----
                item(key = "status") {
                    Column(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        val slut = parrede.mapNotNull { it.regler.pauseTil }.minOrNull()
                        StatusHelt(
                            if (paaPause) "På pause" else status.titel,
                            undertitel = if (boern.isNotEmpty()) ({ BoernLinje(boern) }) else null,
                            tekst = if (paaPause) "Alle apps er spærret, undtagen telefon, SMS og apps, der altid er tilladt" else status.tekst,
                            tal = when {
                                paaPause && slut != null -> nedtaellingTil(slut, nuMs)
                                parrede.isNotEmpty() -> varighed(boern.sumOf { it.minutterIDag(nuMs) })
                                else -> null
                            },
                            talTekst = if (paaPause) "til pausen slutter" else "skærmtid i dag i alt",
                        )
                        Spacer(Modifier.height(16.dp))
                        RundKnap(
                            when {
                                paaPause -> "Stop pause"
                                parrede.size == 1 -> "Pause ${parrede.single().navn}"
                                else -> "Pause alle"
                            },
                            Icons.Rounded.PowerSettingsNew,
                            aktiv = paaPause,
                            enabled = parrede.isNotEmpty(),
                            onClick = { if (paaPause) onStopPause() else pauseArk = true },
                        )
                    }
                }

                if (boern.isEmpty()) {
                    item { StorKnap("Tilføj barn", onTilfoej, ikon = Icons.Rounded.PersonAdd, modifier = Modifier.padding(top = 16.dp)) }
                } else {
                    item { Sektion("Børn") }
                    items(boern, key = { it.id }) { b -> BarnKort(b, nuMs, onClick = { onBarn(b) }) }
                    val medPlacering = boern.filter { it.placering != null }
                    if (medPlacering.isNotEmpty()) {
                        item { Sektion("Placering") }
                        item { PlaceringKort(medPlacering, nuMs, onVisKort) }
                    }
                    item {
                        StorKnap("Tilføj barn", onTilfoej, ikon = Icons.Rounded.PersonAdd, tonal = true, modifier = Modifier.padding(top = 14.dp))
                    }
                }
            }
        }
    }

    if (pauseArk) {
        val morgener = parrede.map { morgen(it.regler) }.distinct()
        PauseArk(
            if (parrede.size == 1) "Sæt ${parrede.single().navn} på pause" else "Sæt alle på pause",
            if (morgener.size == 1) "Til i morgen kl. ${klokkenTekst(morgener.single())}" else "Til i morgen tidlig",
            onValg = onPause,
            onLuk = { pauseArk = false },
        )
    }
}

/** Kortet med alle børnene og en række pr. barn, der åbner kortet over hele skærmen. */
@Composable
private fun PlaceringKort(boern: List<Barn>, nuMs: Long, onVisKort: (Barn?) -> Unit) {
    Kort {
        Column {
            Kortvisning(
                boern.mapNotNull { it.kortPunkt() },
                Modifier.fillMaxWidth().height(220.dp),
                beskrivelse = "Kort over, hvor børnenes telefoner er",
                onClick = { onVisKort(null) },
            )
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                boern.forEach { b ->
                    val p = b.placering ?: return@forEach
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onVisKort(b) }.padding(horizontal = 4.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Ansigt(b.emoji, 32.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(b.navn, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Set ${sidenTekst(p.tid, nuMs)} · ${noejagtighedTekst(p.noejagtighedMeter)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (p.erOmtrentlig()) Farver.advarsel else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(Icons.Rounded.Map, contentDescription = "Åbn kort", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BarnKort(barn: Barn, nuMs: Long, onClick: () -> Unit) {
    val zone = ZoneId.systemDefault()
    val nu = Instant.ofEpochMilli(nuMs).atZone(zone)
    val brugt = barn.minutterIDag(nuMs)
    val r = barn.regler
    val graense = r.dagligGraense?.let { it + ekstraMinutter(r, nu.toLocalDate()) }
    val (prik, tilstand) = barn.tilstandTekst(nuMs)
    Kort(onClick = onClick) {
        Column(Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Ansigt(barn.emoji, 48.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(barn.navn, style = MaterialTheme.typography.titleLarge)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Prik(prik)
                        Spacer(Modifier.width(6.dp))
                        Text(tilstand, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (barn.parret) {
                Spacer(Modifier.height(18.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(varighed(brugt), fontFamily = Tal, fontWeight = FontWeight.Bold, fontSize = 24.sp)
                    Text(
                        if (graense != null) " / ${varighed(graense)}" else " i dag",
                        fontFamily = Tal,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 3.dp),
                    )
                    Spacer(Modifier.weight(1f))
                    if (graense != null) {
                        val tilbage = minutterTilbage(r, nu.toLocalDate(), brugt * 60_000L) ?: 0
                        Text(
                            if (tilbage > 0) "${varighed(tilbage)} tilbage" else "Brugt",
                            style = MaterialTheme.typography.labelLarge,
                            color = if (tilbage > 0) Farver.god else MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.padding(bottom = 4.dp),
                        )
                    }
                }
                if (graense != null) {
                    Spacer(Modifier.height(10.dp))
                    Tidsbjaelke(brugt / graense.toFloat(), hoejde = 8.dp)
                }
                // De mest brugte apps i dag med deres logoer.
                val top = barn.status?.takeIf { brugt > 0 }?.apps.orEmpty().sortedByDescending { it.minutter }.take(3)
                if (top.isNotEmpty()) {
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        top.forEach { a ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                AppLogo(a.pakke, a.navn, stoerrelse = 26.dp)
                                Spacer(Modifier.width(8.dp))
                                Text(varighed(a.minutter), fontFamily = Tal, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
            val maerker = buildList {
                val venter = r.venterStadig(barn.status?.venter.orEmpty()).size
                if (venter > 0) add(Triple(if (venter == 1) "1 ny app venter" else "$venter nye apps venter", Icons.Rounded.HourglassTop, Tone.ADVARSEL))
                if (erPaaPause(r, nuMs)) {
                    val til = Instant.ofEpochMilli(r.pauseTil!!).atZone(zone).toLocalTime()
                    add(Triple("Pause til ${klokkenTekst(til)}", Icons.Rounded.Pause, Tone.GOD))
                }
                if (erSengetid(r, nu.toLocalTime())) add(Triple("Sengetid til ${klokkenTekst(klokken(r.sengetidTil)!!)}", Icons.Rounded.Bedtime, Tone.GOD))
                else if (erSkoletid(r, nu.toLocalDateTime())) add(Triple("Skoletid til ${klokkenTekst(r.skoletidTil)}", Icons.Rounded.School, Tone.GOD))
                if (r.blokerede.isNotEmpty()) add(Triple("${r.blokerede.size} spærret", Icons.Rounded.Block, Tone.INFO))
            }
            if (maerker.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    maerker.forEach { (t, i, tone) -> Maerke(t, ikon = i, tone = tone) }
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
        icon = { Ansigt(emoji, 64.dp) },
        title = { Text(titel) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                OutlinedTextField(
                    value = navn,
                    onValueChange = { navn = it.take(30) },
                    label = { Text("Barnets navn") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    boerneEmojis.forEach { e ->
                        val valgt = e == emoji
                        Surface(
                            onClick = { emoji = e },
                            shape = CircleShape,
                            color = if (valgt) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                            border = if (valgt) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                            modifier = Modifier.size(44.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) { Text(e, fontSize = 22.sp) }
                        }
                    }
                }
            }
        },
        confirmButton = { Button(onClick = { onGem(navn, emoji); onLuk() }, enabled = navn.isNotBlank()) { Text(knap) } },
        dismissButton = { TextButton(onClick = onLuk) { Text("Annuller") } },
    )
}

// ---------------- QR-kode til barnets telefon ----------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ParringSkaermForaelder(parring: Parring, forbundet: Boolean, onLuk: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { IconButton(onClick = onLuk) { Icon(Icons.Rounded.Close, contentDescription = "Luk") } },
                colors = topbjaelkeFarver(),
            )
        },
        bottomBar = { if (forbundet) Bundknapper { StorKnap("Færdig", onLuk) } },
    ) { indre ->
        Column(
            Modifier.fillMaxSize().padding(indre).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (forbundet) {
                Spacer(Modifier.height(64.dp))
                Surface(shape = CircleShape, color = Farver.godFlade, contentColor = Farver.god, border = androidx.compose.foundation.BorderStroke(2.dp, Farver.god), modifier = Modifier.size(112.dp)) {
                    Box(contentAlignment = Alignment.Center) { Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(64.dp)) }
                }
                Text("${parring.navn}s telefon er forbundet", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                Text(
                    "Nu viser barnets telefon de tilladelser, Skærmro skal have. Giv dem alle sammen, så virker det hele. " +
                        "Bagefter kan du sætte grænser her.",
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text("Scan med ${parring.navn}s telefon", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                Text(
                    "Åbn Skærmro på barnets telefon, vælg Mit barns telefon, og tryk Scan QR-koden.",
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                QrKode(parring.qr, Modifier.fillMaxWidth(0.82f))
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Venter på telefonen …", style = MaterialTheme.typography.bodyLarge)
                }
                val udloeber = Instant.ofEpochMilli(parring.udloeber).atZone(ZoneId.systemDefault()).toLocalTime()
                Maerke("Virker til kl. ${klokkenTekst(udloeber)}", ikon = Icons.Rounded.Schedule)
                Text(
                    "Vis ikke koden til andre. Den kan gøre en telefon til barnets.",
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 24.dp),
                )
            }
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
    /** null, når Firebase-projektet er bygget ind i appen. */
    onGlem: (() -> Unit)?,
    onLukFejl: () -> Unit,
    onTilbage: () -> Unit,
    /** Rækkerne under "Beskeder", se [BeskederGruppe]. */
    beskeder: (@Composable () -> Unit)? = null,
) {
    var inviter by rememberSaveable { mutableStateOf(false) }
    var visQr by rememberSaveable { mutableStateOf(false) }
    var spoerg by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Indstillinger") },
                navigationIcon = { IconButton(onClick = onTilbage) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Tilbage") } },
                colors = topbjaelkeFarver(),
            )
        },
    ) { indre ->
        Column(Modifier.fillMaxSize().padding(indre).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Arbejder(arbejder)
            FejlBoks(fejl, onLukFejl)

            // Kontoen øverst, som i Googles apps.
            Kort(Modifier.padding(top = 8.dp)) {
                Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(56.dp)) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(bruger.navn.firstOrNull()?.uppercase() ?: "?", style = MaterialTheme.typography.headlineSmall)
                        }
                    }
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(bruger.navn, style = MaterialTheme.typography.titleLarge)
                        Text(bruger.email ?: bruger.telefon?.let(::visTelefon).orEmpty(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            Sektion(familie.navn)
            Gruppe {
                familie.foraeldre.forEach { uid ->
                    Raekke(
                        familie.foraeldreNavne[uid] ?: "Forælder",
                        undertekst = if (uid == bruger.uid) "Dig" else "Forælder",
                        ikon = Icons.Rounded.Person,
                    )
                }
                familie.inviterede.forEach { e ->
                    val telefon = e.startsWith("+")
                    Raekke(
                        if (telefon) visTelefon(e) else e,
                        undertekst = "Inviteret, har ikke taget imod endnu",
                        ikon = if (telefon) Icons.Rounded.Phone else Icons.Rounded.Mail,
                    ) {
                        IconButton(onClick = { onFjernInvitation(e) }) { Icon(Icons.Rounded.Close, contentDescription = "Fjern invitation") }
                    }
                }
                Raekke(
                    "Inviter den anden forælder",
                    ikon = Icons.Rounded.PersonAdd,
                    ikonFarve = MaterialTheme.colorScheme.primaryContainer,
                    ikonIndhold = MaterialTheme.colorScheme.onPrimaryContainer,
                    titelFarve = MaterialTheme.colorScheme.primary,
                    onClick = { inviter = true },
                )
                Raekke(
                    "Del opsætningen",
                    undertekst = "En QR-kode, den anden forælder scanner, når de installerer Skærmro",
                    ikon = Icons.Rounded.QrCode2,
                    pil = true,
                    onClick = { visQr = true },
                )
            }

            if (beskeder != null) {
                Sektion("Beskeder")
                beskeder()
            }

            Sektion("Firebase")
            Gruppe {
                Raekke("Projekt", undertekst = projekt, ikon = Icons.Rounded.Cloud)
                Raekke("Kopiér sikkerhedsreglerne", undertekst = "Til Firestore → Regler", ikon = Icons.Rounded.ContentCopy, onClick = onKopierRegler)
            }

            Sektion("Konto")
            Gruppe {
                Raekke("Log ud", ikon = Icons.AutoMirrored.Rounded.Logout, onClick = onLogUd)
                if (onGlem != null) {
                    Raekke(
                        "Glem Firebase-opsætningen",
                        ikon = Icons.Rounded.DeleteForever,
                        ikonFarve = MaterialTheme.colorScheme.errorContainer,
                        ikonIndhold = MaterialTheme.colorScheme.onErrorContainer,
                        titelFarve = MaterialTheme.colorScheme.error,
                        onClick = { spoerg = true },
                    )
                }
            }
            Text(
                "Skærmro ${BuildConfig.VERSION_NAME} · Ingen server, ingen reklamer. Data ligger kun i jeres eget Firebase-projekt.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
            )
        }
    }

    if (inviter) InviterDialog(onInviter = onInviter, onLuk = { inviter = false })
    if (visQr && konfigQr != null) {
        Ark("Del opsætningen", onLuk = { visQr = false }, undertekst = "Lad den anden forælder vælge Min telefon og scanne koden.") {
            QrKode(konfigQr, Modifier.fillMaxWidth())
            Banner(
                "Koden indeholder kun oplysningerne om Firebase-projektet, ikke adgang til børnene. Den adgang får man kun med en invitation.",
                tone = Tone.INFO,
            )
        }
    }
    if (spoerg && onGlem != null) {
        BekraeftDialog(
            "Glem opsætningen?",
            "Telefonen logger ud og glemmer Firebase-projektet. Børnenes telefoner og data i projektet påvirkes ikke.",
            "Glem",
            onJa = onGlem,
            onLuk = { spoerg = false },
            ikon = Icons.Rounded.DeleteForever,
        )
    }
}

@Composable
private fun InviterDialog(onInviter: (String) -> Unit, onLuk: () -> Unit) {
    var adresse by rememberSaveable { mutableStateOf("") }
    val gyldig = invitationsadresse(adresse) != null
    AlertDialog(
        onDismissRequest = onLuk,
        icon = { Icon(Icons.Rounded.PersonAdd, contentDescription = null) },
        title = { Text("Inviter den anden forælder") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    "Skriv den e-mail eller det telefonnummer, de logger ind med. " +
                        "Bagefter logger de ind i Skærmro og trykker Tag imod.",
                )
                OutlinedTextField(
                    value = adresse,
                    onValueChange = { adresse = it.take(120) },
                    label = { Text("E-mail eller telefonnummer") },
                    placeholder = { Text("navn@gmail.com eller 12 34 56 78") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Done),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = { Button(onClick = { onInviter(adresse); onLuk() }, enabled = gyldig) { Text("Inviter") } },
        dismissButton = { TextButton(onClick = onLuk) { Text("Annuller") } },
    )
}

@Composable
fun Indlaeser() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}
