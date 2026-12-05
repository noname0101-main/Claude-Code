package dk.familietavlen.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dk.familietavlen.Handlinger
import dk.familietavlen.logik.kommendeDage
import dk.familietavlen.logik.nyId
import dk.familietavlen.model.Begivenhed
import dk.familietavlen.model.FamilieData
import dk.familietavlen.model.Medlem
import java.time.LocalDate

private const val DAGE_FREM = 60

@Composable
fun KalenderSkaerm(data: FamilieData, idag: LocalDate, h: Handlinger) {
    var redigerer by remember { mutableStateOf<Begivenhed?>(null) }
    var erNy by remember { mutableStateOf(false) }

    val dage = data.kommendeDage(idag, DAGE_FREM)

    Box(Modifier.fillMaxSize()) {
        if (dage.isEmpty()) {
            TomTilstand(
                "📅",
                "Ingen aftaler de næste to måneder",
                "Tryk på \"Ny aftale\" for at skrive fodbold, fødselsdage, tandlæge og alt det andet ind.",
            )
        }
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for ((dag, aftaler) in dage) {
                item(key = "dag-$dag") {
                    Afsnit(
                        datoTekst(dag, idag),
                        undertekst = if (dag == idag || dag == idag.plusDays(1)) langDato(dag).storForbogstav() else null,
                    )
                }
                items(aftaler, key = { "$dag-${it.id}" }) { b ->
                    AftaleKort(data, b) { redigerer = b; erNy = false }
                }
            }
        }
        ExtendedFloatingActionButton(
            onClick = {
                redigerer = Begivenhed(nyId(), "", idag)
                erNy = true
            },
            icon = { Icon(Icons.Filled.Add, contentDescription = null) },
            text = { Text("Ny aftale") },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        )
    }

    redigerer?.let { b ->
        AftaleDialog(
            start = b,
            erNy = erNy,
            medlemmer = data.medlemmer,
            idag = idag,
            onGem = { h.gemBegivenhed(it) },
            onSlet = { h.sletBegivenhed(b.id) },
            onLuk = { redigerer = null },
        )
    }
}

@Composable
private fun AftaleKort(data: FamilieData, b: Begivenhed, onClick: () -> Unit) {
    val hvem = b.medlemmer.mapNotNull { data.medlem(it) }
    Tavlekort(onClick = onClick) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                b.tid?.let { klokkenTekst(it) } ?: "Hele\ndagen",
                Modifier.width(64.dp),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
            )
            Column(Modifier.weight(1f)) {
                Text(b.titel, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val detaljer = buildList {
                    if (hvem.isNotEmpty()) add(navneTekst(hvem.map { it.navn }))
                    if (b.ugentlig) add("hver ${ugedagNavn(b.dato.dayOfWeek.value)}")
                    if (b.note.isNotBlank()) add(b.note)
                }
                if (detaljer.isNotEmpty()) {
                    Text(
                        detaljer.joinToString(" · ").storForbogstav(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (hvem.isNotEmpty()) {
                Spacer(Modifier.width(8.dp))
                AvatarRaekke(hvem)
            }
        }
    }
}

@Composable
private fun AftaleDialog(
    start: Begivenhed,
    erNy: Boolean,
    medlemmer: List<Medlem>,
    idag: LocalDate,
    onGem: (Begivenhed) -> Unit,
    onSlet: () -> Unit,
    onLuk: () -> Unit,
) {
    var titel by remember { mutableStateOf(start.titel) }
    var dato by remember { mutableStateOf(start.dato) }
    var tid by remember { mutableStateOf(start.tid) }
    var hvem by remember { mutableStateOf(start.medlemmer) }
    var ugentlig by remember { mutableStateOf(start.ugentlig) }
    var note by remember { mutableStateOf(start.note) }
    var vaelgDato by remember { mutableStateOf(false) }
    var vaelgTid by remember { mutableStateOf(false) }
    var bekraeftSlet by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onLuk,
        title = { Text(if (erNy) "Ny aftale" else "Redigér aftale") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = titel,
                    onValueChange = { titel = it },
                    label = { Text("Hvad skal der ske?") },
                    placeholder = { Text("Fx Fodbold") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth(),
                )

                Felttitel("Hvornår?")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { vaelgDato = true }) { Text(datoTekst(dato, idag)) }
                    OutlinedButton(onClick = { vaelgTid = true }) {
                        Text(tid?.let { "kl. ${klokkenTekst(it)}" } ?: "Hele dagen")
                    }
                }
                if (tid != null) {
                    TextButton(onClick = { tid = null }) { Text("Gør det til hele dagen") }
                }

                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Hver uge")
                        Text(
                            "Hver ${ugedagNavn(dato.dayOfWeek.value)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = ugentlig, onCheckedChange = { ugentlig = it })
                }

                if (medlemmer.isNotEmpty()) {
                    Felttitel("Hvem skal med?")
                    MedlemsVaelger(medlemmer, hvem) { id -> hvem = if (id in hvem) hvem - id else hvem + id }
                }

                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("Note (kan udelades)") },
                    placeholder = { Text("Fx Husk madpakke") },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                )

                if (!erNy) {
                    Spacer(Modifier.padding(top = 8.dp))
                    SletKnap(if (start.ugentlig) "Slet aftalen (alle uger)" else "Slet aftalen") { bekraeftSlet = true }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = titel.isNotBlank(),
                onClick = {
                    onGem(
                        start.copy(
                            titel = titel.trim(),
                            dato = dato,
                            tid = tid,
                            medlemmer = hvem,
                            ugentlig = ugentlig,
                            note = note.trim(),
                        ),
                    )
                    onLuk()
                },
            ) { Text("Gem") }
        },
        dismissButton = { TextButton(onClick = onLuk) { Text("Annuller") } },
    )

    if (vaelgDato) DatoVaelgerDialog(dato, onValgt = { dato = it }, onLuk = { vaelgDato = false })
    if (vaelgTid) KlokkeVaelgerDialog(tid, onValgt = { tid = it }, onLuk = { vaelgTid = false })
    if (bekraeftSlet) {
        BekraeftDialog(
            "Slet \"${start.titel}\"?",
            if (start.ugentlig) "Aftalen forsvinder fra alle uger." else "Aftalen forsvinder fra kalenderen.",
            "Slet",
            onJa = { onSlet(); onLuk() },
            onLuk = { bekraeftSlet = false },
        )
    }
}
