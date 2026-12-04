@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package dk.familietavlen.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.familietavlen.model.Medlem
import dk.familietavlen.ui.tema.Farver
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

// ---------- Tekst ----------

val dansk: Locale = Locale.forLanguageTag("da-DK")
private val ugedagOgDato = DateTimeFormatter.ofPattern("EEEE d. MMMM", dansk)
private val ugedagOgDatoMedAar = DateTimeFormatter.ofPattern("EEEE d. MMMM yyyy", dansk)
private val kortDato = DateTimeFormatter.ofPattern("d. MMM", dansk)

/** "I dag", "I morgen", "I går" eller "Fredag 11. december". */
fun datoTekst(dag: LocalDate, idag: LocalDate): String = when (dag) {
    idag -> "I dag"
    idag.plusDays(1) -> "I morgen"
    idag.minusDays(1) -> "I går"
    else -> (if (dag.year == idag.year) ugedagOgDato else ugedagOgDatoMedAar).format(dag).storForbogstav()
}

/** "fredag 4. december" */
fun langDato(dag: LocalDate): String = ugedagOgDato.format(dag)

/** "11. dec." */
fun kortDatoTekst(dag: LocalDate): String = kortDato.format(dag)

/** "16.30" (sådan skriver man klokken på dansk). */
fun klokkenTekst(tid: LocalTime): String = String.format(Locale.ROOT, "%02d.%02d", tid.hour, tid.minute)

private val ugedagsnavne = listOf("mandag", "tirsdag", "onsdag", "torsdag", "fredag", "lørdag", "søndag")
val ugedagForkortelser = listOf("Man", "Tir", "Ons", "Tor", "Fre", "Lør", "Søn")

fun ugedagNavn(ugedag: Int): String = ugedagsnavne[ugedag - 1]

/** "Hver dag", "Hverdage", "Weekend" eller fx "Man, ons og fre". */
fun ugedageTekst(ugedage: Set<Int>): String = when (ugedage) {
    (1..7).toSet() -> "Hver dag"
    (1..5).toSet() -> "Hverdage"
    setOf(6, 7) -> "Weekend"
    else -> {
        val navne = ugedage.sorted().map { ugedagForkortelser[it - 1].lowercase() }
        val tekst = if (navne.size == 1) "Hver ${ugedagNavn(ugedage.first())}"
        else navne.dropLast(1).joinToString(", ") + " og " + navne.last()
        tekst.storForbogstav()
    }
}

fun String.storForbogstav(): String = replaceFirstChar { it.titlecase(dansk) }

/** "Emma", "Emma og Oskar", "Mor, Far og Emma" */
fun navneTekst(navne: List<String>): String = when (navne.size) {
    0 -> ""
    1 -> navne[0]
    else -> navne.dropLast(1).joinToString(", ") + " og " + navne.last()
}

/** Genitiv: "Emmas", "Mors", "Hans'" */
fun ejefald(navn: String): String = if (navn.lowercase().endsWith("s") || navn.lowercase().endsWith("x") ||
    navn.lowercase().endsWith("z")) "$navn'" else "${navn}s"

fun hilsen(tid: LocalTime): String = when (tid.hour) {
    in 5..9 -> "Godmorgen"
    in 10..11 -> "God formiddag"
    in 12..17 -> "God eftermiddag"
    in 18..23 -> "Godaften"
    else -> "Godnat"
}

// ---------- Små byggeklodser ----------

/** Et rundt mærke med medlemmets farve og emoji. Uden medlem vises "hvem som helst". */
@Composable
fun MedlemAvatar(medlem: Medlem?, modifier: Modifier = Modifier, stoerrelse: Dp = 40.dp) {
    val baggrund = medlem?.let { Farver.medlem(it.farve) } ?: MaterialTheme.colorScheme.surfaceVariant
    Box(
        modifier
            .size(stoerrelse)
            .clip(CircleShape)
            .background(baggrund),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            medlem?.emoji ?: "🙋",
            fontSize = (stoerrelse.value * 0.5f).sp,
            textAlign = TextAlign.Center,
        )
    }
}

/** Flere små avatarer, der overlapper lidt. */
@Composable
fun AvatarRaekke(medlemmer: List<Medlem>, stoerrelse: Dp = 28.dp) {
    Row(horizontalArrangement = Arrangement.spacedBy((-8).dp)) {
        for (m in medlemmer) MedlemAvatar(m, stoerrelse = stoerrelse)
    }
}

/** "⭐ 5" */
@Composable
fun PointMaerke(point: Int, modifier: Modifier = Modifier, fremhaevet: Boolean = false) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = if (fremhaevet) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (fremhaevet) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Text(
            "⭐ $point",
            Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
fun Afsnit(titel: String, modifier: Modifier = Modifier, undertekst: String? = null, hoejre: @Composable () -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(titel, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (undertekst != null) {
                Text(undertekst, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        hoejre()
    }
}

/** Et hvidt kort på den cremefarvede baggrund. */
@Composable
fun Tavlekort(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, indhold: @Composable ColumnScope.() -> Unit) {
    val farver = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest)
    val kant = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    if (onClick != null) {
        Card(onClick = onClick, modifier = modifier.fillMaxWidth(), colors = farver, border = kant, content = indhold)
    } else {
        Card(modifier = modifier.fillMaxWidth(), colors = farver, border = kant, content = indhold)
    }
}

@Composable
fun TomTilstand(emoji: String, titel: String, tekst: String, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(emoji, fontSize = 48.sp)
        Text(titel, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Text(
            tekst,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** Vælg et eller flere familiemedlemmer. */
@Composable
fun MedlemsVaelger(medlemmer: List<Medlem>, valgte: List<String>, onSkift: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (m in medlemmer) {
            FilterChip(
                selected = m.id in valgte,
                onClick = { onSkift(m.id) },
                label = { Text(m.navn) },
                leadingIcon = { MedlemAvatar(m, stoerrelse = 24.dp) },
            )
        }
    }
}

@Composable
fun Felttitel(tekst: String) {
    Text(
        tekst,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
    )
}

@Composable
fun SletKnap(tekst: String, onClick: () -> Unit) {
    TextButton(onClick = onClick) {
        Text(tekst, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
fun BekraeftDialog(
    titel: String,
    tekst: String,
    knap: String,
    onJa: () -> Unit,
    onLuk: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onLuk,
        title = { Text(titel) },
        text = { Text(tekst) },
        confirmButton = {
            TextButton(onClick = { onJa(); onLuk() }) { Text(knap, color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = onLuk) { Text("Annuller") } },
    )
}

// ---------- Dato og klokkeslæt ----------

private fun LocalDate.tilMillis(): Long = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
private fun Long.tilDato(): LocalDate = Instant.ofEpochMilli(this).atZone(ZoneOffset.UTC).toLocalDate()

@Composable
fun DatoVaelgerDialog(start: LocalDate, onValgt: (LocalDate) -> Unit, onLuk: () -> Unit) {
    val state = rememberDatePickerState(initialSelectedDateMillis = start.tilMillis())
    DatePickerDialog(
        onDismissRequest = onLuk,
        confirmButton = {
            TextButton(onClick = {
                state.selectedDateMillis?.let { onValgt(it.tilDato()) }
                onLuk()
            }) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = onLuk) { Text("Annuller") } },
    ) {
        DatePicker(state = state, showModeToggle = false)
    }
}

@Composable
fun KlokkeVaelgerDialog(start: LocalTime?, onValgt: (LocalTime) -> Unit, onLuk: () -> Unit) {
    val state = rememberTimePickerState(
        initialHour = start?.hour ?: 16,
        initialMinute = start?.minute ?: 0,
        is24Hour = true,
    )
    AlertDialog(
        onDismissRequest = onLuk,
        title = { Text("Hvad er klokken?") },
        text = { TimeInput(state = state) },
        confirmButton = {
            TextButton(onClick = { onValgt(LocalTime.of(state.hour, state.minute)); onLuk() }) { Text("OK") }
        },
        dismissButton = { TextButton(onClick = onLuk) { Text("Annuller") } },
    )
}

/** En farvet prik til at vælge et medlems farve. */
@Composable
fun FarvePrik(farve: Color, valgt: Boolean, onClick: () -> Unit) {
    val ring = if (valgt) Modifier.border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape) else Modifier
    Box(
        Modifier
            .size(40.dp)
            .clip(CircleShape)
            .then(ring)
            .clickable(onClick = onClick)
            .padding(6.dp)
            .clip(CircleShape)
            .background(farve),
    )
}
