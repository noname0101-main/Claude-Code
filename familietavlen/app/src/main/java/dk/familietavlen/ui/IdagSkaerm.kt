package dk.familietavlen.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dk.familietavlen.Handlinger
import dk.familietavlen.logik.Dagsopgave
import dk.familietavlen.logik.begivenhederPaa
import dk.familietavlen.logik.dagensOpgaver
import dk.familietavlen.logik.pointIUgen
import dk.familietavlen.logik.saldo
import dk.familietavlen.model.Begivenhed
import dk.familietavlen.model.FamilieData
import dk.familietavlen.model.Medlem
import dk.familietavlen.model.Opgave
import dk.familietavlen.ui.tema.Farver
import java.time.LocalDate
import java.time.LocalTime

@Composable
fun IdagSkaerm(data: FamilieData, idag: LocalDate, h: Handlinger, gaaTil: (Fane) -> Unit) {
    // Opgaven, hvor vi spørger "hvem gjorde det?"
    var hvemGjordeDet by remember { mutableStateOf<Opgave?>(null) }

    val opgaver = data.dagensOpgaver(idag)
    val aftaler = data.begivenhederPaa(idag)

    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Column {
                Text(
                    hilsen(LocalTime.now()),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    langDato(idag).storForbogstav(),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        if (data.medlemmer.isEmpty()) {
            item { Velkomst(gaaTil, h) }
            return@LazyColumn
        }

        item { AftalerIDag(data, aftaler, onClick = { gaaTil(Fane.KALENDER) }) }

        val klaret = opgaver.count { it.erFaerdig }
        item {
            Afsnit(
                "Dagens opgaver",
                undertekst = when {
                    opgaver.isEmpty() -> "Ingen opgaver i dag"
                    klaret == opgaver.size -> "Alle $klaret er klaret 🎉"
                    else -> "$klaret af ${opgaver.size} er klaret"
                },
            )
        }
        if (opgaver.isEmpty()) {
            item {
                Tavlekort(onClick = { gaaTil(Fane.OPGAVER) }) {
                    Text(
                        "Der er ingen opgaver i dag. Tryk her for at lave nogle.",
                        Modifier.padding(16.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // Ét kort pr. person, der har opgaver i dag, og til sidst "hvem som helst".
        for (m in data.medlemmer) {
            val mine = opgaver.filter { it.medlemId == m.id }
            if (mine.isNotEmpty()) {
                item(key = "person-${m.id}") { PersonKort(data, m, mine, h) }
            }
        }
        val faelles = opgaver.filter { it.medlemId == null }
        if (faelles.isNotEmpty()) {
            item(key = "faelles") {
                FaellesKort(data, faelles, onTag = { hvemGjordeDet = it }, h)
            }
        }

        item { IndkoebKort(data, onClick = { gaaTil(Fane.INDKOEB) }) }

        val boern = data.medlemmer.filter { it.erBarn }
        if (boern.isNotEmpty()) {
            item { UgensPoint(data, boern, idag) }
        }
    }

    hvemGjordeDet?.let { opgave ->
        AlertDialog(
            onDismissRequest = { hvemGjordeDet = null },
            title = { Text("Hvem gjorde det?") },
            text = {
                Column {
                    Text(opgave.titel, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    for (m in data.medlemmer) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    h.markerUdfoert(opgave, m.id)
                                    hvemGjordeDet = null
                                }
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MedlemAvatar(m, stoerrelse = 36.dp)
                            Spacer(Modifier.width(12.dp))
                            Text(m.navn, style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { hvemGjordeDet = null }) { Text("Annuller") } },
        )
    }
}

@Composable
private fun Velkomst(gaaTil: (Fane) -> Unit, h: Handlinger) {
    Tavlekort {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("🏡", style = MaterialTheme.typography.displaySmall)
            Text(
                "Velkommen til Familietavlen",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            Text(
                "Her samler I familiens opgaver, indkøbsliste og aftaler ét sted. " +
                    "Børnene får point for deres opgaver og kan bruge dem på belønninger, I selv bestemmer.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Button(onClick = { gaaTil(Fane.FAMILIE) }, Modifier.fillMaxWidth()) {
                Text("Skriv familien ind")
            }
            OutlinedButton(onClick = { h.indlaesEksempler() }, Modifier.fillMaxWidth()) {
                Text("Se det med en eksempelfamilie")
            }
        }
    }
}

@Composable
private fun AftalerIDag(data: FamilieData, aftaler: List<Begivenhed>, onClick: () -> Unit) {
    Tavlekort(onClick = onClick) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("📅  Aftaler i dag", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (aftaler.isEmpty()) {
                Text("Ingen aftaler i dag.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            for (b in aftaler) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        b.tid?.let { klokkenTekst(it) } ?: "Hele dagen",
                        Modifier.width(80.dp),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        b.titel,
                        Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    AvatarRaekke(b.medlemmer.mapNotNull { data.medlem(it) }, stoerrelse = 24.dp)
                }
            }
        }
    }
}

@Composable
private fun PersonKort(data: FamilieData, m: Medlem, opgaver: List<Dagsopgave>, h: Handlinger) {
    Tavlekort {
        Row(
            Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MedlemAvatar(m, stoerrelse = 36.dp)
            Spacer(Modifier.width(12.dp))
            Text(m.navn, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (m.erBarn || data.saldo(m.id) > 0) PointMaerke(data.saldo(m.id), fremhaevet = true)
        }
        for (d in opgaver) {
            OpgaveLinje(
                titel = d.opgave.titel,
                point = d.opgave.point,
                faerdig = d.erFaerdig,
                onSkift = {
                    if (d.erFaerdig) h.fortrydUdfoert(d.opgave, m.id) else h.markerUdfoert(d.opgave, m.id)
                },
            )
        }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun FaellesKort(data: FamilieData, opgaver: List<Dagsopgave>, onTag: (Opgave) -> Unit, h: Handlinger) {
    Tavlekort {
        Row(
            Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MedlemAvatar(null, stoerrelse = 36.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Hvem som helst", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    "Den, der gør det, får pointene",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        for (d in opgaver) {
            val hvem = d.udfoersel?.let { data.medlem(it.medlemId) }
            OpgaveLinje(
                titel = d.opgave.titel,
                point = d.opgave.point,
                faerdig = d.erFaerdig,
                gjortAf = hvem,
                onSkift = { if (d.erFaerdig) h.fortrydUdfoert(d.opgave, null) else onTag(d.opgave) },
            )
        }
        Spacer(Modifier.height(6.dp))
    }
}

@Composable
private fun OpgaveLinje(titel: String, point: Int, faerdig: Boolean, onSkift: () -> Unit, gjortAf: Medlem? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onSkift)
            .padding(start = 4.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = faerdig, onCheckedChange = { onSkift() })
        Text(
            titel,
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            textDecoration = if (faerdig) TextDecoration.LineThrough else null,
            color = if (faerdig) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        )
        if (gjortAf != null) {
            MedlemAvatar(gjortAf, stoerrelse = 24.dp)
            Spacer(Modifier.width(8.dp))
        }
        if (point > 0) PointMaerke(point)
    }
}

@Composable
private fun IndkoebKort(data: FamilieData, onClick: () -> Unit) {
    val mangler = data.varer.filterNot { it.koebt }
    Tavlekort(onClick = onClick) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("🛒  Indkøbslisten", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                when (mangler.size) {
                    0 -> "Listen er tom."
                    1 -> "1 ting mangler: ${mangler[0].navn}"
                    else -> "${mangler.size} ting mangler: " + mangler.take(4).joinToString(", ") { it.navn } +
                        if (mangler.size > 4) " …" else ""
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun UgensPoint(data: FamilieData, boern: List<Medlem>, idag: LocalDate) {
    val point = boern.associateWith { data.pointIUgen(it.id, idag) }
    val hoejest = (point.values.maxOrNull() ?: 0).coerceAtLeast(1)
    Tavlekort {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("⭐  Ugens point", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            for (barn in boern.sortedByDescending { point[it] }) {
                val p = point[barn] ?: 0
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MedlemAvatar(barn, stoerrelse = 32.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(barn.navn, style = MaterialTheme.typography.bodyLarge)
                        LinearProgressIndicator(
                            progress = { p.toFloat() / hoejest },
                            modifier = Modifier.fillMaxWidth().height(8.dp).padding(top = 4.dp),
                            color = Farver.medlem(barn.farve),
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            drawStopIndicator = {},
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Text("$p", Modifier.width(36.dp), fontWeight = FontWeight.Bold, textAlign = TextAlign.End)
                }
            }
        }
    }
}
