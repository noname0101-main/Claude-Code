package dk.skaermro.ui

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.GppBad
import androidx.compose.material.icons.rounded.HourglassBottom
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.MoreTime
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QuestionAnswer
import androidx.compose.material.icons.rounded.School
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dk.skaermro.logik.AppValg
import dk.skaermro.logik.Kategori
import dk.skaermro.logik.Spaerring
import dk.skaermro.logik.appValg
import dk.skaermro.logik.ekstraMinutter
import dk.skaermro.logik.ekstraSpaerring
import dk.skaermro.logik.erPaaPause
import dk.skaermro.logik.erSengetid
import dk.skaermro.logik.erSkoletid
import dk.skaermro.logik.gemAppValg
import dk.skaermro.logik.erTavs
import dk.skaermro.logik.dansk
import dk.skaermro.logik.klokken
import dk.skaermro.logik.klokkenTekst
import dk.skaermro.logik.medPause
import dk.skaermro.logik.medEkstraTid
import dk.skaermro.logik.minutterTilbage
import dk.skaermro.logik.morgen
import dk.skaermro.logik.sidenTekst
import dk.skaermro.logik.spoergsmaal
import dk.skaermro.logik.startAfDag
import dk.skaermro.logik.Niveau
import dk.skaermro.logik.telefonstatus
import dk.skaermro.logik.erOmtrentlig
import dk.skaermro.logik.noejagtighedTekst
import dk.skaermro.logik.varighed
import dk.skaermro.logik.venterStadig
import dk.skaermro.model.AppInfo
import dk.skaermro.model.Barn
import dk.skaermro.model.Haendelse
import dk.skaermro.model.HaendelsesType
import dk.skaermro.model.Regler
import dk.skaermro.ui.tema.Farver
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** Hvilket ark der er åbent på barnets side. */
private enum class AabentArk { PAUSE, EKSTRA, DAGLIG, SENGETID, SKOLETID, KATEGORIER }

/**
 * Alt om ét barn, bygget som Family Link og Digital Wellbeing: skærmtiden som
 * en ring øverst, genveje til pause og ekstra tid, grænser, apps, placering og
 * aktivitet i grupper.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BarnDetalje(
    barn: Barn,
    haendelser: List<Haendelse>,
    nuMs: Long,
    fejl: String?,
    onRegler: (Regler) -> Unit,
    onOpdaterPlacering: () -> Unit,
    /** Åbner kortet over hele skærmen; med [opdaterNu] bedes telefonen også om en ny placering. */
    onVisKort: (opdaterNu: Boolean) -> Unit,
    onNyParring: () -> Unit,
    onOmdoeb: (String, String) -> Unit,
    onFjern: () -> Unit,
    onLukFejl: () -> Unit,
    onTilbage: () -> Unit,
    onKopierRegler: () -> Unit = {},
    /** Forælderen svarer på barnets anmodninger: dem, svaret gælder, "ja" eller "nej", og eventuelt nye regler. */
    onSvar: (List<Haendelse>, String, Regler?) -> Unit = { _, _, r -> if (r != null) onRegler(r) },
) {
    val zone = ZoneId.systemDefault()
    val nu = Instant.ofEpochMilli(nuMs).atZone(zone)
    val idag = nu.toLocalDate()
    val r = barn.regler
    val status = barn.status?.takeIf { it.opdateret >= startAfDag(idag, zone) }
    val brugt = barn.minutterIDag(nuMs)
    val forbrug = status?.apps?.associate { it.pakke to it.minutter } ?: emptyMap()
    val pause = erPaaPause(r, nuMs)
    val telefon = telefonstatus(barn, nuMs)
    val venter = r.venterStadig(barn.status?.venter.orEmpty())
    val spoergsmaal = spoergsmaal(r, barn.status?.venter.orEmpty(), haendelser, nuMs)
    val kategorier = barn.apps.associate { it.pakke to Kategori.fra(it.kategori) }
    fun spaerring(pakke: String) = r.ekstraSpaerring(pakke, kategorier[pakke], pakke in venter)
    // Samme farver som i ringen, så en app har samme farve begge steder.
    val ringfarver = rememberAppFarver(status?.apps.orEmpty().sortedByDescending { it.minutter }.take(4).map { it.pakke })

    var ark by rememberSaveable { mutableStateOf<AabentArk?>(null) }
    var appArk by rememberSaveable { mutableStateOf<String?>(null) }
    var omdoeb by rememberSaveable { mutableStateOf(false) }
    var fjern by rememberSaveable { mutableStateOf(false) }
    var soeg by rememberSaveable { mutableStateOf("") }
    var placeringBedt by rememberSaveable { mutableStateOf(false) }
    val rul = TopAppBarDefaults.pinnedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(rul.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = { IconButton(onClick = onTilbage) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Tilbage") } },
                actions = {
                    // Pillen viser beskyttelsen; "På pause" kun, når pausen også kan håndhæves.
                    val pillePause = pause && telefon.niveau == Niveau.BESKYTTET
                    StatusPille(
                        if (pillePause) "På pause" else telefon.titel,
                        if (pillePause) Farver.god else niveauFarve(telefon.niveau),
                        Modifier.padding(end = 12.dp),
                    )
                },
                colors = topbjaelkeFarver(),
                scrollBehavior = rul,
            )
        },
    ) { indre ->
      BoxWithConstraints(Modifier.fillMaxSize().padding(indre)) {
        val side = sidemargen()
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = side, end = side, bottom = 40.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // ---- Barnet, telefonen og den store pauseknap, som i Nover ----
            item(key = "status") {
                Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    StatusHelt(
                        if (pause) "På pause" else telefon.titel,
                        undertitel = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Ansigt(barn.emoji, 28.dp)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    listOfNotNull(barn.navn, barn.enhed?.model).joinToString(" · "),
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        },
                        tekst = if (pause) {
                            "Alle apps er spærret, undtagen telefon, SMS og apps, der altid er tilladt"
                        } else {
                            telefon.tekst + (barn.status?.batteri?.let { " · $it % strøm" } ?: "")
                        },
                        tal = when {
                            pause -> nedtaellingTil(r.pauseTil!!, nuMs)
                            barn.parret -> varighed(brugt) + (r.dagligGraense?.let { " / " + varighed(it + ekstraMinutter(r, idag)) } ?: "")
                            else -> null
                        },
                        talTekst = if (pause) "til pausen slutter" else "skærmtid i dag",
                    )
                    Spacer(Modifier.height(16.dp))
                    RundKnap(
                        if (pause) "Stop pause" else "Pause",
                        Icons.Rounded.PowerSettingsNew,
                        aktiv = pause,
                        enabled = barn.parret,
                        onClick = { if (pause) onRegler(r.copy(pauseTil = null)) else ark = AabentArk.PAUSE },
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Genvej("Ekstra tid", Icons.Rounded.MoreTime, onClick = { ark = AabentArk.EKSTRA }, modifier = Modifier.weight(1f))
                        Genvej(
                            "Find telefon", Icons.Rounded.MyLocation,
                            onClick = { onVisKort(true) },
                            enabled = barn.parret,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }

            // ---- Advarsler ----
            if (fejl != null) item { FejlBoks(fejl, onLukFejl, Modifier.padding(bottom = 8.dp)) }
            val s = barn.status
            val advarsel: (@Composable () -> Unit)? = when {
                !barn.parret -> { ->
                    Banner(
                        "Lav en QR-kode, og scan den med Skærmro på ${barn.navn}s telefon.",
                        tone = Tone.INFO, titel = "Telefonen er ikke forbundet", ikon = Icons.Rounded.QrCode2,
                        handling = "Vis QR-kode" to onNyParring,
                    )
                }
                s == null -> { -> Banner("Telefonen er forbundet, men skal have alle tilladelser, før den sender noget.", tone = Tone.INFO) }
                !s.beskyttelse.virker -> { ->
                    Banner(
                        "Slået fra på telefonen: ${s.beskyttelse.mangler.joinToString(", ").lowercase()}. Skærmro kan ikke måle eller spærre, før det er slået til igen.",
                        tone = Tone.FEJL, titel = "Beskyttelsen virker ikke", ikon = Icons.Rounded.GppBad,
                    )
                }
                erTavs(s.opdateret, nuMs) -> { ->
                    Banner(
                        "Telefonen har ikke meldt sig ${sidenTekst(s.opdateret, nuMs)}. Den er måske slukket eller uden internet.",
                        tone = Tone.ADVARSEL, titel = "Ikke hørt fra telefonen",
                    )
                }
                s.beskyttelse.mangler.isNotEmpty() -> { ->
                    Banner("Slået fra på telefonen: ${s.beskyttelse.mangler.joinToString(", ").lowercase()}.", tone = Tone.INFO)
                }
                else -> null
            }
            if (advarsel != null) item { Box(Modifier.padding(bottom = 8.dp)) { advarsel() } }
            if (Logoer.gamleRegler) {
                item {
                    Banner(
                        "Kopiér sikkerhedsreglerne, og sæt dem ind i Firebase-konsollen under Firestore → Regler. Så kan du se appernes rigtige logoer.",
                        Modifier.padding(bottom = 8.dp),
                        tone = Tone.INFO, titel = "Nye sikkerhedsregler", ikon = Icons.Rounded.Security,
                        handling = "Kopiér reglerne" to onKopierRegler,
                    )
                }
            }

            // ---- Venter på dig ----
            if (spoergsmaal.isNotEmpty()) {
                item(key = "venter") {
                    Sektion("Venter på dig") {
                        Maerke("${spoergsmaal.size}", tone = Tone.ADVARSEL, modifier = Modifier.padding(end = 8.dp))
                    }
                }
                items(spoergsmaal.size, key = { "s:" + spoergsmaal[it].noegle }) { i ->
                    Box(Modifier.padding(bottom = 8.dp)) {
                        SpoergsmaalKort(spoergsmaal[i], barn.navn, barn.apps, r, nuMs, onSvar)
                    }
                }
            }

            // ---- Skærmtid i dag ----
            item {
                SkaermtidKort(barn, status?.apps.orEmpty().map { Triple(it.pakke, it.navn, it.minutter) }, brugt, r, idag, nuMs)
            }
            if (barn.status != null) {
                item {
                    UgeKort(
                        "Seneste 7 dage",
                        ugeData(barn.status.uge, idag, if (status != null) brugt else null),
                        r.dagligGraense,
                        idag,
                        Modifier.padding(top = 8.dp),
                    )
                }
            }

            // En pause står allerede øverst.
            if (!pause && erSengetid(r, nu.toLocalTime())) {
                item {
                    Banner(
                        "Telefonen er spærret til kl. ${klokkenTekst(r.sengetidTil)}.",
                        tone = Tone.GOD, titel = "Sengetid", ikon = Icons.Rounded.Bedtime,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            } else if (!pause && erSkoletid(r, nu.toLocalDateTime())) {
                item {
                    Banner(
                        "Telefonen er spærret til kl. ${klokkenTekst(r.skoletidTil)}, undtagen telefon, SMS og apps, der altid er tilladt.",
                        tone = Tone.GOD, titel = "Skoletid", ikon = Icons.Rounded.School,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }

            // ---- Grænser ----
            item { Sektion("Grænser") }
            item {
                Gruppe {
                    Raekke(
                        "Daglig skærmtid",
                        undertekst = r.dagligGraense?.let { "${varighed(it)} om dagen" } ?: "Ingen grænse",
                        ikon = Icons.Rounded.HourglassBottom,
                        pil = true,
                        onClick = { ark = AabentArk.DAGLIG },
                    )
                    Raekke(
                        "Sengetid",
                        undertekst = if (r.sengetidFra != null && r.sengetidTil != null) "${klokkenTekst(r.sengetidFra)}–${klokkenTekst(r.sengetidTil)} hver dag" else "Slået fra",
                        ikon = Icons.Rounded.Bedtime,
                        pil = true,
                        onClick = { ark = AabentArk.SENGETID },
                    )
                }
            }

            // ---- Sikkerhed ----
            item { Sektion("Sikkerhed") }
            item {
                SikkerhedGruppe(r, nuMs, onRegler, onSkoletid = { ark = AabentArk.SKOLETID }, onKategorier = { ark = AabentArk.KATEGORIER })
            }

            // ---- Apps ----
            item {
                Sektion("Apps") {
                    if (barn.apps.isNotEmpty()) {
                        Text("${barn.apps.size}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 8.dp))
                    }
                }
            }
            if (barn.apps.size > 8) {
                item {
                    OutlinedTextField(
                        value = soeg,
                        onValueChange = { soeg = it },
                        placeholder = { Text("Søg efter en app") },
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                        singleLine = true,
                        shape = RoundedCornerShape(28.dp),
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    )
                }
            }
            if (barn.apps.isEmpty()) {
                item {
                    Kort {
                        Text(
                            "Listen kommer, når telefonen har sendt sin første status.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(20.dp),
                        )
                    }
                }
            }
            val apps = sorterApps(barn.apps, r, forbrug, ::spaerring).filter { soeg.isBlank() || it.navn.contains(soeg.trim(), ignoreCase = true) }
            itemsIndexed(apps, key = { _, a -> "app:" + a.pakke }) { i, a ->
                AppRaekke(
                    a, ringfarver[a.pakke] ?: appFarve(a.pakke), forbrug[a.pakke], r.appValg(a.pakke), gruppeForm(i, apps.size),
                    spaerring = spaerring(a.pakke), kategori = kategorier[a.pakke],
                ) { appArk = a.pakke }
            }

            // ---- Placering ----
            item { Sektion("Placering") }
            item {
                Kort {
                    val p = barn.placering
                    val punkt = barn.kortPunkt()
                    if (punkt != null) {
                        Kortvisning(
                            listOf(punkt),
                            Modifier.fillMaxWidth().height(200.dp),
                            beskrivelse = "Kort over, hvor ${barn.navn}s telefon er",
                            onClick = { onVisKort(false) },
                        )
                    }
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IkonCirkel(Icons.Rounded.LocationOn, stoerrelse = 44.dp)
                            Spacer(Modifier.width(16.dp))
                            Column {
                                Text(
                                    if (p == null) "Ingen placering endnu" else adresse(p) ?: "Finder adressen …",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    if (p == null) {
                                        "Barnet skal tillade placering i Skærmro."
                                    } else {
                                        "Set ${sidenTekst(p.tid, nuMs)} · ${noejagtighedTekst(p.noejagtighedMeter)}"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (p?.erOmtrentlig() == true) Farver.advarsel else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (placeringBedt) {
                            Text(
                                "Telefonen er bedt om en ny placering. Den kommer som regel inden for et minut.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (p != null) {
                                Button(onClick = { onVisKort(false) }) {
                                    Icon(Icons.Rounded.Map, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Åbn kort")
                                }
                            }
                            FilledTonalButton(onClick = { placeringBedt = true; onOpdaterPlacering() }, enabled = barn.parret) { Text("Opdater nu") }
                        }
                    }
                }
            }

            // ---- Aktivitet ----
            item { Sektion("Aktivitet") }
            if (haendelser.isEmpty()) {
                item {
                    Kort { Text("Ingen aktivitet endnu.", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(20.dp)) }
                }
            }
            itemsIndexed(haendelser, key = { _, h -> "h:" + h.id }) { i, h ->
                val (ikon, tone) = haendelsesIkon(h.type)
                val (bg, fg) = toneFarver(tone)
                Raekke(h.tekst, undertekst = sidenTekst(h.tid, nuMs), ikon = ikon, ikonFarve = bg, ikonIndhold = fg, form = gruppeForm(i, haendelser.size))
            }

            // ---- Telefonen ----
            item { Sektion("Telefonen") }
            item {
                Gruppe {
                    Raekke("Skift navn eller figur", ikon = Icons.Rounded.Edit, onClick = { omdoeb = true })
                    Raekke(
                        "Ny telefon",
                        undertekst = "Lav en ny QR-kode. Den gamle telefon mister forbindelsen.",
                        ikon = Icons.Rounded.QrCode2,
                        onClick = onNyParring,
                    )
                    Raekke(
                        "Fjern ${barn.navn}",
                        ikon = Icons.Rounded.Delete,
                        ikonFarve = MaterialTheme.colorScheme.errorContainer,
                        ikonIndhold = MaterialTheme.colorScheme.onErrorContainer,
                        titelFarve = MaterialTheme.colorScheme.error,
                        onClick = { fjern = true },
                    )
                }
            }
        }
      }
    }

    when (ark) {
        AabentArk.PAUSE -> PauseArk(
            "Sæt ${barn.navn} på pause",
            "Til i morgen kl. ${klokkenTekst(morgen(r))}",
            onValg = { onRegler(r.medPause(it, ZonedDateTime.now())) },
            onLuk = { ark = null },
        )
        AabentArk.EKSTRA -> EkstraTidArk(barn.navn, r, idag, onRegler, onLuk = { ark = null })
        AabentArk.DAGLIG -> DagligArk(r.dagligGraense, onGem = { onRegler(r.copy(dagligGraense = it)) }, onLuk = { ark = null })
        AabentArk.SENGETID -> SengetidArk(r.sengetidFra, r.sengetidTil, onGem = { fra, til -> onRegler(r.copy(sengetidFra = fra, sengetidTil = til)) }, onLuk = { ark = null })
        AabentArk.SKOLETID -> SkoletidArk(r, onGem = onRegler, onLuk = { ark = null })
        AabentArk.KATEGORIER -> KategoriArk(r, barn.apps, onGem = onRegler, onLuk = { ark = null })
        null -> {}
    }
    appArk?.let { pakke ->
        val app = barn.apps.firstOrNull { it.pakke == pakke } ?: AppInfo(pakke, pakke)
        val sp = spaerring(pakke)
        AppArk(
            app, forbrug[pakke], r.appValg(pakke),
            onValg = { onRegler(r.gemAppValg(pakke, it, kraeverLov = sp != null)) },
            onLuk = { appArk = null },
            spaerring = sp,
            kategori = kategorier[pakke],
        )
    }
    if (omdoeb) BarnDialog("Skift navn eller figur", "Gem", barn.navn, barn.emoji, onGem = onOmdoeb, onLuk = { omdoeb = false })
    if (fjern) {
        BekraeftDialog(
            "Fjern ${barn.navn}?",
            "Reglerne og aktiviteten slettes, og ${barn.navn}s telefon holder op med at spærre. Skærmro kan derefter afinstalleres på telefonen.",
            "Fjern",
            onJa = onFjern,
            onLuk = { fjern = false },
            ikon = Icons.Rounded.Delete,
        )
    }
}

@Composable
private fun SkaermtidKort(barn: Barn, apps: List<Triple<String, String, Int>>, brugt: Int, r: Regler, idag: java.time.LocalDate, nuMs: Long) {
    val graense = r.dagligGraense?.let { it + ekstraMinutter(r, idag) }
    val top = apps.sortedByDescending { it.third }.take(4)
    val andre = (brugt - top.sumOf { it.third }).coerceAtLeast(0)
    val farver = rememberAppFarver(top.map { it.first })
    val dele = top.map { it.third.toFloat() to farver.getValue(it.first) } +
        (if (andre > 0) listOf(andre.toFloat() to MaterialTheme.colorScheme.outline) else emptyList())
    Kort {
        Column(Modifier.padding(20.dp)) {
            Text("Skærmtid i dag", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Skaermtidsring(dele, helhed = (graense ?: brugt).toFloat(), modifier = Modifier.size(136.dp), tykkelse = 14.dp) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(varighed(brugt), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                        Text(
                            if (graense != null) "af ${varighed(graense)}" else "i alt",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.width(20.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (top.isEmpty()) {
                        Text("Ingen apps brugt i dag endnu.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    top.forEach { (pakke, navn, min) -> Forklaring(farver.getValue(pakke), navn, varighed(min)) }
                    if (andre > 0) Forklaring(MaterialTheme.colorScheme.outline, "Andre", varighed(andre))
                }
            }
            if (graense != null) {
                val tilbage = minutterTilbage(r, idag, brugt * 60_000L) ?: 0
                Spacer(Modifier.height(16.dp))
                val (flade, farve) = toneFarver(if (tilbage > 0) Tone.GOD else Tone.ADVARSEL)
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = flade,
                    contentColor = farve,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Timer, contentDescription = null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(
                            if (tilbage > 0) "${varighed(tilbage)} tilbage i dag" else "Dagens skærmtid er brugt",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        val ekstra = ekstraMinutter(r, idag)
                        if (ekstra > 0) {
                            Spacer(Modifier.weight(1f))
                            Text("+${varighed(ekstra)} ekstra", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Forklaring(farve: androidx.compose.ui.graphics.Color, navn: String, tid: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Surface(shape = CircleShape, color = farve, modifier = Modifier.size(10.dp)) {}
        Spacer(Modifier.width(10.dp))
        Text(navn, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(tid, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun haendelsesIkon(type: HaendelsesType): Pair<ImageVector, Tone> = when (type) {
    HaendelsesType.PARRET -> Icons.Rounded.Link to Tone.INFO
    HaendelsesType.NY_APP -> Icons.Rounded.InstallMobile to Tone.INFO
    HaendelsesType.BESKYTTELSE_FRA -> Icons.Rounded.GppBad to Tone.FEJL
    HaendelsesType.BESKYTTELSE_TIL -> Icons.Rounded.VerifiedUser to Tone.GOD
    HaendelsesType.GRAENSE_NAAET -> Icons.Rounded.HourglassBottom to Tone.ADVARSEL
    HaendelsesType.ANMODNING -> Icons.Rounded.MoreTime to Tone.GOD
    HaendelsesType.GODKEND_APP -> Icons.Rounded.QuestionAnswer to Tone.GOD
    HaendelsesType.BUTIK -> Icons.Rounded.Storefront to Tone.GOD
}

/** Apps, der venter på lov, først, så spærrede og begrænsede apps, så de mest brugte, så resten alfabetisk. */
fun sorterApps(
    apps: List<AppInfo>,
    r: Regler,
    forbrug: Map<String, Int>,
    spaerring: (String) -> Spaerring? = { null },
): List<AppInfo> =
    apps.sortedWith(
        compareBy<AppInfo> {
            when {
                spaerring(it.pakke) == Spaerring.VENTER -> 0
                r.appValg(it.pakke) != AppValg.Tilladt || spaerring(it.pakke) != null -> 1
                else -> 2
            }
        }
            .thenByDescending { forbrug[it.pakke] ?: 0 }
            .thenBy { it.navn.lowercase() },
    )

@Composable
private fun AppRaekke(
    app: AppInfo,
    farve: androidx.compose.ui.graphics.Color,
    minutter: Int?,
    valg: AppValg,
    form: androidx.compose.ui.graphics.Shape,
    spaerring: Spaerring? = null,
    kategori: Kategori? = null,
    onClick: () -> Unit,
) {
    Raekke(
        app.navn,
        undertekst = if (minutter != null && minutter > 0) "${varighed(minutter)} i dag" else "Ikke brugt i dag",
        foran = { AppLogo(app.pakke, app.navn, farve = farve) },
        form = form,
        onClick = onClick,
    ) {
        when (valg) {
            AppValg.Tilladt -> when (spaerring) {
                Spaerring.VENTER -> Maerke("Venter", ikon = Icons.Rounded.HourglassTop, tone = Tone.ADVARSEL)
                Spaerring.KATEGORI -> Maerke(kategori?.navn ?: "Spærret", ikon = Icons.Rounded.Block, tone = Tone.FEJL)
                null -> {}
            }
            is AppValg.Graense -> Maerke(varighed(valg.minutter), ikon = Icons.Rounded.Timer, tone = Tone.GOD)
            AppValg.Spaerret -> Maerke("Spærret", ikon = Icons.Rounded.Block, tone = Tone.FEJL)
            AppValg.AltidTilladt -> Maerke("Altid", ikon = Icons.Rounded.VerifiedUser)
        }
    }
}

// ---------------- Arkene ----------------

/** Hvor længe pausen skal vare: [onValg] får minutterne, eller null for "til i morgen tidlig". */
@Composable
internal fun PauseArk(titel: String, morgenTekst: String, onValg: (Int?) -> Unit, onLuk: () -> Unit) {
    Ark(titel, onLuk, undertekst = "Alle apps spærres, undtagen telefon, SMS og apps, der altid er tilladt.") { luk ->
        Gruppe {
            listOf(30 to "30 minutter", 60 to "1 time", 120 to "2 timer").forEach { (min, tekst) ->
                Raekke(tekst, ikon = Icons.Rounded.Timer, onClick = { onValg(min); luk() })
            }
            Raekke(morgenTekst, ikon = Icons.Rounded.Bedtime, onClick = { onValg(null); luk() })
        }
    }
}

@Composable
private fun EkstraTidArk(navn: String, r: Regler, idag: java.time.LocalDate, onRegler: (Regler) -> Unit, onLuk: () -> Unit) {
    val ekstra = ekstraMinutter(r, idag)
    Ark(
        "Ekstra tid i dag",
        onLuk,
        undertekst = "Lægges oven i den daglige grænse og app-grænserne. Gælder kun i dag.",
    ) { luk ->
        if (r.dagligGraense == null && r.appGraenser.isEmpty()) {
            Banner("$navn har ingen tidsgrænser, så ekstra tid gør ingen forskel lige nu.", tone = Tone.INFO)
        }
        if (ekstra > 0) Maerke("$navn har fået ${varighed(ekstra)} ekstra i dag", ikon = Icons.Rounded.MoreTime, tone = Tone.GOD)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(15, 30, 60).forEach { m ->
                FilledTonalButton(
                    onClick = { onRegler(r.medEkstraTid(m, idag)); luk() },
                    modifier = Modifier.weight(1f).height(64.dp),
                    shape = RoundedCornerShape(20.dp),
                ) { Text("+${varighed(m)}", style = MaterialTheme.typography.titleMedium) }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DagligArk(nuvaerende: Int?, onGem: (Int?) -> Unit, onLuk: () -> Unit) {
    var vaerdi by rememberSaveable { mutableFloatStateOf((nuvaerende ?: 120).coerceIn(15, 480).toFloat()) }
    val minutter = (Math.round(vaerdi / 15) * 15).coerceIn(15, 480)
    Ark("Daglig skærmtid", onLuk, undertekst = "Telefon, SMS og apps, der altid er tilladt, tæller ikke med.") { luk ->
        Text(
            varighed(minutter),
            style = MaterialTheme.typography.displaySmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
        Slider(value = vaerdi, onValueChange = { vaerdi = it }, valueRange = 15f..480f)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(30, 60, 90, 120, 180).forEach { m ->
                FilterChip(selected = minutter == m, onClick = { vaerdi = m.toFloat() }, label = { Text(varighed(m)) })
            }
        }
        ArkKnapper(
            venstre = if (nuvaerende != null) "Ingen grænse" else null,
            onVenstre = { onGem(null); luk() },
            onGem = { onGem(minutter); luk() },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SengetidArk(fra: String?, til: String?, onGem: (String?, String?) -> Unit, onLuk: () -> Unit) {
    var start by rememberSaveable { mutableStateOf(klokken(fra) ?: LocalTime.of(20, 30)) }
    var slut by rememberSaveable { mutableStateOf(klokken(til) ?: LocalTime.of(7, 0)) }
    var vaelger by rememberSaveable { mutableStateOf<Boolean?>(null) } // true = start, false = slut
    Ark("Sengetid", onLuk, undertekst = "Hver dag i dette tidsrum er alle apps spærret, undtagen telefon, SMS og apps, der altid er tilladt.") { luk ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TidFelt("Fra", start, Modifier.weight(1f)) { vaelger = true }
            TidFelt("Til", slut, Modifier.weight(1f)) { vaelger = false }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(LocalTime.of(19, 30), LocalTime.of(20, 0), LocalTime.of(20, 30), LocalTime.of(21, 0), LocalTime.of(22, 0)).forEach { t ->
                FilterChip(selected = start == t, onClick = { start = t }, label = { Text(klokkenTekst(t)) })
            }
        }
        ArkKnapper(
            venstre = if (fra != null) "Slå sengetid fra" else null,
            onVenstre = { onGem(null, null); luk() },
            onGem = { onGem(start.toString(), slut.toString()); luk() },
            kanGemme = start != slut,
        )
    }
    vaelger?.let { erStart ->
        TidVaelger(
            titel = if (erStart) "Sengetid starter" else "Sengetid slutter",
            tid = if (erStart) start else slut,
            onVaelg = { if (erStart) start = it else slut = it; vaelger = null },
            onLuk = { vaelger = null },
        )
    }
}

/** Et ur, man vælger et klokkeslæt på. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TidVaelger(titel: String, tid: LocalTime, onVaelg: (LocalTime) -> Unit, onLuk: () -> Unit) {
    val tilstand = rememberTimePickerState(tid.hour, tid.minute, is24Hour = true)
    AlertDialog(
        onDismissRequest = onLuk,
        title = { Text(titel) },
        text = { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { TimePicker(tilstand) } },
        confirmButton = { TextButton(onClick = { onVaelg(LocalTime.of(tilstand.hour, tilstand.minute)) }) { Text("OK") } },
        dismissButton = { TextButton(onClick = onLuk) { Text("Annuller") } },
    )
}

@Composable
fun TidFelt(titel: String, tid: LocalTime, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceBright, modifier = modifier) {
        Column(Modifier.padding(16.dp)) {
            Text(titel, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(klokkenTekst(tid), style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
fun ArkKnapper(venstre: String?, onVenstre: () -> Unit, onGem: () -> Unit, kanGemme: Boolean = true) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (venstre != null) {
            OutlinedButton(onClick = onVenstre, modifier = Modifier.weight(1f).height(52.dp)) { Text(venstre) }
        }
        Button(onClick = onGem, enabled = kanGemme, modifier = Modifier.weight(1f).height(52.dp)) { Text("Gem") }
    }
}

@Composable
fun AppArk(
    app: AppInfo,
    minutter: Int?,
    valg: AppValg,
    onValg: (AppValg) -> Unit,
    onLuk: () -> Unit,
    /** Appen er spærret, fordi den er ny eller i en spærret kategori. Så skal forælderen vælge selv. */
    spaerring: Spaerring? = null,
    kategori: Kategori? = null,
) {
    // Er appen spærret af noget andet end forælderens eget valg, er intet valgt på forhånd,
    // så "Gem" ikke giver lov ved et uheld.
    var valgt by rememberSaveable(stateSaver = appValgGemmer) { mutableStateOf(if (spaerring != null) null else valg) }
    var graense by rememberSaveable { mutableFloatStateOf(((valg as? AppValg.Graense)?.minutter ?: 60).coerceIn(5, 240).toFloat()) }
    val graenseMin = (Math.round(graense / 5) * 5).coerceIn(5, 240)
    Ark(null, onLuk) { luk ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            AppLogo(app.pakke, app.navn, stoerrelse = 56.dp)
            Spacer(Modifier.width(16.dp))
            Column {
                Text(app.navn, style = MaterialTheme.typography.headlineSmall)
                Text(
                    if (minutter != null && minutter > 0) "Brugt ${varighed(minutter)} i dag" else "Ikke brugt i dag",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        when (spaerring) {
            Spaerring.VENTER -> Banner("Appen er ny og kan først bruges, når I har valgt, hvad der skal gælde for den.", tone = Tone.ADVARSEL, titel = "Venter på jer", ikon = Icons.Rounded.HourglassTop)
            Spaerring.KATEGORI -> Banner(
                "Appen er spærret, fordi ${kategori?.navn?.lowercase(dansk) ?: "dens kategori"} er spærret. Vælg \"Giv lov\" for at undtage den.",
                tone = Tone.FEJL, titel = "Spærret", ikon = kategori?.let { kategoriIkon(it) } ?: Icons.Rounded.Block,
            )
            null -> {}
        }
        Gruppe {
            if (spaerring != null) {
                ValgRaekke("Giv lov", "Må bruges og tæller med i den daglige skærmtid", Icons.Rounded.Tune, valgt == AppValg.Tilladt) { valgt = AppValg.Tilladt }
            } else {
                ValgRaekke("Følg de almindelige regler", "Tæller med i den daglige skærmtid", Icons.Rounded.Tune, valgt == AppValg.Tilladt) { valgt = AppValg.Tilladt }
            }
            ValgRaekke(
                "Tidsgrænse",
                if (valgt is AppValg.Graense) "Højst ${varighed(graenseMin)} om dagen" else "Højst en vis tid om dagen",
                Icons.Rounded.Timer,
                valgt is AppValg.Graense,
                under = if (valgt is AppValg.Graense) {
                    { Slider(value = graense, onValueChange = { graense = it }, valueRange = 5f..240f) }
                } else null,
            ) { valgt = AppValg.Graense(graenseMin) }
            ValgRaekke("Spærret", "Kan slet ikke åbnes", Icons.Rounded.Block, valgt == AppValg.Spaerret) { valgt = AppValg.Spaerret }
            ValgRaekke("Altid tilladt", "Også ved sengetid og pause, og tæller ikke med", Icons.Rounded.VerifiedUser, valgt == AppValg.AltidTilladt) { valgt = AppValg.AltidTilladt }
        }
        StorKnap("Gem", enabled = valgt != null, onClick = {
            val v = valgt ?: return@StorKnap
            onValg(if (v is AppValg.Graense) AppValg.Graense(graenseMin) else v)
            luk()
        })
    }
}

@Composable
private fun ValgRaekke(
    titel: String,
    undertekst: String,
    ikon: ImageVector,
    valgt: Boolean,
    under: (@Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Raekke(
        titel,
        undertekst = undertekst,
        ikon = ikon,
        ikonFarve = if (valgt) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
        ikonIndhold = if (valgt) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
        onClick = onClick,
        under = under,
    ) {
        RadioButton(selected = valgt, onClick = null, modifier = Modifier.padding(start = 8.dp))
    }
}

private val appValgGemmer = Saver<AppValg?, String>(
    save = {
        when (it) {
            null -> "-"
            AppValg.Tilladt -> "t"
            AppValg.Spaerret -> "s"
            AppValg.AltidTilladt -> "a"
            is AppValg.Graense -> "g${it.minutter}"
        }
    },
    restore = {
        when {
            it == "-" -> null
            it == "s" -> AppValg.Spaerret
            it == "a" -> AppValg.AltidTilladt
            it.startsWith("g") -> AppValg.Graense(it.drop(1).toIntOrNull() ?: 60)
            else -> AppValg.Tilladt
        }
    },
)
