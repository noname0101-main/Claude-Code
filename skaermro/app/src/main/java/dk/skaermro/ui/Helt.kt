package dk.skaermro.ui

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dk.skaermro.R
import dk.skaermro.logik.Niveau
import dk.skaermro.logik.nedtaelling
import dk.skaermro.model.Barn
import dk.skaermro.ui.tema.Farver
import dk.skaermro.ui.tema.Tal
import kotlinx.coroutines.delay

/*
 * Det, der får Skærmro til at ligne Nover: ordmærket øverst, en lille
 * statuspille, en stor status midt på skærmen og en stor rund knap med en
 * grøn ring, når den er slået til.
 */

/** Farven til et beskyttelsesniveau: grøn, gul, rød eller grå. */
@Composable
fun niveauFarve(n: Niveau): Color = when (n) {
    Niveau.BESKYTTET -> Farver.god
    Niveau.DELVIST -> Farver.advarsel
    Niveau.IKKE_BESKYTTET -> MaterialTheme.colorScheme.error
    Niveau.INGEN -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** Skjoldet og "SKÆRMRO" med luft mellem bogstaverne. */
@Composable
fun Ordmaerke(modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        // Forgrunden i app-ikonet har luft omkring skjoldet, så billedet er større end skjoldet.
        Image(painterResource(R.drawable.ic_launcher_foreground), contentDescription = null, modifier = Modifier.size(40.dp).offset(x = (-6).dp))
        Text(
            "SKÆRMRO",
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = 2.4.sp, fontSize = 15.sp),
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.offset(x = (-6).dp),
        )
    }
}

/** "● Beskyttet" øverst til højre, som i Nover. */
@Composable
fun StatusPille(tekst: String, farve: Color, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = farve.copy(alpha = 0.1f),
        border = BorderStroke(1.dp, farve.copy(alpha = 0.3f)),
    ) {
        Row(Modifier.padding(start = 10.dp, end = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(farve))
            Spacer(Modifier.width(7.dp))
            Text(tekst, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
        }
    }
}

/**
 * Den store status midt på skærmen: en titel som "Beskyttet", en linje under
 * og eventuelt et tal med lige brede tegn, som tælleren i Nover.
 */
@Composable
fun StatusHelt(
    titel: String,
    modifier: Modifier = Modifier,
    undertitel: (@Composable () -> Unit)? = null,
    tekst: String? = null,
    tal: String? = null,
    talTekst: String? = null,
) {
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(titel, style = MaterialTheme.typography.headlineLarge, textAlign = TextAlign.Center)
        if (undertitel != null) {
            Spacer(Modifier.height(8.dp))
            undertitel()
        }
        if (tekst != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                tekst,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
        }
        if (tal != null) {
            Spacer(Modifier.height(14.dp))
            Text(tal, fontFamily = Tal, fontWeight = FontWeight.Bold, fontSize = 26.sp, letterSpacing = 1.sp)
            if (talTekst != null) {
                Text(talTekst, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * Tid tilbage til [tilMs] som "00:24:13", der tæller ned hvert sekund.
 * Skærmens ur [nuMs] går kun frem hvert halve minut, så herfra tælles videre
 * med telefonens ur siden opstart, der ikke hopper, hvis nogen stiller klokken.
 */
@Composable
fun nedtaellingTil(tilMs: Long, nuMs: Long): String {
    val tilbage by produceState(tilMs - nuMs, tilMs, nuMs) {
        val start = SystemClock.elapsedRealtime()
        var ventet = 0L
        while (value > 0) {
            // Vent til det næste hele sekund, så tallet skifter præcist.
            val vent = (value - 1) % 1000 + 1
            delay(vent)
            ventet += vent
            value = tilMs - nuMs - maxOf(SystemClock.elapsedRealtime() - start, ventet)
        }
    }
    return nedtaelling(tilbage)
}

/**
 * Den store runde knap. Slået fra er den hvid som tænd-knappen i Nover; slået
 * til er den mørk med en grøn, lysende ring.
 */
@Composable
fun RundKnap(
    tekst: String,
    ikon: ImageVector,
    aktiv: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    stoerrelse: Dp = 148.dp,
) {
    val c = MaterialTheme.colorScheme
    val fyld by animateColorAsState(
        when {
            !enabled -> c.surfaceContainerHigh
            aktiv -> c.surfaceContainerHighest
            else -> Color(0xFFEDEDF0)
        },
        tween(400), label = "fyld",
    )
    val ikonFarve by animateColorAsState(
        when {
            !enabled -> c.onSurfaceVariant
            aktiv -> c.onSurface
            else -> Color(0xFF17171B)
        },
        tween(400), label = "ikon",
    )
    val ring by animateColorAsState(if (aktiv) Farver.god else c.outlineVariant, tween(400), label = "ring")
    val gloed by animateFloatAsState(if (aktiv) 1f else 0f, tween(600), label = "gloed")

    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(stoerrelse + 40.dp)
                .drawBehind {
                    val midte = Offset(size.width / 2, size.height / 2)
                    val r = stoerrelse.toPx() / 2
                    if (gloed > 0f) {
                        drawCircle(
                            Brush.radialGradient(
                                0f to Farver.god.copy(alpha = 0.32f * gloed),
                                1f to Color.Transparent,
                                center = midte,
                                radius = size.minDimension / 2,
                            ),
                            radius = size.minDimension / 2,
                        )
                    }
                    // Slået til sidder ringen tæt om knappen; slået fra er den en tynd streg et stykke ude.
                    val bred = (1.5f + 2.5f * gloed).dp.toPx()
                    val luft = (9f - 6f * gloed).dp.toPx()
                    drawCircle(ring, radius = r + luft, center = midte, style = Stroke(bred))
                },
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                onClick = onClick,
                enabled = enabled,
                shape = CircleShape,
                color = fyld,
                shadowElevation = if (aktiv || !enabled) 0.dp else 8.dp,
                modifier = Modifier.size(stoerrelse).semantics {
                    contentDescription = tekst
                    role = Role.Button
                },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(ikon, contentDescription = null, tint = ikonFarve, modifier = Modifier.size(stoerrelse * 0.3f))
                }
            }
        }
        Text(
            tekst,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = if (enabled) c.onSurface else c.onSurfaceVariant,
            modifier = Modifier.offset(y = (-6).dp),
        )
    }
}

/** Børnenes figurer lidt oven på hinanden og deres navne, som flaget og stedet i Nover. */
@Composable
fun BoernLinje(boern: List<Barn>, modifier: Modifier = Modifier) {
    if (boern.isEmpty()) return
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box {
            boern.take(4).forEachIndexed { i, b ->
                Box(
                    Modifier
                        .padding(start = (i * 16).dp)
                        .border(2.dp, MaterialTheme.colorScheme.background, CircleShape),
                ) { Ansigt(b.emoji, 26.dp) }
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            boern.joinToString(" · ") { it.navn },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Luften i siderne: mindst 16 dp, og på en tablet så meget, at indholdet højst er 600 dp bredt, som i Nover. */
fun BoxWithConstraintsScope.sidemargen(): Dp = ((maxWidth - 600.dp) / 2).coerceAtLeast(16.dp)
