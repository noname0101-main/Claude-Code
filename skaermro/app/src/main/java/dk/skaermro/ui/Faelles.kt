package dk.skaermro.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import dk.skaermro.logik.dansk
import dk.skaermro.ui.tema.Farver
import dk.skaermro.ui.tema.Tal

/*
 * Fælles byggeklodser i Novers stil: mørke flader, kort med en tynd kant,
 * overskrifter med store bogstaver og farve kun dér, hvor den betyder noget
 * (grøn for beskyttet, gul for en advarsel og rød for en fejl).
 */

private val Gruppehjoerne = 20.dp
private val Raekkehjoerne = 4.dp

/** En flade til indhold med en tynd kant, som kortene i Nover. */
@Composable
fun Kort(
    modifier: Modifier = Modifier,
    farve: Color = MaterialTheme.colorScheme.surfaceBright,
    kant: Color = MaterialTheme.colorScheme.outlineVariant,
    onClick: (() -> Unit)? = null,
    indhold: @Composable ColumnScope.() -> Unit,
) {
    val form = RoundedCornerShape(Gruppehjoerne)
    val streg = BorderStroke(1.dp, kant)
    if (onClick != null) {
        Surface(onClick = onClick, modifier = modifier.fillMaxWidth(), shape = form, color = farve, border = streg) { Column(content = indhold) }
    } else {
        Surface(modifier = modifier.fillMaxWidth(), shape = form, color = farve, border = streg) { Column(content = indhold) }
    }
}

/** Rækker, der hører sammen. Kun de yderste hjørner er helt runde. */
@Composable
fun Gruppe(modifier: Modifier = Modifier, indhold: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(Gruppehjoerne)),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        content = indhold,
    )
}

/** En række i en [Gruppe]: ikon, titel, undertekst og noget til højre. */
@Composable
fun Raekke(
    titel: String,
    modifier: Modifier = Modifier,
    undertekst: String? = null,
    ikon: ImageVector? = null,
    ikonFarve: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
    ikonIndhold: Color = MaterialTheme.colorScheme.onSurface,
    foran: (@Composable () -> Unit)? = null,
    titelFarve: Color = MaterialTheme.colorScheme.onSurface,
    pil: Boolean = false,
    onClick: (() -> Unit)? = null,
    under: (@Composable ColumnScope.() -> Unit)? = null,
    /** Sæt med [gruppeForm], når rækken står alene i en LazyColumn i stedet for i en [Gruppe]. */
    form: Shape = RoundedCornerShape(Raekkehjoerne),
    hoejre: @Composable RowScope.() -> Unit = {},
) {
    val farve = MaterialTheme.colorScheme.surfaceBright
    val indhold: @Composable () -> Unit = {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when {
                foran != null -> { foran(); Spacer(Modifier.width(16.dp)) }
                ikon != null -> { IkonCirkel(ikon, ikonFarve, ikonIndhold); Spacer(Modifier.width(16.dp)) }
            }
            Column(Modifier.weight(1f)) {
                Text(titel, style = MaterialTheme.typography.bodyLarge, color = titelFarve, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (undertekst != null) {
                    Text(undertekst, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (under != null) under()
            }
            hoejre()
            if (pil) {
                Icon(
                    Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
    }
    if (onClick != null) {
        Surface(onClick = onClick, modifier = modifier.fillMaxWidth(), shape = form, color = farve, content = indhold)
    } else {
        Surface(modifier = modifier.fillMaxWidth(), shape = form, color = farve, content = indhold)
    }
}

/** Formen på række nr. [i] af [antal] i en gruppe, der er bygget af løse rækker. */
fun gruppeForm(i: Int, antal: Int): Shape {
    val stor = Gruppehjoerne
    val lille = Raekkehjoerne
    return RoundedCornerShape(
        topStart = if (i == 0) stor else lille,
        topEnd = if (i == 0) stor else lille,
        bottomStart = if (i == antal - 1) stor else lille,
        bottomEnd = if (i == antal - 1) stor else lille,
    )
}

/** Overskrift over en gruppe med store bogstaver, som "SERVERKORT" i Nover. */
@Composable
fun Sektion(titel: String, modifier: Modifier = Modifier, hoejre: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = 24.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            titel.uppercase(dansk),
            Modifier.weight(1f),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = 1.6.sp),
            color = MaterialTheme.colorScheme.onSurface,
        )
        hoejre()
    }
}

@Composable
fun IkonCirkel(
    ikon: ImageVector,
    farve: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
    indhold: Color = MaterialTheme.colorScheme.onSurface,
    stoerrelse: Dp = 40.dp,
) {
    Surface(shape = CircleShape, color = farve, contentColor = indhold, modifier = Modifier.size(stoerrelse)) {
        Box(contentAlignment = Alignment.Center) {
            Icon(ikon, contentDescription = null, modifier = Modifier.size(stoerrelse * 0.55f))
        }
    }
}

/** Et stort ikon øverst på en skærm. */
@Composable
fun HeroIkon(ikon: ImageVector, farve: Color = MaterialTheme.colorScheme.surfaceBright, indhold: Color = MaterialTheme.colorScheme.onSurface) {
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = farve,
        contentColor = indhold,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.size(72.dp),
    ) {
        Box(contentAlignment = Alignment.Center) { Icon(ikon, contentDescription = null, modifier = Modifier.size(38.dp)) }
    }
}

/** Et emoji-ansigt i en rund farvet ramme. Bruges til børnene. */
@Composable
fun Ansigt(emoji: String, stoerrelse: Dp = 44.dp, farve: Color = MaterialTheme.colorScheme.surfaceContainerHighest) {
    Surface(shape = CircleShape, color = farve, modifier = Modifier.size(stoerrelse)) {
        Box(contentAlignment = Alignment.Center) { Text(emoji, fontSize = (stoerrelse.value * 0.5f).sp) }
    }
}

/** Første bogstav i en farvet firkant. Forælderens telefon kan ikke vise barnets app-ikoner. */
@Composable
fun BogstavAvatar(navn: String, farve: Color, stoerrelse: Dp = 40.dp) {
    Surface(shape = RoundedCornerShape(stoerrelse * 0.3f), color = farve.copy(alpha = 0.16f), contentColor = farve, modifier = Modifier.size(stoerrelse)) {
        Box(contentAlignment = Alignment.Center) {
            Text(navn.firstOrNull()?.uppercase() ?: "?", fontWeight = FontWeight.Bold, fontSize = (stoerrelse.value * 0.42f).sp)
        }
    }
}

/** En fast farve pr. app, så den samme app altid har samme farve. */
fun appFarve(pakke: String): Color = Farver.apps[Math.floorMod(pakke.hashCode(), Farver.apps.size)]

/** Farver til flere apps på én gang, fx i ringen: hver app får sin egen farve, så to apps aldrig ligner hinanden. */
fun appFarver(pakker: List<String>): Map<String, Color> {
    val brugt = mutableSetOf<Color>()
    return pakker.associateWith { pakke ->
        val start = Math.floorMod(pakke.hashCode(), Farver.apps.size)
        val farve = (0 until Farver.apps.size).map { Farver.apps[(start + it) % Farver.apps.size] }.firstOrNull { it !in brugt } ?: appFarve(pakke)
        brugt += farve
        farve
    }
}

@Composable
fun Tidsbjaelke(
    andel: Float,
    modifier: Modifier = Modifier,
    farve: Color = MaterialTheme.colorScheme.primary,
    /** Bliv orange, når tiden er brugt. Slås fra, når bjælken bare sammenligner apps. */
    advarVedFuld: Boolean = true,
    hoejde: Dp = 8.dp,
) {
    // Bjælken vokser frem første gang og glider, når tiden ændrer sig.
    val vokser = remember { Animatable(0f) }
    LaunchedEffect(andel) { vokser.animateTo(andel.coerceIn(0f, 1f), tween(650, easing = FastOutSlowInEasing)) }
    LinearProgressIndicator(
        progress = { vokser.value },
        modifier = modifier.fillMaxWidth().height(hoejde),
        color = if (advarVedFuld && andel >= 1f) MaterialTheme.colorScheme.tertiary else farve,
        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        strokeCap = StrokeCap.Round,
        gapSize = 4.dp,
        drawStopIndicator = {},
    )
}

/**
 * En ring, der viser skærmtiden fordelt på apps, som i Digital Wellbeing.
 * Er der en grænse, er hele ringen grænsen, og den grå del er det, der er tilbage.
 */
@Composable
fun Skaermtidsring(
    dele: List<Pair<Float, Color>>,
    helhed: Float,
    modifier: Modifier = Modifier,
    tykkelse: Dp = 14.dp,
    midte: @Composable () -> Unit = {},
) {
    val spor = MaterialTheme.colorScheme.surfaceContainerHighest
    // Ringen tegnes rundt første gang, den vises.
    val tegnet = remember { Animatable(0f) }
    LaunchedEffect(Unit) { tegnet.animateTo(1f, tween(900, easing = FastOutSlowInEasing)) }
    Box(modifier.aspectRatio(1f), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val t = tykkelse.toPx()
            val inset = t / 2
            val stoerrelse = Size(size.width - t, size.height - t)
            val start = Offset(inset, inset)
            drawArc(spor, 0f, 360f, false, start, stoerrelse, style = Stroke(t))
            val sum = helhed.coerceAtLeast(dele.sumOf { it.first.toDouble() }.toFloat()).coerceAtLeast(0.0001f) / tegnet.value.coerceAtLeast(0.0001f)
            // Lidt luft mellem delene, når der er flere.
            val luft = if (dele.count { it.first > 0f } > 1) 8f else 0f
            var vinkel = -90f
            for ((vaerdi, farve) in dele) {
                if (vaerdi <= 0f || tegnet.value < 0.03f) continue
                val sweep = 360f * vaerdi / sum
                val bue = (sweep - luft).coerceAtLeast(0.5f)
                drawArc(farve, vinkel + luft / 2, bue, false, start, stoerrelse, style = Stroke(t, cap = StrokeCap.Round))
                vinkel += sweep
            }
        }
        midte()
    }
}

enum class Tone { FEJL, ADVARSEL, INFO, GOD }

/** Tonens egen farve: rød, gul, grøn eller grå. */
@Composable
fun toneFarve(tone: Tone): Color = when (tone) {
    Tone.FEJL -> MaterialTheme.colorScheme.error
    Tone.ADVARSEL -> Farver.advarsel
    Tone.GOD -> Farver.god
    Tone.INFO -> MaterialTheme.colorScheme.onSurfaceVariant
}

/** En svag flade i tonens farve og tonens farve til teksten på den. */
@Composable
fun toneFarver(tone: Tone): Pair<Color, Color> = when (tone) {
    Tone.INFO -> MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurface
    else -> toneFarve(tone).let { it.copy(alpha = 0.14f).compositeOver(MaterialTheme.colorScheme.surfaceBright) to it }
}

/** En boks med et ikon i tonens farve: fejl, advarsel eller oplysning. */
@Composable
fun Banner(
    tekst: String,
    modifier: Modifier = Modifier,
    tone: Tone = Tone.ADVARSEL,
    titel: String? = null,
    ikon: ImageVector? = null,
    handling: Pair<String, () -> Unit>? = null,
    onLuk: (() -> Unit)? = null,
) {
    val farve = toneFarve(tone)
    val standardIkon = when (tone) {
        Tone.FEJL -> Icons.Rounded.ErrorOutline
        Tone.ADVARSEL -> Icons.Rounded.Warning
        else -> Icons.Rounded.Info
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(Gruppehjoerne),
        color = farve.copy(alpha = 0.07f).compositeOver(MaterialTheme.colorScheme.surfaceBright),
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, farve.copy(alpha = if (tone == Tone.INFO) 0.25f else 0.4f)),
    ) {
        Row(Modifier.padding(start = 16.dp, end = if (onLuk != null) 4.dp else 16.dp, top = 14.dp, bottom = if (handling != null) 6.dp else 14.dp)) {
            Icon(ikon ?: standardIkon, contentDescription = null, tint = farve, modifier = Modifier.padding(top = 1.dp).size(22.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                if (titel != null) Text(titel, style = MaterialTheme.typography.titleSmall)
                Text(tekst, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (handling != null) {
                    TextButton(
                        onClick = handling.second,
                        contentPadding = ButtonDefaults.TextButtonContentPadding,
                        colors = ButtonDefaults.textButtonColors(contentColor = if (tone == Tone.INFO) MaterialTheme.colorScheme.onSurface else farve),
                        modifier = Modifier.padding(top = 2.dp),
                    ) { Text(handling.first, fontWeight = FontWeight.Bold) }
                }
            }
            if (onLuk != null) {
                IconButton(onClick = onLuk, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Luk", modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

/** Et lille mærke, fx "Spærret" eller "45 min". */
@Composable
fun Maerke(tekst: String, modifier: Modifier = Modifier, ikon: ImageVector? = null, tone: Tone = Tone.INFO) {
    val (bg, fg) = if (tone == Tone.INFO) MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurfaceVariant else toneFarver(tone)
    Surface(modifier = modifier, shape = RoundedCornerShape(8.dp), color = bg, contentColor = fg) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (ikon != null) {
                Icon(ikon, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(tekst, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** En lille prik, der viser om telefonen er aktiv. */
@Composable
fun Prik(farve: Color, modifier: Modifier = Modifier) {
    Surface(shape = CircleShape, color = farve, modifier = modifier.size(8.dp)) {}
}

/** Den store knap nederst på en skærm. */
@Composable
fun StorKnap(
    tekst: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    arbejder: Boolean = false,
    ikon: ImageVector? = null,
    /** En knap i en svagere farve, til valg nummer to og tre. */
    tonal: Boolean = false,
    /** Tekst ved siden af hjulet, mens knappen arbejder, fx "Henter …". Uden den vises kun hjulet. */
    arbejderTekst: String? = null,
) {
    Button(
        onClick = onClick,
        enabled = enabled && !arbejder,
        modifier = modifier.fillMaxWidth().height(56.dp),
        shape = RoundedCornerShape(28.dp),
        colors = if (tonal) ButtonDefaults.filledTonalButtonColors() else ButtonDefaults.buttonColors(),
        border = if (tonal) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
    ) {
        if (arbejder) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (arbejderTekst != null) {
                Spacer(Modifier.width(10.dp))
                Text(arbejderTekst, style = MaterialTheme.typography.titleMedium, maxLines = 1)
            }
        } else {
            if (ikon != null) {
                Icon(ikon, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(tekst, style = MaterialTheme.typography.titleMedium)
        }
    }
}

/** En stor, firkantet genvej. Er den slået til, får den en grøn kant, som knappen i Nover. */
@Composable
fun Genvej(
    tekst: String,
    ikon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    aktiv: Boolean = false,
    enabled: Boolean = true,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(96.dp),
        shape = RoundedCornerShape(Gruppehjoerne),
        color = if (aktiv) Farver.godFlade else MaterialTheme.colorScheme.surfaceBright,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(if (aktiv) 1.5.dp else 1.dp, if (aktiv) Farver.god else MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Icon(
                ikon, contentDescription = null,
                tint = if (aktiv) Farver.god else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(26.dp),
            )
            Text(tekst, style = MaterialTheme.typography.labelLarge, maxLines = 2)
        }
    }
}

@Composable
fun TomTilstand(ikon: ImageVector, titel: String, tekst: String, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        HeroIkon(ikon)
        Text(titel, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(tekst, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
fun BekraeftDialog(titel: String, tekst: String, knap: String, onJa: () -> Unit, onLuk: () -> Unit, ikon: ImageVector? = null) {
    AlertDialog(
        onDismissRequest = onLuk,
        icon = ikon?.let { { Icon(it, contentDescription = null) } },
        title = { Text(titel, textAlign = TextAlign.Center) },
        text = { Text(tekst) },
        confirmButton = {
            Button(
                onClick = { onJa(); onLuk() },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
            ) { Text(knap) }
        },
        dismissButton = { TextButton(onClick = onLuk) { Text("Annuller") } },
    )
}

/** Et nummer i en cirkel til trin-for-trin-vejledninger. */
@Composable
fun Nummer(n: Int) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.size(40.dp),
    ) {
        Box(contentAlignment = Alignment.Center) { Text("$n", style = MaterialTheme.typography.titleMedium, fontFamily = Tal) }
    }
}

@Composable
fun LilleTonalKnap(tekst: String, onClick: () -> Unit, modifier: Modifier = Modifier, ikon: ImageVector? = null, enabled: Boolean = true) {
    FilledTonalButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        contentPadding = if (ikon != null) ButtonDefaults.ButtonWithIconContentPadding else ButtonDefaults.ContentPadding,
    ) {
        if (ikon != null) {
            Icon(ikon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(tekst)
    }
}

/** Topbjælken har samme farve som baggrunden, også når man ruller, som i Nover. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun topbjaelkeFarver() = TopAppBarDefaults.topAppBarColors(
    containerColor = MaterialTheme.colorScheme.background,
    scrolledContainerColor = MaterialTheme.colorScheme.background,
)

/** Tegner en QR-kode på hvid baggrund. */
@Composable
fun QrKode(tekst: String, modifier: Modifier = Modifier) {
    val billede = remember(tekst) { qrBillede(tekst) }
    Surface(color = Color.White, shape = RoundedCornerShape(28.dp), shadowElevation = 1.dp, modifier = modifier) {
        Image(
            bitmap = billede,
            contentDescription = "QR-kode",
            filterQuality = FilterQuality.None,
            modifier = Modifier.padding(20.dp).fillMaxWidth().aspectRatio(1f),
        )
    }
}

private fun qrBillede(tekst: String): ImageBitmap {
    val matrix = QRCodeWriter().encode(
        tekst, BarcodeFormat.QR_CODE, 0, 0,
        mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 0),
    )
    val b = android.graphics.Bitmap.createBitmap(matrix.width, matrix.height, android.graphics.Bitmap.Config.ARGB_8888)
    for (x in 0 until matrix.width) for (y in 0 until matrix.height) {
        b.setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
    }
    return b.asImageBitmap()
}
