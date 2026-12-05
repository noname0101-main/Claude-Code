@file:OptIn(ExperimentalLayoutApi::class)

package dk.familietavlen.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.familietavlen.Handlinger
import dk.familietavlen.logik.kanIndloese
import dk.familietavlen.logik.nyId
import dk.familietavlen.logik.pointhistorik
import dk.familietavlen.logik.saldo
import dk.familietavlen.model.Beloenning
import dk.familietavlen.model.FamilieData
import dk.familietavlen.model.Medlem
import dk.familietavlen.ui.tema.Farver
import java.time.LocalDate

private val medlemsEmojis = listOf(
    "👩", "👨", "🧑", "👧", "👦", "🧒", "👶", "👵", "👴", "👱‍♀️", "👱", "🧔",
    "👩‍🦰", "👨‍🦰", "👩‍🦱", "👨‍🦱", "🐶", "🐱", "🐰", "🐹", "🦄", "🦊", "🐻", "⭐",
)
private val beloenningsEmojis = listOf("🍦", "📱", "🎮", "🌙", "🍕", "🎬", "🍫", "🎁", "⚽", "🛝", "📚", "💰", "🧁", "🏊", "🎨", "🚲")

@Composable
fun FamilieSkaerm(data: FamilieData, idag: LocalDate, h: Handlinger) {
    var redigererMedlem by remember { mutableStateOf<Medlem?>(null) }
    var nytMedlem by remember { mutableStateOf(false) }
    var redigererBeloenning by remember { mutableStateOf<Beloenning?>(null) }
    var nyBeloenning by remember { mutableStateOf(false) }
    var indloeser by remember { mutableStateOf<Medlem?>(null) }
    var historik by remember { mutableStateOf<Medlem?>(null) }
    var bekraeftForfra by remember { mutableStateOf(false) }

    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { Afsnit("Familien", undertekst = "Tryk på en person for at rette navn, figur og farve") }
        items(data.medlemmer, key = { it.id }) { m ->
            MedlemsKort(
                data = data,
                m = m,
                onRediger = { redigererMedlem = m; nytMedlem = false },
                onIndloes = { indloeser = m },
                onHistorik = { historik = m },
            )
        }
        item {
            OutlinedButton(
                onClick = {
                    redigererMedlem = Medlem(nyId(), "", medlemsEmojis[3], farve = data.medlemmer.size, erBarn = true)
                    nytMedlem = true
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Tilføj familiemedlem")
            }
        }
        if (data.medlemmer.isEmpty()) {
            item {
                TextButton(onClick = { h.indlaesEksempler() }, Modifier.fillMaxWidth()) {
                    Text("Eller prøv appen med en eksempelfamilie")
                }
            }
        }

        item {
            Afsnit("Belønninger", Modifier.padding(top = 16.dp), undertekst = "Det kan pointene bruges på")
        }
        if (data.beloenninger.isEmpty()) {
            item {
                Text(
                    "Ingen belønninger endnu. Det kan fx være en is, ekstra skærmtid eller at vælge aftensmad.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        items(data.beloenninger.sortedBy { it.pris }, key = { "b-${it.id}" }) { b ->
            Tavlekort(onClick = { redigererBeloenning = b; nyBeloenning = false }) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(b.emoji, fontSize = 24.sp)
                    Spacer(Modifier.width(12.dp))
                    Text(b.titel, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    PointMaerke(b.pris, fremhaevet = true)
                }
            }
        }
        item {
            OutlinedButton(
                onClick = {
                    redigererBeloenning = Beloenning(nyId(), "", beloenningsEmojis[0], 20)
                    nyBeloenning = true
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Ny belønning")
            }
        }

        item {
            Column(Modifier.fillMaxWidth().padding(top = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "Alt bliver gemt her på telefonen.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (data != FamilieData()) {
                    SletKnap("Slet alt og start forfra") { bekraeftForfra = true }
                }
            }
        }
    }

    redigererMedlem?.let { m ->
        MedlemDialog(
            start = m,
            erNy = nytMedlem,
            onGem = { h.gemMedlem(it) },
            onSlet = { h.sletMedlem(m.id) },
            onLuk = { redigererMedlem = null },
        )
    }
    redigererBeloenning?.let { b ->
        BeloenningDialog(
            start = b,
            erNy = nyBeloenning,
            onGem = { h.gemBeloenning(it) },
            onSlet = { h.sletBeloenning(b.id) },
            onLuk = { redigererBeloenning = null },
        )
    }
    indloeser?.let { m ->
        IndloesDialog(data, m, onIndloes = { h.indloes(m.id, it) }, onLuk = { indloeser = null })
    }
    historik?.let { m ->
        HistorikDialog(data, m, idag, onLuk = { historik = null })
    }
    if (bekraeftForfra) {
        BekraeftDialog(
            "Slet alt?",
            "Familien, opgaverne, pointene, indkøbslisten og kalenderen bliver slettet. Det kan ikke fortrydes.",
            "Slet alt",
            onJa = { h.startForfra() },
            onLuk = { bekraeftForfra = false },
        )
    }
}

@Composable
private fun MedlemsKort(
    data: FamilieData,
    m: Medlem,
    onRediger: () -> Unit,
    onIndloes: () -> Unit,
    onHistorik: () -> Unit,
) {
    val saldo = data.saldo(m.id)
    val visPoint = m.erBarn || saldo != 0
    Tavlekort(onClick = onRediger) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            MedlemAvatar(m, stoerrelse = 52.dp)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(m.navn, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    if (m.erBarn) "Barn" else "Voksen",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (visPoint) PointMaerke(saldo, fremhaevet = true)
        }
        if (visPoint) {
            Row(
                Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(onClick = onIndloes, enabled = data.beloenninger.isNotEmpty() && saldo > 0) {
                    Text("Brug point")
                }
                TextButton(onClick = onHistorik) { Text("Historik") }
            }
        }
    }
}

@Composable
private fun MedlemDialog(
    start: Medlem,
    erNy: Boolean,
    onGem: (Medlem) -> Unit,
    onSlet: () -> Unit,
    onLuk: () -> Unit,
) {
    var navn by remember { mutableStateOf(start.navn) }
    var emoji by remember { mutableStateOf(start.emoji) }
    var farve by remember { mutableStateOf(start.farve.mod(Farver.medlemsfarver.size)) }
    var erBarn by remember { mutableStateOf(start.erBarn) }
    var bekraeftSlet by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onLuk,
        title = { Text(if (erNy) "Nyt familiemedlem" else "Redigér ${start.navn}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MedlemAvatar(start.copy(emoji = emoji, farve = farve), stoerrelse = 56.dp)
                    Spacer(Modifier.width(12.dp))
                    OutlinedTextField(
                        value = navn,
                        onValueChange = { navn = it },
                        label = { Text("Navn") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                        modifier = Modifier.weight(1f),
                    )
                }

                Felttitel("Barn eller voksen?")
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = erBarn,
                        onClick = { erBarn = true },
                        shape = SegmentedButtonDefaults.itemShape(0, 2),
                    ) { Text("Barn") }
                    SegmentedButton(
                        selected = !erBarn,
                        onClick = { erBarn = false },
                        shape = SegmentedButtonDefaults.itemShape(1, 2),
                    ) { Text("Voksen") }
                }
                Text(
                    if (erBarn) "Børn samler point og er med på ugens pointtavle." else "Voksne kan også få opgaver, men er ikke med på pointtavlen.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )

                Felttitel("Figur")
                EmojiVaelger(medlemsEmojis, emoji) { emoji = it }

                Felttitel("Farve")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Farver.medlemsfarver.forEachIndexed { i, f ->
                        FarvePrik(f, valgt = i == farve) { farve = i }
                    }
                }

                if (!erNy) {
                    Spacer(Modifier.height(8.dp))
                    SletKnap("Fjern ${start.navn} fra familien") { bekraeftSlet = true }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = navn.isNotBlank(),
                onClick = {
                    onGem(start.copy(navn = navn.trim(), emoji = emoji, farve = farve, erBarn = erBarn))
                    onLuk()
                },
            ) { Text("Gem") }
        },
        dismissButton = { TextButton(onClick = onLuk) { Text("Annuller") } },
    )

    if (bekraeftSlet) {
        BekraeftDialog(
            "Fjern ${start.navn}?",
            "${ejefald(start.navn)} point og de opgaver, der kun var ${ejefald(start.navn)}, bliver også slettet.",
            "Fjern",
            onJa = { onSlet(); onLuk() },
            onLuk = { bekraeftSlet = false },
        )
    }
}

@Composable
private fun EmojiVaelger(emojis: List<String>, valgt: String, onValg: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (e in emojis) {
            val erValgt = e == valgt
            Box(
                Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (erValgt) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                    .then(
                        if (erValgt) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(12.dp))
                        else Modifier,
                    )
                    .clickable { onValg(e) },
                contentAlignment = Alignment.Center,
            ) {
                Text(e, fontSize = 24.sp)
            }
        }
    }
}

@Composable
private fun BeloenningDialog(
    start: Beloenning,
    erNy: Boolean,
    onGem: (Beloenning) -> Unit,
    onSlet: () -> Unit,
    onLuk: () -> Unit,
) {
    var titel by remember { mutableStateOf(start.titel) }
    var emoji by remember { mutableStateOf(start.emoji) }
    var pris by remember { mutableStateOf(start.pris.toString()) }
    var bekraeftSlet by remember { mutableStateOf(false) }
    val prisTal = pris.toIntOrNull()?.takeIf { it > 0 }

    AlertDialog(
        onDismissRequest = onLuk,
        title = { Text(if (erNy) "Ny belønning" else "Redigér belønning") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = titel,
                    onValueChange = { titel = it },
                    label = { Text("Belønning") },
                    placeholder = { Text("Fx Vælge aftensmad") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = pris,
                    onValueChange = { ny -> pris = ny.filter { it.isDigit() }.take(5) },
                    label = { Text("Pris i point") },
                    singleLine = true,
                    isError = prisTal == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                Felttitel("Figur")
                EmojiVaelger(beloenningsEmojis, emoji) { emoji = it }
                if (!erNy) {
                    Spacer(Modifier.height(8.dp))
                    SletKnap("Slet belønningen") { bekraeftSlet = true }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = titel.isNotBlank() && prisTal != null,
                onClick = {
                    onGem(start.copy(titel = titel.trim(), emoji = emoji, pris = prisTal ?: start.pris))
                    onLuk()
                },
            ) { Text("Gem") }
        },
        dismissButton = { TextButton(onClick = onLuk) { Text("Annuller") } },
    )

    if (bekraeftSlet) {
        BekraeftDialog(
            "Slet \"${start.titel}\"?",
            "Point, der allerede er brugt på den, kommer ikke tilbage.",
            "Slet",
            onJa = { onSlet(); onLuk() },
            onLuk = { bekraeftSlet = false },
        )
    }
}

@Composable
private fun IndloesDialog(data: FamilieData, m: Medlem, onIndloes: (Beloenning) -> Unit, onLuk: () -> Unit) {
    var valgt by remember { mutableStateOf<Beloenning?>(null) }
    val saldo = data.saldo(m.id)

    AlertDialog(
        onDismissRequest = onLuk,
        title = { Text("${m.navn} har ⭐ $saldo") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Hvad skal pointene bruges på?", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                for (b in data.beloenninger.sortedBy { it.pris }) {
                    val kan = data.kanIndloese(m.id, b)
                    val erValgt = valgt?.id == b.id
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (erValgt) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
                            .clickable(enabled = kan) { valgt = b }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(b.emoji, fontSize = 22.sp)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            b.titel,
                            Modifier.weight(1f),
                            color = if (kan) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
                        )
                        Text(
                            if (kan) "⭐ ${b.pris}" else "mangler ${b.pris - saldo}",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (kan) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.outline,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = valgt != null,
                onClick = {
                    valgt?.let(onIndloes)
                    onLuk()
                },
            ) { Text(valgt?.let { "Brug ${it.pris} point" } ?: "Vælg en belønning") }
        },
        dismissButton = { TextButton(onClick = onLuk) { Text("Annuller") } },
    )
}

@Composable
private fun HistorikDialog(data: FamilieData, m: Medlem, idag: LocalDate, onLuk: () -> Unit) {
    val linjer = data.pointhistorik(m.id).take(50)
    AlertDialog(
        onDismissRequest = onLuk,
        title = { Text("${ejefald(m.navn)} point") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (linjer.isEmpty()) {
                    Text("Ingen point endnu.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                for (l in linjer) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(l.tekst, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                datoTekst(l.dato, idag),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            if (l.point > 0) "+${l.point}" else "${l.point}",
                            fontWeight = FontWeight.Bold,
                            color = if (l.point > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.tertiary,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onLuk) { Text("Luk") } },
    )
}
