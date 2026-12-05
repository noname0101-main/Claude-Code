package dk.skaermro.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dk.skaermro.logik.Prikkort
import dk.skaermro.ui.tema.Farver

/** Et barns telefon på kortet. */
data class Markoer(val lat: Double, val lng: Double, val emoji: String? = null, val farve: Color = Farver.god)

/**
 * Danmark tegnet med prikker, som serverkortet i Nover, med en lysende prik
 * for hver telefon. Steder uden for kortet vises ikke.
 */
@Composable
fun Prikkort(markoerer: List<Markoer>, modifier: Modifier = Modifier, beskrivelse: String = "Kort over Danmark") {
    val land = MaterialTheme.colorScheme.onSurfaceVariant
    val danmark = land.copy(alpha = 0.55f)
    val nabo = land.copy(alpha = 0.16f)
    val baggrund = MaterialTheme.colorScheme.background
    val puls by rememberInfiniteTransition(label = "puls").animateFloat(
        0f, 1f, infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Restart), label = "puls",
    )
    val steder = markoerer.mapNotNull { m -> Prikkort.sted(m.lat, m.lng)?.let { m to it } }

    BoxWithConstraints(
        modifier.fillMaxWidth().aspectRatio(Prikkort.KOLONNER / Prikkort.raekker.toFloat()).semantics { contentDescription = beskrivelse },
    ) {
        val celle = maxWidth / Prikkort.KOLONNER
        Canvas(Modifier.fillMaxSize()) {
            val c = size.width / Prikkort.KOLONNER
            val r = c * 0.27f
            Prikkort.prikker.forEachIndexed { raekke, prikker ->
                prikker.forEachIndexed { kolonne, hvad ->
                    if (hvad != Prikkort.HAV) {
                        drawCircle(
                            if (hvad == Prikkort.DANMARK) danmark else nabo,
                            radius = r,
                            center = Offset((kolonne + 0.5f) * c, (raekke + 0.5f) * c),
                        )
                    }
                }
            }
            for ((m, sted) in steder) {
                val midte = Offset(sted.first * c, sted.second * c)
                drawCircle(m.farve.copy(alpha = 0.35f * (1f - puls)), radius = c * (1.2f + 3f * puls), center = midte)
                drawCircle(m.farve.copy(alpha = 0.25f), radius = c * 1.5f, center = midte)
                drawCircle(m.farve, radius = c * 0.8f, center = midte)
            }
        }
        // Barnets figur lige over prikken.
        for ((m, sted) in steder) {
            val emoji = m.emoji ?: continue
            Box(
                Modifier
                    .offset(x = celle * sted.first - 14.dp, y = celle * sted.second - 38.dp)
                    .border(2.dp, baggrund, CircleShape),
            ) { Ansigt(emoji, 28.dp) }
        }
    }
}
