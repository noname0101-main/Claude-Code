package dk.familietavlen.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import dk.familietavlen.Handlinger
import dk.familietavlen.logik.vareforslag
import dk.familietavlen.model.FamilieData
import dk.familietavlen.model.Vare

@Composable
fun IndkoebSkaerm(data: FamilieData, h: Handlinger) {
    var ny by rememberSaveable { mutableStateOf("") }
    val tilfoej = {
        h.tilfoejVare(ny)
        ny = ""
    }

    val mangler = data.varer.filterNot { it.koebt }
    val koebt = data.varer.filter { it.koebt }
    val forslag = data.vareforslag()

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = ny,
                onValueChange = { ny = it },
                placeholder = { Text("Hvad mangler I?") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Done,
                ),
                // Tastaturet bliver oppe, så man kan skrive flere ting i træk.
                keyboardActions = KeyboardActions(onDone = { tilfoej() }),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            FilledIconButton(onClick = tilfoej, enabled = ny.isNotBlank()) {
                Icon(Icons.Filled.Add, contentDescription = "Tilføj")
            }
        }

        if (forslag.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(forslag) { navn ->
                    SuggestionChip(onClick = { h.tilfoejVare(navn) }, label = { Text("+ $navn") })
                }
            }
        }

        if (data.varer.isEmpty()) {
            TomTilstand("🛒", "Listen er tom", "Skriv det, I mangler, i feltet ovenfor. Alle i familien kan se listen på denne telefon.")
        }

        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            items(mangler, key = { it.id }) { v -> VareLinje(v, h) }
            if (koebt.isNotEmpty()) {
                item {
                    Column {
                        HorizontalDivider(Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
                        Afsnit(
                            "I kurven (${koebt.size})",
                            Modifier.padding(horizontal = 16.dp),
                        ) {
                            TextButton(onClick = { h.rydKoebte() }) { Text("Ryd") }
                        }
                    }
                }
                items(koebt, key = { it.id }) { v -> VareLinje(v, h) }
            }
        }
    }
}

@Composable
private fun VareLinje(v: Vare, h: Handlinger) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { h.skiftVare(v.id) }
            .padding(start = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = v.koebt, onCheckedChange = { h.skiftVare(v.id) })
        Text(
            v.navn,
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            textDecoration = if (v.koebt) TextDecoration.LineThrough else null,
            color = if (v.koebt) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        )
        IconButton(onClick = { h.sletVare(v.id) }) {
            Icon(
                Icons.Filled.Close,
                contentDescription = "Fjern ${v.navn}",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
