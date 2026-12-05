package dk.skaermro.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Directions
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dk.skaermro.logik.erOmtrentlig
import dk.skaermro.logik.noejagtighedTekst
import dk.skaermro.logik.sidenTekst
import dk.skaermro.model.Barn
import dk.skaermro.ui.tema.Farver

/** Så længe telefonen har til at svare, før vi siger, at den måske er slukket. */
private const val SVARTID_MS = 3 * 60_000L

/**
 * Kortet over hele skærmen, som "Find" i telefonens egne apps: børnenes
 * telefoner på et rigtigt kort, adressen, hvor nøjagtig placeringen er, en
 * knap til en frisk placering og rutevejledning i Google Maps.
 */
@Composable
fun KortSkaerm(
    boern: List<Barn>,
    valgtId: String?,
    nuMs: Long,
    /** Bed med det samme den valgte telefon om en ny placering, fx fra "Find telefon". */
    opdaterNu: Boolean,
    onVaelg: (String) -> Unit,
    onOpdater: (Barn) -> Unit,
    onRute: (Barn) -> Unit,
    onTilbage: () -> Unit,
) {
    val medPlacering = boern.filter { it.placering != null }
    val punkter = medPlacering.mapNotNull { it.kortPunkt() }
    val valgt = boern.firstOrNull { it.id == valgtId } ?: medPlacering.firstOrNull()
    // Børnene, man kan vælge imellem forneden: dem med en placering og det valgte.
    val valg = boern.filter { it.placering != null || it.id == valgt?.id }
    // Hvornår forælderen bad hvert barns telefon om en ny placering.
    var bedt by rememberSaveable { mutableStateOf(mapOf<String, Long>()) }
    fun opdater(b: Barn) {
        bedt = bedt + (b.id to nuMs)
        onOpdater(b)
    }

    // Er placeringen mere end 5 minutter gammel, bedes telefonen om en ny, når kortet åbnes.
    LaunchedEffect(valgt?.id) {
        val b = valgt ?: return@LaunchedEffect
        val gammel = b.placering.let { it == null || nuMs - it.tid > 5 * 60_000 }
        if (b.parret && b.id !in bedt && (opdaterNu || gammel)) opdater(b)
    }

    val taethed = LocalDensity.current
    var panelHoejde by remember { mutableStateOf(0.dp) }

    Box(Modifier.fillMaxSize()) {
        Kortvisning(
            punkter,
            Modifier.fillMaxSize(),
            valgt = valgt?.id,
            interaktiv = true,
            luftForoven = 72.dp,
            luftForneden = panelHoejde,
            beskrivelse = "Kort over, hvor børnenes telefoner er",
            onVaelg = onVaelg,
        )

        Surface(
            onClick = onTilbage,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceBright,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = 4.dp,
            modifier = Modifier.statusBarsPadding().padding(12.dp).size(48.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Tilbage")
            }
        }

        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.surfaceBright,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .widthIn(max = 600.dp)
                .fillMaxWidth()
                .onSizeChanged { panelHoejde = with(taethed) { it.height.toDp() } },
        ) {
            Column(Modifier.navigationBarsPadding().padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 16.dp)) {
                if (valg.size > 1) {
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        valg.forEach { b ->
                            FilterChip(
                                selected = b.id == valgt?.id,
                                onClick = { onVaelg(b.id) },
                                label = { Text(b.navn) },
                                leadingIcon = { Ansigt(b.emoji, 24.dp) },
                                shape = RoundedCornerShape(50),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = Farver.godFlade,
                                    selectedLabelColor = MaterialTheme.colorScheme.onSurface,
                                ),
                                border = FilterChipDefaults.filterChipBorder(
                                    enabled = true,
                                    selected = b.id == valgt?.id,
                                    selectedBorderColor = Farver.god,
                                    borderColor = MaterialTheme.colorScheme.outlineVariant,
                                ),
                            )
                        }
                    }
                }
                if (valgt == null) {
                    Text("Ingen placering endnu", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(
                        "Børnenes telefoner sender deres placering, når de har fået lov til det i Skærmro.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    BarnetsSted(valgt, nuMs, bedt[valgt.id], onOpdater = { opdater(valgt) }, onRute = { onRute(valgt) })
                }
            }
        }
    }
}

@Composable
private fun BarnetsSted(barn: Barn, nuMs: Long, bedtMs: Long?, onOpdater: () -> Unit, onRute: () -> Unit) {
    val p = barn.placering
    // En ny placering kan være op til et halvt minut gammel, når telefonen sender den.
    val venter = bedtMs != null && (p == null || p.tid < bedtMs - 30_000)
    if (p == null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Ansigt(barn.emoji, 52.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(barn.navn, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    "Ingen placering endnu. ${barn.navn} skal give Skærmro lov til at se placeringen.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        VenterTekst(barn, nuMs, bedtMs.takeIf { venter })
        Spacer(Modifier.height(16.dp))
        StorKnap("Opdatér", onOpdater, enabled = barn.parret, arbejder = venter && nuMs - bedtMs < SVARTID_MS, ikon = Icons.Rounded.MyLocation, tonal = true, arbejderTekst = "Henter …")
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Ansigt(barn.emoji, 52.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                barn.navn,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                adresse(p) ?: "Finder adressen …",
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Maerke("Set ${sidenTekst(p.tid, nuMs)}")
        Maerke(noejagtighedTekst(p.noejagtighedMeter), tone = if (p.erOmtrentlig()) Tone.ADVARSEL else Tone.GOD)
    }
    if (p.erOmtrentlig()) {
        Banner(
            "Telefonen må kun sige omtrent, hvor den er. Slå \"Præcis placering\" til for Skærmro på ${barn.navn}s telefon.",
            Modifier.padding(top = 12.dp),
            titel = "Kun omtrentlig placering",
        )
    }
    VenterTekst(barn, nuMs, bedtMs.takeIf { venter })
    Spacer(Modifier.height(16.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        StorKnap("Opdatér", onOpdater, Modifier.weight(1f), enabled = barn.parret, arbejder = venter && nuMs - bedtMs < SVARTID_MS, ikon = Icons.Rounded.MyLocation, tonal = true, arbejderTekst = "Henter …")
        StorKnap("Rute", onRute, Modifier.weight(1f), ikon = Icons.Rounded.Directions)
    }
}

/** "Emmas telefon er bedt om en ny placering …", mens vi venter på svar. */
@Composable
private fun VenterTekst(barn: Barn, nuMs: Long, bedtMs: Long?) {
    if (bedtMs == null) return
    Text(
        if (nuMs - bedtMs < SVARTID_MS) {
            "${barn.navn}s telefon er bedt om en ny placering. Den kommer som regel inden for et minut."
        } else {
            "${barn.navn}s telefon har ikke svaret. Den er måske slukket eller uden internet."
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 12.dp),
    )
}
