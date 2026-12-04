package dk.skaermro.ui

import android.content.Context
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.google.firebase.firestore.FirebaseFirestoreException
import dk.skaermro.sky.Sky
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Hvor appernes logoer kommer fra. */
interface IkonKilde {
    /** Et logo, der allerede er hentet, så det kan vises med det samme uden at blinke. */
    fun straks(pakke: String): ImageBitmap? = null

    /** Henter logoet, eller null, hvis det ikke findes. */
    suspend fun hent(pakke: String): ImageBitmap?
}

val LocalIkonKilde = staticCompositionLocalOf<IkonKilde?> { null }

/**
 * Appens rigtige logo. Indtil det er hentet (eller hvis det ikke findes), vises
 * appens forbogstav i en farvet firkant.
 */
@Composable
fun AppLogo(pakke: String, navn: String, modifier: Modifier = Modifier, stoerrelse: Dp = 40.dp, farve: Color = appFarve(pakke)) {
    val kilde = LocalIkonKilde.current
    val billede by produceState(kilde?.straks(pakke), pakke, kilde) {
        if (value == null && kilde != null) value = kilde.hent(pakke)
    }
    Box(modifier.size(stoerrelse)) {
        Crossfade(billede, animationSpec = tween(220), label = "logo") { b ->
            if (b != null) {
                Image(b, contentDescription = null, modifier = Modifier.size(stoerrelse), filterQuality = FilterQuality.High)
            } else {
                BogstavAvatar(navn, farve, stoerrelse)
            }
        }
    }
}

/**
 * Farverne til ringen og bjælkerne: hver app får farven fra sit logo, så
 * YouTube er rød og Spotify grøn. Indtil logoerne er hentet, eller hvis et
 * logo er gråt eller ligner en anden apps farve, bruges appens faste farve.
 */
@Composable
fun rememberAppFarver(pakker: List<String>): Map<String, Color> {
    val kilde = LocalIkonKilde.current
    val standard = appFarver(pakker)
    val farver by produceState(standard, pakker, kilde) {
        if (kilde == null) return@produceState
        val logofarver = pakker.associateWith { p -> kilde.hent(p)?.let { withContext(Dispatchers.Default) { hovedfarve(it) } } }
        value = vaelgFarver(pakker, logofarver, standard)
    }
    // Skifter listen af apps, har de nye apps deres faste farve, indtil logoerne er hentet.
    return standard + farver.filterKeys { it in standard }
}

/** Vælger logofarven, medmindre den ligner en farve, der allerede er brugt. */
internal fun vaelgFarver(pakker: List<String>, logofarver: Map<String, Color?>, standard: Map<String, Color>): Map<String, Color> {
    val valgt = LinkedHashMap<String, Color>()
    for (p in pakker) {
        val logo = logofarver[p]
        val ligner = logo != null && valgt.values.any { afstand(it, logo) < 0.18f }
        valgt[p] = if (logo != null && !ligner) logo else standard[p] ?: appFarve(p)
    }
    return valgt
}

private fun afstand(a: Color, b: Color): Float =
    kotlin.math.sqrt((a.red - b.red) * (a.red - b.red) + (a.green - b.green) * (a.green - b.green) + (a.blue - b.blue) * (a.blue - b.blue)) / 1.732f

/**
 * Logoets tydeligste farve: den farvetone, flest farvestærke pixels har.
 * null, hvis logoet mest er sort, hvidt eller gråt.
 */
internal fun hovedfarve(billede: ImageBitmap): Color? {
    val kort = billede.toPixelMap()
    val spande = Array(12) { FloatArray(4) } // antal, r, g, b
    var synlige = 0
    val hsv = FloatArray(3)
    var y = 0
    while (y < kort.height) {
        var x = 0
        while (x < kort.width) {
            val c = kort[x, y]
            if (c.alpha > 0.8f) {
                synlige++
                android.graphics.Color.colorToHSV(c.toArgb(), hsv)
                if (hsv[1] > 0.35f && hsv[2] > 0.3f) {
                    val spand = spande[((hsv[0] / 30f).toInt()).coerceIn(0, 11)]
                    spand[0] += 1f; spand[1] += c.red; spand[2] += c.green; spand[3] += c.blue
                }
            }
            x += 2
        }
        y += 2
    }
    val bedst = spande.maxByOrNull { it[0] } ?: return null
    if (synlige == 0 || bedst[0] < synlige * 0.12f) return null
    return Color(bedst[1] / bedst[0], bedst[2] / bedst[0], bedst[3] / bedst[0])
}

/** Logoer, der allerede er hentet, deles af hele appen. */
private object Ikonlager {
    val hukommelse = LruCache<String, ImageBitmap>(300)
    private val laase = ConcurrentHashMap<String, Mutex>()
    fun laas(pakke: String): Mutex = laase.getOrPut(pakke) { Mutex() }

    fun fraTelefonen(ctx: Context, pakke: String): ImageBitmap? = runCatching {
        ctx.packageManager.getApplicationIcon(pakke).toBitmap(144, 144).asImageBitmap()
    }.getOrNull()
}

/** Barnets telefon: logoerne fra de installerede apps. */
class TelefonensIkoner(private val ctx: Context) : IkonKilde {
    override fun straks(pakke: String): ImageBitmap? = Ikonlager.hukommelse.get(pakke)

    override suspend fun hent(pakke: String): ImageBitmap? = withContext(Dispatchers.IO) {
        Ikonlager.hukommelse.get(pakke) ?: Ikonlager.fraTelefonen(ctx, pakke)?.also { Ikonlager.hukommelse.put(pakke, it) }
    }
}

/**
 * Forælderens telefon: har forælderen selv appen, bruges dens logo. Ellers
 * hentes det logo, barnets telefon har sendt til familien, og det gemmes, så
 * det kun hentes én gang.
 */
class FamiliensIkoner(ctx: Context, private val fid: String) : IkonKilde {
    private val app = ctx.applicationContext
    private val mappe = File(app.filesDir, "ikoner")

    override fun straks(pakke: String): ImageBitmap? = Ikonlager.hukommelse.get(pakke)

    override suspend fun hent(pakke: String): ImageBitmap? = withContext(Dispatchers.IO) {
        Ikonlager.laas(pakke).withLock {
            Ikonlager.hukommelse.get(pakke)
                ?: (Ikonlager.fraTelefonen(app, pakke) ?: fraDisken(pakke) ?: fraFamilien(pakke))
                    ?.also { Ikonlager.hukommelse.put(pakke, it) }
        }
    }

    private fun fil(pakke: String) = File(mappe, "$pakke.webp")

    private fun fraDisken(pakke: String): ImageBitmap? = fil(pakke).takeIf { it.exists() }?.let { f ->
        BitmapFactory.decodeFile(f.path)?.asImageBitmap()
    }

    private suspend fun fraFamilien(pakke: String): ImageBitmap? {
        // Er logoet ikke sendt endnu, venter vi lidt, før vi spørger igen.
        val sidst = forsoegt[pakke]
        if (sidst != null && System.currentTimeMillis() - sidst < 10 * 60_000) return null
        forsoegt[pakke] = System.currentTimeMillis()
        val bytes = try {
            Sky.hentIkon(fid, pakke)
        } catch (e: FirebaseFirestoreException) {
            if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) Logoer.gamleRegler = true
            null
        } catch (e: Exception) {
            null
        } ?: return null
        val billede = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() ?: return null
        runCatching {
            mappe.mkdirs()
            fil(pakke).writeBytes(bytes)
        }
        forsoegt.remove(pakke)
        return billede
    }

    private companion object {
        val forsoegt = ConcurrentHashMap<String, Long>()
    }
}

/** Fælles viden om logoerne, som skærmene kan reagere på. */
object Logoer {
    /** Familiens sikkerhedsregler er fra før logoerne, så de skal kopieres ind igen. */
    var gamleRegler by mutableStateOf(false)
}
