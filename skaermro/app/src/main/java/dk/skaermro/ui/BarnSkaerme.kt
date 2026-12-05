package dk.skaermro.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.HourglassBottom
import androidx.compose.material.icons.rounded.MoreTime
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PanTool
import androidx.compose.material.icons.rounded.QuestionAnswer
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.skaermro.logik.Anmodning
import dk.skaermro.logik.Grund
import dk.skaermro.logik.Kategori
import dk.skaermro.logik.dansk
import dk.skaermro.logik.grundTekst
import dk.skaermro.logik.klokkenTekst
import dk.skaermro.logik.varighed
import dk.skaermro.model.AppBrug
import dk.skaermro.model.Regler
import dk.skaermro.ui.tema.Farver
import dk.skaermro.ui.tema.Tal
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

// ---------------- Spærreskærmen ----------------

/** Farverne til spærreskærmen: sengetid er mørk og rolig, resten følger temaet. */
private data class Spaerrefarver(val baggrund: Color, val tekst: Color, val cirkel: Color, val ikon: Color, val svag: Color)

@Composable
private fun spaerrefarver(grund: Grund): Spaerrefarver {
    val c = MaterialTheme.colorScheme
    return when (grund) {
        Grund.SENGETID -> Spaerrefarver(Color(0xFF0B0B14), Color(0xFFE4E5F8), Color(0xFF1E2140), Color(0xFFC0C4FF), Color(0xFFA9ACC9))
        Grund.BLOKERET, Grund.KATEGORI -> Spaerrefarver(c.background, c.onSurface, c.errorContainer, c.onErrorContainer, c.onSurfaceVariant)
        Grund.PAUSE, Grund.APP_BUTIK -> Spaerrefarver(c.background, c.onSurface, c.primaryContainer, c.onPrimaryContainer, c.onSurfaceVariant)
        Grund.SKOLETID, Grund.IKKE_GODKENDT -> Spaerrefarver(c.background, c.onSurface, c.secondaryContainer, c.onSecondaryContainer, c.onSurfaceVariant)
        Grund.APP_GRAENSE, Grund.DAGLIG_GRAENSE -> Spaerrefarver(c.background, c.onSurface, c.tertiaryContainer, c.onTertiaryContainer, c.onSurfaceVariant)
    }
}

@Composable
fun SpaerreSkaerm(
    appNavn: String,
    grund: Grund,
    til: LocalTime?,
    /** Det, barnet kan bede forældrene om, eller null. */
    anmodning: Anmodning?,
    onBed: suspend () -> Boolean,
    onHjem: () -> Unit,
    /** Appens pakkenavn, så dens logo kan vises. */
    pakke: String? = null,
    kategori: Kategori? = null,
) {
    val (titel, tekst) = grundTekst(grund, appNavn, til, kategori)
    var sendt by remember { mutableStateOf<Boolean?>(null) }
    var sender by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val f = spaerrefarver(grund)
    val ikon = when (grund) {
        Grund.PAUSE -> Icons.Rounded.Pause
        Grund.SENGETID -> Icons.Rounded.Bedtime
        Grund.SKOLETID -> Icons.Rounded.School
        Grund.BLOKERET -> Icons.Rounded.Block
        Grund.IKKE_GODKENDT -> Icons.Rounded.PanTool
        Grund.KATEGORI -> kategori?.let { kategoriIkon(it) } ?: Icons.Rounded.Block
        Grund.APP_BUTIK -> Icons.Rounded.Storefront
        Grund.APP_GRAENSE, Grund.DAGLIG_GRAENSE -> Icons.Rounded.HourglassBottom
    }
    val visLogo = pakke != null && grund in setOf(Grund.BLOKERET, Grund.APP_GRAENSE, Grund.IKKE_GODKENDT, Grund.KATEGORI, Grund.APP_BUTIK)

    Surface(Modifier.fillMaxSize(), color = f.baggrund, contentColor = f.tekst) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 24.dp)) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (visLogo) {
                    // Appens eget logo med et lille mærke, der viser hvorfor.
                    Box(Modifier.size(136.dp)) {
                        Surface(shape = CircleShape, color = f.cirkel, modifier = Modifier.size(128.dp)) {
                            Box(contentAlignment = Alignment.Center) { AppLogo(pakke, appNavn, stoerrelse = 80.dp) }
                        }
                        Surface(
                            shape = CircleShape, color = f.ikon, contentColor = f.cirkel,
                            border = BorderStroke(4.dp, f.baggrund),
                            modifier = Modifier.size(52.dp).align(Alignment.BottomEnd),
                        ) {
                            Box(contentAlignment = Alignment.Center) { Icon(ikon, contentDescription = null, modifier = Modifier.size(24.dp)) }
                        }
                    }
                } else {
                    Surface(shape = CircleShape, color = f.cirkel, contentColor = f.ikon, modifier = Modifier.size(128.dp)) {
                        Box(contentAlignment = Alignment.Center) { Icon(ikon, contentDescription = null, modifier = Modifier.size(60.dp)) }
                    }
                }
                Spacer(Modifier.height(32.dp))
                // Teksten fra grundTekst starter med en emoji; her bruges et ikon i stedet.
                Text(titel.substringAfter(' '), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                Spacer(Modifier.height(12.dp))
                Text(tekst, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = f.svag)
            }
            Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (anmodning != null) {
                    when (sendt) {
                        true -> Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = Farver.god, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Dine forældre har fået besked", style = MaterialTheme.typography.titleSmall)
                        }
                        false -> Text(
                            "Beskeden kunne ikke sendes. Er telefonen på nettet?",
                            Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.error,
                        )
                        null -> {}
                    }
                    if (sendt != true) {
                        StorKnap(
                            anmodning.knap,
                            onClick = { scope.launch { sender = true; sendt = onBed(); sender = false } },
                            arbejder = sender,
                            ikon = when (anmodning) {
                                Anmodning.MERE_TID -> Icons.Rounded.MoreTime
                                Anmodning.LOV -> Icons.Rounded.QuestionAnswer
                                Anmodning.BUTIK -> Icons.Rounded.Storefront
                            },
                        )
                    }
                }
                OutlinedButton(onClick = onHjem, modifier = Modifier.fillMaxWidth().height(56.dp), shape = RoundedCornerShape(28.dp)) {
                    Text("Til startskærmen", style = MaterialTheme.typography.titleMedium, color = f.tekst)
                }
            }
        }
    }
}

// ---------------- Parring ----------------

@Composable
fun ParringSkaerm(arbejder: Boolean, fejl: String?, onScan: () -> Unit, onTilbage: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        IconButton(onClick = onTilbage, modifier = Modifier.statusBarsPadding().padding(4.dp)) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Tilbage")
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Column(Modifier.padding(horizontal = 8.dp).padding(top = 8.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                HeroIkon(Icons.Rounded.QrCodeScanner)
                Text("Forbind barnets telefon", style = MaterialTheme.typography.headlineMedium)
                Text(
                    "Telefonen forbindes med forældrenes Skærmro med en QR-kode. Det tager et øjeblik.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (fejl != null) Banner(fejl, Modifier.padding(bottom = 12.dp), tone = Tone.FEJL)
            Gruppe {
                Raekke("Åbn Skærmro på forælderens telefon", foran = { Nummer(1) })
                Raekke("Tryk på \"Tilføj barn\", og skriv barnets navn", undertekst = "Så vises en QR-kode.", foran = { Nummer(2) })
                Raekke("Scan QR-koden med knappen herunder", undertekst = "Ret kameraet mod koden.", foran = { Nummer(3) })
            }
        }
        Bundknapper {
            StorKnap("Scan QR-koden", onClick = onScan, arbejder = arbejder, ikon = Icons.Rounded.QrCodeScanner)
        }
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
    val ikon: ImageVector = Icons.Rounded.Settings,
)

@Composable
fun TilladelserSkaerm(navn: String, trin: List<Trin>, onFaerdig: () -> Unit) {
    val mangler = trin.count { it.noedvendig && !it.ok }
    val klar = trin.count { it.ok }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding() + 24.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            item {
                Column(Modifier.padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    HeroIkon(Icons.Rounded.Shield)
                    Text("Næsten færdig, $navn", style = MaterialTheme.typography.headlineMedium)
                    Text(
                        "En voksen skal give Skærmro lov til et par ting. Tryk på knapperne, slå Skærmro til, og kom tilbage hertil.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        LinearProgressIndicator(
                            progress = { klar.toFloat() / trin.size.coerceAtLeast(1) },
                            modifier = Modifier.fillMaxWidth().height(8.dp),
                            strokeCap = StrokeCap.Round,
                            gapSize = 4.dp,
                            drawStopIndicator = {},
                        )
                        Text("$klar af ${trin.size} klar", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            listOf(true to "Nødvendige", false to "Anbefalet").forEach { (noedvendig, overskrift) ->
                val liste = trin.filter { it.noedvendig == noedvendig }
                if (liste.isNotEmpty()) {
                    item { Sektion(overskrift) }
                    itemsIndexed(liste, key = { _, t -> t.titel }) { i, t -> TrinRaekke(t, gruppeForm(i, liste.size)) }
                }
            }
        }
        Bundknapper {
            StorKnap(
                if (mangler == 0) "Færdig" else if (mangler == 1) "Mangler 1 tilladelse" else "Mangler $mangler tilladelser",
                onClick = onFaerdig,
                enabled = mangler == 0,
            )
        }
    }
}

@Composable
private fun TrinRaekke(t: Trin, form: androidx.compose.ui.graphics.Shape) {
    Raekke(
        t.titel,
        undertekst = t.forklaring,
        ikon = if (t.ok) Icons.Rounded.Check else t.ikon,
        ikonFarve = if (t.ok) Farver.godFlade else MaterialTheme.colorScheme.surfaceContainerHighest,
        ikonIndhold = if (t.ok) Farver.god else MaterialTheme.colorScheme.onSurface,
        form = form,
        under = if (t.ok) null else {
            {
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    LilleTonalKnap(t.knap, onClick = t.onAabn)
                    t.ekstra?.let { (tekst, handling) -> TextButton(onClick = handling) { Text(tekst) } }
                }
            }
        },
    ) {
        if (t.ok) Maerke("Klar", tone = Tone.GOD)
    }
}

// ---------------- Barnets forside ----------------

private data class Regellinje(val ikon: ImageVector, val titel: String, val tekst: String, val pakke: String? = null)

private val ugedagOgDato = DateTimeFormatter.ofPattern("EEEE d. MMMM", dansk)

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
    idag: LocalDate = LocalDate.now(),
    /** Skærmtid for de seneste dage ("2026-12-03" → 95). */
    uge: Map<String, Int> = emptyMap(),
) {
    var sendt by remember { mutableStateOf<Boolean?>(null) }
    var sender by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val sorteret = apps.filter { it.minutter > 0 }.sortedByDescending { it.minutter }
    val farver = rememberAppFarver(sorteret.map { it.pakke })

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = WindowInsets.safeDrawing.asPaddingValues().let {
            PaddingValues(start = 16.dp, end = 16.dp, top = it.calculateTopPadding() + 24.dp, bottom = it.calculateBottomPadding() + 32.dp)
        },
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item {
            Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Ordmaerke()
                Spacer(Modifier.weight(1f))
                if (mangler.isEmpty()) StatusPille("Slået til", Farver.god) else StatusPille("Mangler tilladelser", Farver.advarsel)
            }
        }
        item {
            StatusHelt(
                "Hej $navn",
                tekst = ugedagOgDato.format(idag).replaceFirstChar { it.uppercase() },
                modifier = Modifier.padding(top = 24.dp, bottom = 20.dp),
            )
        }
        if (mangler.isNotEmpty()) {
            item {
                Banner(
                    "Mangler: ${mangler.joinToString(", ").lowercase()}. Bed en voksen om hjælp.",
                    Modifier.padding(bottom = 8.dp),
                    titel = "Skærmro mangler tilladelser",
                    handling = "Ret det" to onTilladelser,
                )
            }
        }
        if (sengetidNu) {
            item {
                Banner(
                    "Du kan stadig ringe og skrive beskeder.",
                    Modifier.padding(bottom = 8.dp),
                    tone = Tone.GOD, titel = "Det er sengetid", ikon = Icons.Rounded.Bedtime,
                )
            }
        }

        // ---- Ringen ----
        item {
            val graense = if (tilbageMinutter != null && regler.dagligGraense != null) brugtMinutter + tilbageMinutter else null
            val top = sorteret.take(4)
            val andre = (brugtMinutter - top.sumOf { it.minutter }).coerceAtLeast(0)
            val dele = top.map { it.minutter.toFloat() to farver.getValue(it.pakke) } +
                (if (andre > 0) listOf(andre.toFloat() to MaterialTheme.colorScheme.outline) else emptyList())
            // Ringen står frit midt på skærmen, som knappen i Nover.
            Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Skaermtidsring(dele, helhed = (graense ?: brugtMinutter).toFloat(), modifier = Modifier.size(220.dp), tykkelse = 16.dp) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            if (graense != null) {
                                Text(varighed(tilbageMinutter!!), fontFamily = Tal, fontWeight = FontWeight.Bold, fontSize = 26.sp)
                                Text(
                                    if (tilbageMinutter > 0) "tilbage i dag" else "Tiden er brugt",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                Text(varighed(brugtMinutter), fontFamily = Tal, fontWeight = FontWeight.Bold, fontSize = 26.sp)
                                Text("skærmtid i dag", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(
                        if (graense != null) "Brugt ${varighed(brugtMinutter)} af ${varighed(graense)}" else "Ingen grænse for den samlede tid",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(20.dp))
                    when {
                        sendt == true -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(48.dp)) {
                            Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = Farver.god, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Dine forældre har fået besked", style = MaterialTheme.typography.titleSmall)
                        }
                        else -> {
                            StorKnap(
                                if (sender) "Sender …" else "Bed om mere tid",
                                onClick = { scope.launch { sender = true; sendt = onBedOmTid(); sender = false } },
                                enabled = !sender,
                                ikon = Icons.Rounded.MoreTime,
                            )
                            if (sendt == false) {
                                Text(
                                    "Beskeden kunne ikke sendes. Er telefonen på nettet?",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // ---- Ugen ----
        if (uge.keys.any { it != idag.toString() }) {
            item {
                UgeKort("Din uge", ugeData(uge, idag, brugtMinutter), regler.dagligGraense, idag, Modifier.padding(top = 8.dp))
            }
        }

        // ---- Reglerne ----
        val regelLinjer = buildList {
            if (regler.sengetidFra != null && regler.sengetidTil != null) {
                add(Regellinje(Icons.Rounded.Bedtime, "Sengetid", "${klokkenTekst(regler.sengetidFra)}–${klokkenTekst(regler.sengetidTil)}"))
            }
            regler.appGraenser.forEach { (p, m) ->
                val appNavn = apps.firstOrNull { it.pakke == p }?.navn ?: p.substringAfterLast('.').replaceFirstChar { it.uppercase() }
                add(Regellinje(Icons.Rounded.Timer, appNavn, appTilbage[p]?.let { "${varighed(it)} tilbage af ${varighed(m)}" } ?: "${varighed(m)} om dagen", p))
            }
            if (regler.blokerede.isNotEmpty()) {
                add(Regellinje(Icons.Rounded.Block, "Spærrede apps", if (regler.blokerede.size == 1) "1 app" else "${regler.blokerede.size} apps"))
            }
        }
        if (regelLinjer.isNotEmpty()) {
            item { Sektion("Dine regler") }
            itemsIndexed(regelLinjer) { i, l ->
                Raekke(
                    l.titel,
                    undertekst = l.tekst,
                    ikon = if (l.pakke == null) l.ikon else null,
                    foran = l.pakke?.let { p -> { AppLogo(p, l.titel) } },
                    form = gruppeForm(i, regelLinjer.size),
                )
            }
        }

        // ---- Mest brugt ----
        if (sorteret.isNotEmpty()) {
            item { Sektion("Mest brugt i dag") }
            val vist = sorteret.take(6)
            val mest = vist.first().minutter.coerceAtLeast(1)
            itemsIndexed(vist, key = { _, a -> a.pakke }) { i, a ->
                Raekke(
                    a.navn,
                    foran = { AppLogo(a.pakke, a.navn, farve = farver.getValue(a.pakke)) },
                    form = gruppeForm(i, vist.size),
                    under = {
                        Tidsbjaelke(
                            a.minutter.toFloat() / mest,
                            Modifier.padding(top = 8.dp),
                            farve = farver.getValue(a.pakke),
                            advarVedFuld = false,
                            hoejde = 6.dp,
                        )
                    },
                ) {
                    Text(varighed(a.minutter), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 12.dp))
                }
            }
        }

        // ---- Åbenhed ----
        item {
            Kort(Modifier.padding(top = 24.dp), farve = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Row(Modifier.padding(20.dp)) {
                    IkonCirkel(Icons.Rounded.Visibility, MaterialTheme.colorScheme.surfaceBright, MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(16.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Hvad kan mine forældre se?", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Hvor lang tid du bruger i hver app, hvilke apps der er på telefonen, hvor telefonen er, og hvor meget strøm der er tilbage. " +
                                "De kan ikke se dine beskeder, billeder eller hvad du skriver.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
