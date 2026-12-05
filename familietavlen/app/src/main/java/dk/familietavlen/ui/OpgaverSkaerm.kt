@file:OptIn(ExperimentalLayoutApi::class)

package dk.familietavlen.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dk.familietavlen.Handlinger
import dk.familietavlen.logik.nyId
import dk.familietavlen.model.FamilieData
import dk.familietavlen.model.Medlem
import dk.familietavlen.model.Opgave
import java.time.LocalDate

/** En engangsopgave er klaret, når alle, den er til, har lavet den. */
private fun FamilieData.erKlaret(o: Opgave): Boolean {
    if (o.ugedage.isNotEmpty()) return false
    val gjort = udfoersler.filter { it.opgaveId == o.id }
    return if (o.ansvarlige.isEmpty()) gjort.isNotEmpty() else o.ansvarlige.all { id -> gjort.any { it.medlemId == id } }
}

@Composable
fun OpgaverSkaerm(data: FamilieData, idag: LocalDate, h: Handlinger) {
    // null = ingen dialog. En opgave med tom titel betyder "ny opgave".
    var redigerer by remember { mutableStateOf<Opgave?>(null) }
    var erNy by remember { mutableStateOf(false) }

    val faste = data.opgaver.filter { it.ugedage.isNotEmpty() }
    val engangs = data.opgaver.filter { it.ugedage.isEmpty() && !data.erKlaret(it) }
        .sortedBy { it.frist ?: LocalDate.MAX }
    val klarede = data.opgaver.filter { data.erKlaret(it) }

    Box(Modifier.fillMaxSize()) {
        if (data.opgaver.isEmpty()) {
            TomTilstand(
                "🧹",
                "Ingen opgaver endnu",
                "Tryk på \"Ny opgave\" for at lave den første. Det kan være at rede seng, dække bord eller gå tur med hunden.",
            )
        }
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (faste.isNotEmpty()) {
                item { Afsnit("Faste opgaver", undertekst = "Kommer igen på de samme ugedage") }
                items(faste, key = { it.id }) { o ->
                    OpgaveKort(data, o, ugedageTekst(o.ugedage)) { redigerer = o; erNy = false }
                }
            }
            if (engangs.isNotEmpty()) {
                item { Afsnit("Engangsopgaver", undertekst = "Forsvinder, når de er klaret") }
                items(engangs, key = { it.id }) { o ->
                    val frist = o.frist
                    val tekst = when {
                        frist == null -> "Når der er tid"
                        frist < idag -> "Skulle have været klaret ${kortDatoTekst(frist)}"
                        else -> "Senest ${datoTekst(frist, idag).lowercase()}"
                    }
                    OpgaveKort(data, o, tekst, advarsel = frist != null && frist < idag) { redigerer = o; erNy = false }
                }
            }
            if (klarede.isNotEmpty()) {
                item {
                    Afsnit("Klaret") {
                        TextButton(onClick = { h.rydKlarede(klarede.map { it.id }) }) { Text("Ryd") }
                    }
                }
                items(klarede, key = { it.id }) { o ->
                    OpgaveKort(data, o, "✓ Klaret") { redigerer = o; erNy = false }
                }
            }
        }

        ExtendedFloatingActionButton(
            onClick = {
                redigerer = Opgave(nyId(), "", ugedage = (1..7).toSet())
                erNy = true
            },
            icon = { Icon(Icons.Filled.Add, contentDescription = null) },
            text = { Text("Ny opgave") },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
        )
    }

    redigerer?.let { o ->
        OpgaveDialog(
            start = o,
            erNy = erNy,
            medlemmer = data.medlemmer,
            idag = idag,
            onGem = { h.gemOpgave(it) },
            onSlet = { h.sletOpgave(o.id) },
            onLuk = { redigerer = null },
        )
    }
}

@Composable
private fun OpgaveKort(data: FamilieData, o: Opgave, hvornaar: String, advarsel: Boolean = false, onClick: () -> Unit) {
    val hvem = o.ansvarlige.mapNotNull { data.medlem(it) }
    Tavlekort(onClick = onClick) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    o.titel,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    hvornaar + " · " + (if (hvem.isEmpty()) "Hvem som helst" else navneTekst(hvem.map { it.navn })),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (advarsel) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            if (hvem.isNotEmpty()) AvatarRaekke(hvem) else MedlemAvatar(null, stoerrelse = 28.dp)
            if (o.point > 0) {
                Spacer(Modifier.width(8.dp))
                PointMaerke(o.point)
            }
        }
    }
}

private val pointValg = listOf(0, 1, 2, 5, 10, 20)

@Composable
private fun OpgaveDialog(
    start: Opgave,
    erNy: Boolean,
    medlemmer: List<Medlem>,
    idag: LocalDate,
    onGem: (Opgave) -> Unit,
    onSlet: () -> Unit,
    onLuk: () -> Unit,
) {
    var titel by remember { mutableStateOf(start.titel) }
    var ansvarlige by remember { mutableStateOf(start.ansvarlige) }
    var point by remember { mutableStateOf(start.point) }
    var fast by remember { mutableStateOf(start.ugedage.isNotEmpty()) }
    var ugedage by remember { mutableStateOf(start.ugedage.ifEmpty { (1..7).toSet() }) }
    var frist by remember { mutableStateOf(start.frist) }
    var vaelgDato by remember { mutableStateOf(false) }
    var bekraeftSlet by remember { mutableStateOf(false) }

    val kanGemmes = titel.isNotBlank() && (!fast || ugedage.isNotEmpty())

    AlertDialog(
        onDismissRequest = onLuk,
        title = { Text(if (erNy) "Ny opgave" else "Redigér opgave") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = titel,
                    onValueChange = { titel = it },
                    label = { Text("Hvad skal gøres?") },
                    placeholder = { Text("Fx Dæk bord") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth(),
                )

                Felttitel("Hvem?")
                MedlemsVaelger(medlemmer, ansvarlige) { id ->
                    ansvarlige = if (id in ansvarlige) ansvarlige - id else ansvarlige + id
                }
                Text(
                    if (ansvarlige.isEmpty()) "Ingen valgt: hvem som helst kan tage den."
                    else if (ansvarlige.size > 1) "Hver af dem skal gøre det."
                    else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Felttitel("Point")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (p in pointValg) {
                        FilterChip(
                            selected = point == p,
                            onClick = { point = p },
                            label = { Text(if (p == 0) "Ingen" else "⭐ $p") },
                        )
                    }
                }

                Felttitel("Hvor tit?")
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = fast,
                        onClick = { fast = true },
                        shape = SegmentedButtonDefaults.itemShape(0, 2),
                    ) { Text("Fast") }
                    SegmentedButton(
                        selected = !fast,
                        onClick = { fast = false },
                        shape = SegmentedButtonDefaults.itemShape(1, 2),
                    ) { Text("Én gang") }
                }
                Spacer(Modifier.padding(top = 8.dp))
                if (fast) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (dag in 1..7) {
                            FilterChip(
                                selected = dag in ugedage,
                                onClick = { ugedage = if (dag in ugedage) ugedage - dag else ugedage + dag },
                                label = { Text(ugedagForkortelser[dag - 1]) },
                            )
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AssistChip(onClick = { ugedage = (1..7).toSet() }, label = { Text("Hver dag") })
                        AssistChip(onClick = { ugedage = (1..5).toSet() }, label = { Text("Hverdage") })
                        AssistChip(onClick = { ugedage = setOf(6, 7) }, label = { Text("Weekend") })
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Frist:", Modifier.padding(end = 4.dp))
                        TextButton(onClick = { vaelgDato = true }) {
                            Text(frist?.let { datoTekst(it, idag) } ?: "Ingen frist")
                        }
                        if (frist != null) {
                            TextButton(onClick = { frist = null }) { Text("Fjern") }
                        }
                    }
                }

                if (!erNy) {
                    Spacer(Modifier.padding(top = 8.dp))
                    SletKnap("Slet opgaven") { bekraeftSlet = true }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = kanGemmes,
                onClick = {
                    onGem(
                        start.copy(
                            titel = titel.trim(),
                            ansvarlige = ansvarlige.filter { id -> medlemmer.any { it.id == id } },
                            point = point,
                            ugedage = if (fast) ugedage else emptySet(),
                            frist = if (fast) null else frist,
                        ),
                    )
                    onLuk()
                },
            ) { Text("Gem") }
        },
        dismissButton = { TextButton(onClick = onLuk) { Text("Annuller") } },
    )

    if (vaelgDato) {
        DatoVaelgerDialog(frist ?: idag, onValgt = { frist = it }, onLuk = { vaelgDato = false })
    }
    if (bekraeftSlet) {
        BekraeftDialog(
            "Slet \"${start.titel}\"?",
            "Opgaven forsvinder, men de point, der allerede er givet for den, bliver.",
            "Slet",
            onJa = { onSlet(); onLuk() },
            onLuk = { bekraeftSlet = false },
        )
    }
}
