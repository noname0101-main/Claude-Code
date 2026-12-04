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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.skaermro.logik.AppValg
import dk.skaermro.logik.appValg
import dk.skaermro.logik.ekstraMinutter
import dk.skaermro.logik.erPaaPause
import dk.skaermro.logik.erTavs
import dk.skaermro.logik.klokken
import dk.skaermro.logik.klokkenTekst
import dk.skaermro.logik.medAppValg
import dk.skaermro.logik.medEkstraTid
import dk.skaermro.logik.morgen
import dk.skaermro.logik.naesteGang
import dk.skaermro.logik.sidenTekst
import dk.skaermro.logik.startAfDag
import dk.skaermro.logik.varighed
import dk.skaermro.model.AppInfo
import dk.skaermro.model.Barn
import dk.skaermro.model.Haendelse
import dk.skaermro.model.Placering
import dk.skaermro.model.Regler
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

/** Alt om ét barn: skærmtid i dag, pause, grænser, apps, placering og hændelser. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BarnDetalje(
    barn: Barn,
    haendelser: List<Haendelse>,
    nuMs: Long,
    fejl: String?,
    onRegler: (Regler) -> Unit,
    onOpdaterPlacering: () -> Unit,
    onVisKort: (Placering) -> Unit,
    onNyParring: () -> Unit,
    onOmdoeb: (String, String) -> Unit,
    onFjern: () -> Unit,
    onLukFejl: () -> Unit,
    onTilbage: () -> Unit,
) {
    val zone = ZoneId.systemDefault()
    val nu = Instant.ofEpochMilli(nuMs).atZone(zone)
    val idag = nu.toLocalDate()
    val r = barn.regler
    val status = barn.status?.takeIf { it.opdateret >= startAfDag(idag, zone) }
    val brugt = barn.minutterIDag(nuMs)
    val forbrug = status?.apps?.associate { it.pakke to it.minutter } ?: emptyMap()

    var menu by rememberSaveable { mutableStateOf(false) }
    var omdoeb by rememberSaveable { mutableStateOf(false) }
    var fjern by rememberSaveable { mutableStateOf(false) }
    var dagligDialog by rememberSaveable { mutableStateOf(false) }
    var sengetidDialog by rememberSaveable { mutableStateOf(false) }
    var appDialog by rememberSaveable { mutableStateOf<String?>(null) }
    var soeg by rememberSaveable { mutableStateOf("") }
    var placeringBedt by rememberSaveable { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("${barn.emoji} ${barn.navn}", fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = onTilbage) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Tilbage") } },
                actions = {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Mere") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Omdøb") }, onClick = { menu = false; omdoeb = true })
                        DropdownMenuItem(text = { Text("Ny telefon (ny QR-kode)") }, onClick = { menu = false; onNyParring() })
                        DropdownMenuItem(text = { Text("Fjern barnet", color = MaterialTheme.colorScheme.error) }, onClick = { menu = false; fjern = true })
                    }
                },
            )
        },
    ) { indre ->
        LazyColumn(
            Modifier.fillMaxSize().padding(indre),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (fejl != null) item { FejlBoks(fejl, onLukFejl) }

            // ---- Telefonen ----
            item {
                when {
                    !barn.parret -> Kort {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Telefonen er ikke forbundet", fontWeight = FontWeight.Bold)
                            Text("Lav en QR-kode, og scan den med Skærmro på ${barn.navn}s telefon.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Button(onClick = onNyParring) { Text("Vis QR-kode") }
                        }
                    }
                    barn.status == null -> Besked("Telefonen er forbundet, men har ikke sendt noget endnu. Den skal have alle tilladelser først.", fejl = false)
                    else -> {
                        val s = barn.status
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                listOfNotNull(
                                    barn.enhed?.model,
                                    "set ${sidenTekst(s.opdateret, nuMs)}",
                                    s.batteri?.let { "🔋 $it %" },
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (erTavs(s.opdateret, nuMs)) {
                                Besked(
                                    "Telefonen har ikke meldt sig siden ${sidenTekst(s.opdateret, nuMs)}. Den er måske slukket, uden internet, " +
                                        "eller også er Skærmro blevet lukket af strømbesparelse.",
                                )
                            }
                            if (s.beskyttelse.mangler.isNotEmpty()) {
                                Besked(
                                    "Slået fra på telefonen: ${s.beskyttelse.mangler.joinToString(", ").lowercase()}." +
                                        if (!s.beskyttelse.virker) " Skærmro kan ikke måle eller spærre, før det er slået til igen." else "",
                                    fejl = !s.beskyttelse.virker,
                                    titel = if (!s.beskyttelse.virker) "⚠️ Beskyttelsen virker ikke" else null,
                                )
                            }
                        }
                    }
                }
            }

            // ---- Skærmtid i dag ----
            item {
                Afsnit("Skærmtid i dag")
                Kort {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(varighed(brugt), fontSize = 32.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.width(8.dp))
                            val graense = r.dagligGraense
                            Text(
                                if (graense != null) "af ${varighed(graense + ekstraMinutter(r, idag))}" else "ingen grænse",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(bottom = 6.dp),
                            )
                        }
                        r.dagligGraense?.let { Tidsbjaelke(brugt / (it + ekstraMinutter(r, idag)).toFloat()) }
                        val top = status?.apps.orEmpty().take(5)
                        if (top.isEmpty()) {
                            Text("Ingen apps brugt i dag endnu.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            val mest = top.maxOf { it.minutter }.coerceAtLeast(1)
                            top.forEach { a ->
                                Column {
                                    Row {
                                        Text(a.navn, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(varighed(a.minutter), fontWeight = FontWeight.Medium)
                                    }
                                    Tidsbjaelke(a.minutter / mest.toFloat(), Modifier.padding(top = 4.dp), MaterialTheme.colorScheme.secondary, advarVedFuld = false)
                                }
                            }
                        }
                    }
                }
            }

            // ---- Lige nu: pause og ekstra tid ----
            item {
                Afsnit("Lige nu")
                Kort {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (erPaaPause(r, nuMs)) {
                            val til = Instant.ofEpochMilli(r.pauseTil!!).atZone(zone)
                            Text(
                                "⏸️ På pause til ${if (til.toLocalDate() != idag) "i morgen " else ""}kl. ${klokkenTekst(til.toLocalTime())}",
                                fontWeight = FontWeight.Bold,
                            )
                            Button(onClick = { onRegler(r.copy(pauseTil = null)) }) { Text("Stop pausen") }
                        } else {
                            Text("Sæt telefonen på pause", fontWeight = FontWeight.Bold)
                            Text(
                                "Alle apps spærres, undtagen telefon, SMS og apps, der altid er tilladt.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilledTonalButton(onClick = { onRegler(r.copy(pauseTil = nuMs + 30 * 60_000L)) }) { Text("30 min") }
                                FilledTonalButton(onClick = { onRegler(r.copy(pauseTil = nuMs + 60 * 60_000L)) }) { Text("1 time") }
                                FilledTonalButton(onClick = { onRegler(r.copy(pauseTil = naesteGang(morgen(r), nu))) }) {
                                    Text("Til kl. ${klokkenTekst(morgen(r))}")
                                }
                            }
                        }
                        if (r.dagligGraense != null || r.appGraenser.isNotEmpty()) {
                            HorizontalDivider()
                            Text("Giv ekstra tid i dag", fontWeight = FontWeight.Bold)
                            val ekstra = ekstraMinutter(r, idag)
                            if (ekstra > 0) {
                                Text("${barn.navn} har fået ${varighed(ekstra)} ekstra i dag.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(15, 30, 60).forEach { m ->
                                    FilledTonalButton(onClick = { onRegler(r.medEkstraTid(m, idag)) }) { Text("+ ${varighed(m)}") }
                                }
                            }
                        }
                    }
                }
            }

            // ---- Regler ----
            item {
                Afsnit("Regler")
                Kort {
                    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                        RegelLinje("Daglig skærmtid", r.dagligGraense?.let { varighed(it) } ?: "Ingen grænse") { dagligDialog = true }
                        HorizontalDivider()
                        RegelLinje(
                            "Sengetid",
                            if (r.sengetidFra != null && r.sengetidTil != null) "${klokkenTekst(r.sengetidFra)}–${klokkenTekst(r.sengetidTil)}" else "Ingen",
                        ) { sengetidDialog = true }
                    }
                }
            }

            // ---- Apps ----
            item {
                Afsnit(
                    "Apps",
                    undertekst = if (barn.apps.isEmpty()) null else "Tryk på en app for at sætte en grænse eller spærre den.",
                )
                if (barn.apps.size > 8) {
                    OutlinedTextField(
                        value = soeg,
                        onValueChange = { soeg = it },
                        placeholder = { Text("Søg efter en app") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                    )
                }
                if (barn.apps.isEmpty()) {
                    Text("Listen kommer, når telefonen har sendt sin første status.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            val apps = sorterApps(barn.apps, r, forbrug).filter { soeg.isBlank() || it.navn.contains(soeg.trim(), ignoreCase = true) }
            items(apps, key = { "app:" + it.pakke }) { a ->
                AppLinje(a, forbrug[a.pakke], r.appValg(a.pakke)) { appDialog = a.pakke }
            }

            // ---- Placering ----
            item {
                Afsnit("Placering")
                Kort {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        val p = barn.placering
                        if (p == null) {
                            Text("Ingen placering endnu. Barnet skal tillade placering i Skærmro på sin telefon.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            Text("📍 Set ${sidenTekst(p.tid, nuMs)}", fontWeight = FontWeight.Bold)
                            Text(
                                "Nøjagtighed: ca. ${p.noejagtighedMeter.toInt()} m",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (placeringBedt) {
                            Text(
                                "Telefonen er bedt om en ny placering. Den kommer typisk inden for et minut, hvis telefonen er tændt og på nettet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (p != null) Button(onClick = { onVisKort(p) }) { Text("Vis på kort") }
                            OutlinedButton(onClick = { placeringBedt = true; onOpdaterPlacering() }, enabled = barn.parret) { Text("Opdater nu") }
                        }
                    }
                }
            }

            // ---- Hændelser ----
            item { Afsnit("Seneste hændelser") }
            if (haendelser.isEmpty()) {
                item { Text("Ingen hændelser endnu.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(haendelser, key = { "h:" + it.id }) { h ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Text(h.type.emoji, fontSize = 20.sp)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(h.tekst)
                        Text(sidenTekst(h.tid, nuMs), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }

    if (omdoeb) {
        BarnDialog("Omdøb", "Gem", barn.navn, barn.emoji, onGem = onOmdoeb, onLuk = { omdoeb = false })
    }
    if (fjern) {
        BekraeftDialog(
            "Fjern ${barn.navn}?",
            "Reglerne og hændelserne slettes, og ${barn.navn}s telefon holder op med at spærre. Skærmro kan derefter afinstalleres på telefonen.",
            "Fjern",
            onJa = onFjern,
            onLuk = { fjern = false },
        )
    }
    if (dagligDialog) {
        MinutDialog(
            titel = "Daglig skærmtid",
            forklaring = "Telefon, SMS og apps, der altid er tilladt, tæller ikke med.",
            nuvaerende = r.dagligGraense,
            fra = 15, til = 8 * 60, trin = 15,
            onGem = { onRegler(r.copy(dagligGraense = it)) },
            onLuk = { dagligDialog = false },
        )
    }
    if (sengetidDialog) {
        SengetidDialog(r.sengetidFra, r.sengetidTil, onGem = { fra, til -> onRegler(r.copy(sengetidFra = fra, sengetidTil = til)) }, onLuk = { sengetidDialog = false })
    }
    appDialog?.let { pakke ->
        val app = barn.apps.firstOrNull { it.pakke == pakke } ?: AppInfo(pakke, pakke)
        AppDialog(app, forbrug[pakke], r.appValg(pakke), onValg = { onRegler(r.medAppValg(pakke, it)) }, onLuk = { appDialog = null })
    }
}

/** Spærrede og begrænsede apps først, så de mest brugte, så resten alfabetisk. */
fun sorterApps(apps: List<AppInfo>, r: Regler, forbrug: Map<String, Int>): List<AppInfo> =
    apps.sortedWith(
        compareBy<AppInfo> { if (r.appValg(it.pakke) == AppValg.Tilladt) 1 else 0 }
            .thenByDescending { forbrug[it.pakke] ?: 0 }
            .thenBy { it.navn.lowercase() },
    )

@Composable
private fun RegelLinje(titel: String, vaerdi: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(titel, Modifier.weight(1f))
        Text(vaerdi, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun AppLinje(app: AppInfo, minutter: Int?, valg: AppValg, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(app.navn, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (minutter != null && minutter > 0) "${varighed(minutter)} i dag" else "Ikke brugt i dag",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        when (valg) {
            AppValg.Tilladt -> {}
            is AppValg.Graense -> Maerke("⏰ ${varighed(valg.minutter)}")
            AppValg.Spaerret -> Maerke("⛔ Spærret", advarsel = true)
            AppValg.AltidTilladt -> Maerke("✅ Altid")
        }
    }
}

@Composable
fun MinutDialog(
    titel: String,
    forklaring: String?,
    nuvaerende: Int?,
    fra: Int,
    til: Int,
    trin: Int,
    onGem: (Int?) -> Unit,
    onLuk: () -> Unit,
) {
    var vaerdi by rememberSaveable { mutableFloatStateOf((nuvaerende ?: 120).coerceIn(fra, til).toFloat()) }
    val minutter = (Math.round(vaerdi / trin) * trin).coerceIn(fra, til)
    AlertDialog(
        onDismissRequest = onLuk,
        title = { Text(titel) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (forklaring != null) Text(forklaring, style = MaterialTheme.typography.bodySmall)
                Text(varighed(minutter), fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Slider(
                    value = vaerdi,
                    onValueChange = { vaerdi = it },
                    valueRange = fra.toFloat()..til.toFloat(),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onGem(minutter); onLuk() }) { Text("Gem") } },
        dismissButton = {
            Row {
                TextButton(onClick = { onGem(null); onLuk() }) { Text("Ingen grænse") }
                TextButton(onClick = onLuk) { Text("Annuller") }
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SengetidDialog(fra: String?, til: String?, onGem: (String?, String?) -> Unit, onLuk: () -> Unit) {
    var start by rememberSaveable { mutableStateOf(klokken(fra) ?: LocalTime.of(20, 30)) }
    var slut by rememberSaveable { mutableStateOf(klokken(til) ?: LocalTime.of(7, 0)) }
    AlertDialog(
        onDismissRequest = onLuk,
        title = { Text("Sengetid") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("I sengetiden er alle apps spærret, undtagen telefon, SMS og apps, der altid er tilladt.", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(LocalTime.of(19, 30), LocalTime.of(20, 0), LocalTime.of(20, 30), LocalTime.of(21, 0), LocalTime.of(22, 0)).forEach { t ->
                        FilterChip(selected = start == t, onClick = { start = t }, label = { Text(klokkenTekst(t)) })
                    }
                }
                Tidsvaelger("Fra", start) { start = it }
                Tidsvaelger("Til", slut) { slut = it }
            }
        },
        confirmButton = {
            TextButton(onClick = { onGem(start.toString(), slut.toString()); onLuk() }, enabled = start != slut) { Text("Gem") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { onGem(null, null); onLuk() }) { Text("Ingen sengetid") }
                TextButton(onClick = onLuk) { Text("Annuller") }
            }
        },
    )
}

@Composable
private fun Tidsvaelger(titel: String, tid: LocalTime, onTid: (LocalTime) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(titel, Modifier.width(36.dp), fontWeight = FontWeight.Bold)
        OutlinedButton(onClick = { onTid(tid.minusMinutes(15)) }) { Text("−") }
        Text(klokkenTekst(tid), Modifier.weight(1f), fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        OutlinedButton(onClick = { onTid(tid.plusMinutes(15)) }) { Text("+") }
    }
}

@Composable
fun AppDialog(app: AppInfo, minutter: Int?, valg: AppValg, onValg: (AppValg) -> Unit, onLuk: () -> Unit) {
    var valgt by rememberSaveable(stateSaver = appValgGemmer) { mutableStateOf(valg) }
    var graense by rememberSaveable { mutableFloatStateOf(((valg as? AppValg.Graense)?.minutter ?: 60).coerceIn(5, 240).toFloat()) }
    val graenseMin = (Math.round(graense / 5) * 5).coerceIn(5, 240)
    AlertDialog(
        onDismissRequest = onLuk,
        title = { Text(app.navn) },
        text = {
            Column {
                Text(
                    if (minutter != null && minutter > 0) "Brugt ${varighed(minutter)} i dag." else "Ikke brugt i dag.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
                ValgLinje("Følg de almindelige regler", valgt == AppValg.Tilladt) { valgt = AppValg.Tilladt }
                ValgLinje("Tidsgrænse pr. dag", valgt is AppValg.Graense) { valgt = AppValg.Graense(graenseMin) }
                if (valgt is AppValg.Graense) {
                    Text(varighed(graenseMin), fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 48.dp))
                    Slider(
                        value = graense,
                        onValueChange = { graense = it },
                        valueRange = 5f..240f,
                        modifier = Modifier.padding(start = 40.dp),
                    )
                }
                ValgLinje("Spærret", valgt == AppValg.Spaerret) { valgt = AppValg.Spaerret }
                ValgLinje("Altid tilladt (også ved sengetid)", valgt == AppValg.AltidTilladt) { valgt = AppValg.AltidTilladt }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onValg(if (valgt is AppValg.Graense) AppValg.Graense(graenseMin) else valgt)
                onLuk()
            }) { Text("Gem") }
        },
        dismissButton = { TextButton(onClick = onLuk) { Text("Annuller") } },
    )
}

@Composable
private fun ValgLinje(tekst: String, valgt: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = valgt, onClick = onClick, role = Role.RadioButton).padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = valgt, onClick = null, modifier = Modifier.padding(12.dp))
        Text(tekst)
    }
}

private val appValgGemmer = androidx.compose.runtime.saveable.Saver<AppValg, String>(
    save = {
        when (it) {
            AppValg.Tilladt -> "t"
            AppValg.Spaerret -> "s"
            AppValg.AltidTilladt -> "a"
            is AppValg.Graense -> "g${it.minutter}"
        }
    },
    restore = {
        when {
            it == "s" -> AppValg.Spaerret
            it == "a" -> AppValg.AltidTilladt
            it.startsWith("g") -> AppValg.Graense(it.drop(1).toIntOrNull() ?: 60)
            else -> AppValg.Tilladt
        }
    },
)
