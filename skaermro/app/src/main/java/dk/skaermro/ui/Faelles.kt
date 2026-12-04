package dk.skaermro.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

@Composable
fun Kort(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, indhold: @Composable ColumnScope.() -> Unit) {
    val farver = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLowest)
    val kant = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    if (onClick != null) {
        Card(onClick = onClick, modifier = modifier.fillMaxWidth(), colors = farver, border = kant, content = indhold)
    } else {
        Card(modifier = modifier.fillMaxWidth(), colors = farver, border = kant, content = indhold)
    }
}

@Composable
fun Afsnit(titel: String, modifier: Modifier = Modifier, undertekst: String? = null, hoejre: @Composable () -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(titel, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (undertekst != null) {
                Text(undertekst, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        hoejre()
    }
}

@Composable
fun TomTilstand(emoji: String, titel: String, tekst: String, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(emoji, fontSize = 48.sp)
        Text(titel, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        Text(tekst, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

/** En farvet boks med en advarsel eller fejl. */
@Composable
fun Besked(tekst: String, modifier: Modifier = Modifier, fejl: Boolean = true, titel: String? = null) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = if (fejl) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.secondaryContainer,
        contentColor = if (fejl) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(Modifier.padding(14.dp)) {
            if (titel != null) Text(titel, fontWeight = FontWeight.Bold)
            Text(tekst, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Et stort emoji-ansigt i en rund farvet ramme. */
@Composable
fun Ansigt(emoji: String, stoerrelse: Dp = 44.dp, farve: Color = MaterialTheme.colorScheme.primaryContainer) {
    Surface(shape = RoundedCornerShape(50), color = farve, modifier = Modifier.size(stoerrelse)) {
        Column(verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(emoji, fontSize = (stoerrelse.value * 0.5f).sp)
        }
    }
}

@Composable
fun Tidsbjaelke(
    andel: Float,
    modifier: Modifier = Modifier,
    farve: Color = MaterialTheme.colorScheme.primary,
    /** Bliv orange, når tiden er brugt. Slås fra, når bjælken bare sammenligner apps. */
    advarVedFuld: Boolean = true,
) {
    LinearProgressIndicator(
        progress = { andel.coerceIn(0f, 1f) },
        modifier = modifier.fillMaxWidth().height(8.dp),
        color = if (advarVedFuld && andel >= 1f) MaterialTheme.colorScheme.tertiary else farve,
        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        drawStopIndicator = {},
    )
}

/** Et lille rundt mærke med tekst, fx "Spærret" eller "30 min". */
@Composable
fun Maerke(tekst: String, modifier: Modifier = Modifier, advarsel: Boolean = false) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = if (advarsel) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.secondaryContainer,
        contentColor = if (advarsel) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Text(tekst, Modifier.padding(horizontal = 10.dp, vertical = 3.dp), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun Linje(titel: String, vaerdi: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(titel, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(8.dp))
        Text(vaerdi, fontWeight = FontWeight.Medium, textAlign = TextAlign.End)
    }
}

@Composable
fun BekraeftDialog(titel: String, tekst: String, knap: String, onJa: () -> Unit, onLuk: () -> Unit) {
    AlertDialog(
        onDismissRequest = onLuk,
        title = { Text(titel) },
        text = { Text(tekst) },
        confirmButton = { TextButton(onClick = { onJa(); onLuk() }) { Text(knap, color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onLuk) { Text("Annuller") } },
    )
}

/** Tegner en QR-kode. */
@Composable
fun QrKode(tekst: String, modifier: Modifier = Modifier) {
    val billede = remember(tekst) { qrBillede(tekst) }
    Surface(color = Color.White, shape = RoundedCornerShape(16.dp), modifier = modifier) {
        Image(
            bitmap = billede,
            contentDescription = "QR-kode",
            filterQuality = FilterQuality.None,
            modifier = Modifier.padding(12.dp).fillMaxWidth().aspectRatio(1f),
        )
    }
}

private fun qrBillede(tekst: String): ImageBitmap {
    val matrix = QRCodeWriter().encode(
        tekst, BarcodeFormat.QR_CODE, 0, 0,
        mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 1),
    )
    val b = android.graphics.Bitmap.createBitmap(matrix.width, matrix.height, android.graphics.Bitmap.Config.ARGB_8888)
    for (x in 0 until matrix.width) for (y in 0 until matrix.height) {
        b.setPixel(x, y, if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
    }
    return b.asImageBitmap()
}
