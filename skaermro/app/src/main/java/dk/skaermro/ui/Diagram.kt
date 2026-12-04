package dk.skaermro.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dk.skaermro.logik.dansk
import dk.skaermro.ui.tema.Farver
import dk.skaermro.logik.varighed
import java.time.LocalDate
import java.time.format.TextStyle

/** De seneste 7 dage, ældste først. Dage uden målinger har null. */
fun ugeData(uge: Map<String, Int>, idag: LocalDate, iDag: Int?): List<Pair<LocalDate, Int?>> =
    (6L downTo 0L).map { n ->
        val dag = idag.minusDays(n)
        dag to if (n == 0L) (iDag ?: uge[dag.toString()]) else uge[dag.toString()]
    }

/** Gennemsnit for de hele dage før i dag, der er målt. */
fun gennemsnit(dage: List<Pair<LocalDate, Int?>>, idag: LocalDate): Int? =
    dage.filter { it.first != idag }.mapNotNull { it.second }.takeIf { it.isNotEmpty() }?.average()?.toInt()

/**
 * Et kort med skærmtiden for de seneste 7 dage som søjler, som i Digital
 * Wellbeing. I dag er fremhævet, og den daglige grænse er en stiplet linje.
 */
@Composable
fun UgeKort(titel: String, dage: List<Pair<LocalDate, Int?>>, graense: Int?, idag: LocalDate, modifier: Modifier = Modifier) {
    val snit = gennemsnit(dage, idag)
    Kort(modifier) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) {
                    Text(titel, style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (snit != null) "Gennemsnit ${varighed(snit)} om dagen" else "Gennemsnittet kommer i morgen",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(20.dp))
            Ugesoejler(dage, graense, idag)
        }
    }
}

@Composable
fun Ugesoejler(dage: List<Pair<LocalDate, Int?>>, graense: Int?, idag: LocalDate, modifier: Modifier = Modifier) {
    val maks = maxOf(dage.maxOf { it.second ?: 0 }, graense ?: 0, 60).toFloat()
    val vokser = remember { Animatable(0f) }
    LaunchedEffect(Unit) { vokser.animateTo(1f, tween(700, easing = FastOutSlowInEasing)) }

    val primaer = MaterialTheme.colorScheme.primary
    val over = Farver.advarsel
    val spor = MaterialTheme.colorScheme.surfaceContainerHigh
    val linje = MaterialTheme.colorScheme.outline

    Column(modifier) {
        Box(Modifier.fillMaxWidth().height(136.dp)) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom) {
                dage.forEach { (dag, min) ->
                    val erIdag = dag == idag
                    val overGraense = graense != null && min != null && min > graense
                    val farve = when {
                        overGraense -> if (erIdag) over else over.copy(alpha = 0.55f)
                        erIdag -> primaer
                        else -> primaer.copy(alpha = 0.42f)
                    }
                    Box(
                        Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(10.dp)).background(spor),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        val andel = ((min ?: 0) / maks * vokser.value).coerceIn(0f, 1f)
                        if (min != null && min > 0) {
                            Box(Modifier.fillMaxWidth().fillMaxHeight(andel.coerceAtLeast(0.06f)).clip(RoundedCornerShape(10.dp)).background(farve))
                        }
                    }
                }
            }
            if (graense != null) {
                Canvas(Modifier.fillMaxSize()) {
                    val y = size.height * (1f - graense / maks)
                    drawLine(
                        linje, Offset(0f, y), Offset(size.width, y),
                        strokeWidth = 1.5.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx())),
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            dage.forEach { (dag, _) ->
                val erIdag = dag == idag
                Text(
                    dag.dayOfWeek.getDisplayName(TextStyle.NARROW, dansk).uppercase(dansk),
                    Modifier.weight(1f),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (erIdag) FontWeight.Bold else FontWeight.Normal,
                    color = if (erIdag) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
