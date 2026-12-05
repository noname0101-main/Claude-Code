package dk.skaermro.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.location.Address
import android.location.Geocoder
import android.os.Build
import android.view.Gravity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dk.skaermro.logik.Prikkort
import dk.skaermro.logik.adresseTekst
import dk.skaermro.logik.cirkel
import dk.skaermro.logik.dansk
import dk.skaermro.logik.koordinatTekst
import dk.skaermro.logik.omraade
import dk.skaermro.model.Barn
import dk.skaermro.model.Placering
import dk.skaermro.ui.tema.Farver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory.circleBlur
import org.maplibre.android.style.layers.PropertyFactory.circleColor
import org.maplibre.android.style.layers.PropertyFactory.circleOpacity
import org.maplibre.android.style.layers.PropertyFactory.circleRadius
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeColor
import org.maplibre.android.style.layers.PropertyFactory.circleStrokeWidth
import org.maplibre.android.style.layers.PropertyFactory.fillColor
import org.maplibre.android.style.layers.PropertyFactory.fillOpacity
import org.maplibre.android.style.layers.PropertyFactory.iconAllowOverlap
import org.maplibre.android.style.layers.PropertyFactory.iconAnchor
import org.maplibre.android.style.layers.PropertyFactory.iconIgnorePlacement
import org.maplibre.android.style.layers.PropertyFactory.iconImage
import org.maplibre.android.style.layers.PropertyFactory.iconOffset
import org.maplibre.android.style.layers.PropertyFactory.lineColor
import org.maplibre.android.style.layers.PropertyFactory.lineOpacity
import org.maplibre.android.style.layers.PropertyFactory.lineWidth
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/*
 * Det rigtige kort: OpenStreetMap-data tegnet af MapLibre med OpenFreeMaps
 * mørke stil. Det kræver hverken API-nøgle, konto eller betaling. Uden internet
 * vises prikkortet over Danmark i stedet.
 */

/** Et barns telefon på kortet. */
data class KortPunkt(val id: String, val navn: String, val emoji: String, val placering: Placering)

fun Barn.kortPunkt(): KortPunkt? = placering?.let { KortPunkt(id, navn, emoji, it) }

/**
 * Tegner kortet og finder adresser. Appen bruger [RigtigtKort]. Skærmbillederne
 * bruger prikkortet, fordi det rigtige kort hentes fra internettet og tegnes af
 * telefonens grafikkort.
 */
interface Kortkilde {
    @Composable
    fun Tegn(
        punkter: List<KortPunkt>,
        valgt: String?,
        interaktiv: Boolean,
        luftForoven: Dp,
        luftForneden: Dp,
        onVaelg: (String) -> Unit,
        modifier: Modifier,
    )

    /** Adressen på et sted, fx "Vestergade 12, 8000 Aarhus C", eller null. */
    suspend fun adresse(ctx: Context, lat: Double, lng: Double): String?
}

val LocalKortkilde = staticCompositionLocalOf<Kortkilde> { RigtigtKort }

/**
 * Kortet med en prik, en figur og en cirkel for nøjagtigheden for hver telefon.
 * Er det ikke [interaktiv], kan man ikke flytte rundt på det, og et tryk kalder [onClick].
 */
@Composable
fun Kortvisning(
    punkter: List<KortPunkt>,
    modifier: Modifier = Modifier,
    valgt: String? = null,
    interaktiv: Boolean = false,
    luftForoven: Dp = 0.dp,
    luftForneden: Dp = 0.dp,
    beskrivelse: String = "Kort over, hvor telefonen er",
    onVaelg: (String) -> Unit = {},
    onClick: (() -> Unit)? = null,
) {
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerLow).semantics { contentDescription = beskrivelse }) {
        LocalKortkilde.current.Tegn(punkter, valgt, interaktiv, luftForoven, luftForneden, onVaelg, Modifier.matchParentSize())
        if (!interaktiv && onClick != null) {
            Box(Modifier.matchParentSize().clickable(onClickLabel = "Åbn kortet", onClick = onClick))
        }
    }
}

/** Adressen på stedet, koordinaterne, hvis der ikke er nogen adresse, og null, mens den findes. */
@Composable
fun adresse(p: Placering): String? {
    val ctx = LocalContext.current
    val kilde = LocalKortkilde.current
    val tekst by produceState<String?>(null, p.lat, p.lng, kilde) {
        value = runCatching { kilde.adresse(ctx, p.lat, p.lng) }.getOrNull() ?: koordinatTekst(p.lat, p.lng)
    }
    return tekst
}

/** Telefonens egen adressebog over steder (Androids Geocoder). Virker på de fleste telefoner med Google. */
private suspend fun geocoderAdresse(ctx: Context, lat: Double, lng: Double): String? = withContext(Dispatchers.IO) {
    if (!Geocoder.isPresent()) return@withContext null
    val geocoder = Geocoder(ctx, dansk)
    val a: Address? = if (Build.VERSION.SDK_INT >= 33) {
        suspendCancellableCoroutine { k ->
            geocoder.getFromLocation(
                lat, lng, 1,
                object : Geocoder.GeocodeListener {
                    override fun onGeocode(adresser: MutableList<Address>) = k.resume(adresser.firstOrNull())
                    override fun onError(besked: String?) = k.resume(null)
                },
            )
        }
    } else {
        @Suppress("DEPRECATION")
        geocoder.getFromLocation(lat, lng, 1)?.firstOrNull()
    }
    a?.let { adresseTekst(it.thoroughfare, it.subThoroughfare, it.postalCode, it.locality) }
}

/** Prikkortet over Danmark, når det rigtige kort ikke kan hentes, og på skærmbillederne. */
class Prikkortkilde(
    private val note: String?,
    private val adresser: suspend (Context, Double, Double) -> String? = ::geocoderAdresse,
) : Kortkilde {
    @Composable
    override fun Tegn(
        punkter: List<KortPunkt>,
        valgt: String?,
        interaktiv: Boolean,
        luftForoven: Dp,
        luftForneden: Dp,
        onVaelg: (String) -> Unit,
        modifier: Modifier,
    ) {
        Column(
            modifier.padding(top = luftForoven + 12.dp, bottom = luftForneden + 12.dp, start = 12.dp, end = 12.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BoxWithConstraints(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                val forhold = Prikkort.KOLONNER / Prikkort.raekker.toFloat()
                Prikkort(
                    punkter.map { Markoer(it.placering.lat, it.placering.lng, it.emoji) },
                    Modifier.width(minOf(maxWidth, maxHeight * forhold)),
                )
            }
            if (note != null) {
                Text(
                    note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }

    override suspend fun adresse(ctx: Context, lat: Double, lng: Double) = adresser(ctx, lat, lng)
}

/** Det rigtige kort. */
object RigtigtKort : Kortkilde {
    private val reserve = Prikkortkilde("Kortet kunne ikke hentes. Har telefonen internet?")

    @Composable
    override fun Tegn(
        punkter: List<KortPunkt>,
        valgt: String?,
        interaktiv: Boolean,
        luftForoven: Dp,
        luftForneden: Dp,
        onVaelg: (String) -> Unit,
        modifier: Modifier,
    ) {
        var fejlet by remember { mutableStateOf(false) }
        if (fejlet) {
            reserve.Tegn(punkter, valgt, interaktiv, luftForoven, luftForneden, onVaelg, modifier)
        } else {
            MapLibreKort(punkter, valgt, interaktiv, luftForoven, luftForneden, onVaelg, modifier, onFejl = { fejlet = true })
        }
    }

    override suspend fun adresse(ctx: Context, lat: Double, lng: Double) = geocoderAdresse(ctx, lat, lng)
}

private const val MOERK_STIL = "https://tiles.openfreemap.org/styles/dark"
private const val LYS_STIL = "https://tiles.openfreemap.org/styles/liberty"
private const val CIRKLER = "skaermro-cirkler"
private const val PUNKTER = "skaermro-punkter"
private const val ANSIGTER = "skaermro-ansigt"
private const val PRIKKER = "skaermro-prik"

@Composable
private fun MapLibreKort(
    punkter: List<KortPunkt>,
    valgt: String?,
    interaktiv: Boolean,
    luftForoven: Dp,
    luftForneden: Dp,
    onVaelg: (String) -> Unit,
    modifier: Modifier,
    onFejl: () -> Unit,
) {
    val ctx = LocalContext.current
    val taethed = LocalDensity.current.density
    val groen = Farver.god.toArgb()
    val flade = MaterialTheme.colorScheme.surfaceContainerHighest.toArgb()
    val baggrund = MaterialTheme.colorScheme.background.toArgb()
    val graa = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    val vaelg by rememberUpdatedState(onVaelg)
    val fejl by rememberUpdatedState(onFejl)

    val kortvisning = remember {
        MapLibre.getInstance(ctx)
        val valg = MapLibreMapOptions.createFromAttributes(ctx)
            // Tegnet i en TextureView, så kortet kan ligge i en liste, der ruller.
            .textureMode(true)
            .compassEnabled(interaktiv)
            .attributionTintColor(graa)
        MapView(ctx, valg).apply { onCreate(null) }
    }
    var kort by remember { mutableStateOf<MapLibreMap?>(null) }
    var stil by remember { mutableStateOf<Style?>(null) }

    // Kortet skal vide, hvornår skærmen vises og skjules, så det ikke bruger strøm i baggrunden.
    val livscyklus = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(livscyklus, kortvisning) {
        var startet = false
        var aktiv = false
        val iagttager = LifecycleEventObserver { _, haendelse ->
            when (haendelse) {
                Lifecycle.Event.ON_START -> { kortvisning.onStart(); startet = true }
                Lifecycle.Event.ON_RESUME -> { kortvisning.onResume(); aktiv = true }
                Lifecycle.Event.ON_PAUSE -> { kortvisning.onPause(); aktiv = false }
                Lifecycle.Event.ON_STOP -> { kortvisning.onStop(); startet = false }
                else -> Unit
            }
        }
        livscyklus.addObserver(iagttager)
        onDispose {
            livscyklus.removeObserver(iagttager)
            if (aktiv) kortvisning.onPause()
            if (startet) kortvisning.onStop()
            kortvisning.onDestroy()
        }
    }

    DisposableEffect(kortvisning) {
        var lysForsoegt = false
        kortvisning.addOnDidFailLoadingMapListener {
            // Det mørke kort kunne ikke hentes: prøv det lyse, og ellers prikkortet.
            val k = kort
            if (!lysForsoegt && k != null) {
                lysForsoegt = true
                k.setStyle(Style.Builder().fromUri(LYS_STIL)) { s -> forbered(s, groen, baggrund); stil = s }
            } else {
                fejl()
            }
        }
        kortvisning.getMapAsync { k ->
            k.uiSettings.apply {
                setAllGesturesEnabled(interaktiv)
                setRotateGesturesEnabled(false)
                setTiltGesturesEnabled(false)
                setCompassEnabled(interaktiv)
            }
            k.setMaxZoomPreference(18.0)
            if (interaktiv) {
                k.addOnMapClickListener { sted ->
                    val ramt = k.queryRenderedFeatures(k.projection.toScreenLocation(sted), ANSIGTER, PRIKKER)
                    val id = ramt.firstNotNullOfOrNull { it.getStringProperty("id") }
                    if (id != null) vaelg(id)
                    id != null
                }
            }
            kort = k
            k.setStyle(Style.Builder().fromUri(MOERK_STIL)) { s -> forbered(s, groen, baggrund); stil = s }
        }
        onDispose { }
    }

    // Logoet og (i)-knappen med kildeangivelsen skal kunne ses over panelet forneden.
    val k = kort
    LaunchedEffect(k, luftForneden) {
        if (k == null) return@LaunchedEffect
        val kant = (8 * taethed).roundToInt()
        val forneden = kant + (luftForneden.value * taethed).roundToInt()
        k.uiSettings.apply {
            setLogoGravity(Gravity.BOTTOM or Gravity.START)
            setLogoMargins(kant, 0, 0, forneden)
            setAttributionGravity(Gravity.BOTTOM or Gravity.END)
            setAttributionMargins(0, 0, kant, forneden)
        }
    }

    val s = stil
    LaunchedEffect(s, punkter) {
        if (s != null) tegnPunkter(s, punkter, taethed, groen, flade)
    }

    // Vis den valgte telefon, eller dem alle, med deres cirkler.
    val maal = punkter.filter { it.id == valgt }.ifEmpty { punkter }
    val udsnit = omraade(maal.map { it.placering })
    var flyttet by remember { mutableStateOf(false) }
    LaunchedEffect(k, s, udsnit, luftForoven, luftForneden) {
        if (k == null || s == null || udsnit == null) return@LaunchedEffect
        while (kortvisning.width == 0 || kortvisning.height == 0) delay(16)
        val kant = (24 * taethed).roundToInt()
        val graenser = LatLngBounds.from(udsnit.nord, udsnit.oest, udsnit.syd, udsnit.vest)
        val flyt = CameraUpdateFactory.newLatLngBounds(
            graenser,
            kant,
            kant + (luftForoven.value * taethed).roundToInt(),
            kant,
            kant + (luftForneden.value * taethed).roundToInt(),
        )
        if (flyttet) k.easeCamera(flyt, 700) else k.moveCamera(flyt)
        flyttet = true
    }

    AndroidView(factory = { kortvisning }, modifier = modifier)
}

/** Lagene til telefonerne: cirklen for nøjagtigheden, en lysende prik og barnets figur over prikken. */
private fun forbered(s: Style, groen: Int, baggrund: Int) {
    if (s.getSource(PUNKTER) != null) return
    s.addSource(GeoJsonSource(CIRKLER))
    s.addSource(GeoJsonSource(PUNKTER))
    s.addLayer(FillLayer("skaermro-cirkel", CIRKLER).withProperties(fillColor(groen), fillOpacity(0.14f)))
    s.addLayer(LineLayer("skaermro-cirkelkant", CIRKLER).withProperties(lineColor(groen), lineOpacity(0.7f), lineWidth(1.5f)))
    s.addLayer(CircleLayer("skaermro-gloed", PUNKTER).withProperties(circleRadius(16f), circleColor(groen), circleOpacity(0.3f), circleBlur(0.8f)))
    s.addLayer(
        CircleLayer(PRIKKER, PUNKTER).withProperties(
            circleRadius(6f), circleColor(groen), circleStrokeWidth(2.5f), circleStrokeColor(baggrund),
        ),
    )
    s.addLayer(
        SymbolLayer(ANSIGTER, PUNKTER).withProperties(
            iconImage(Expression.get("ikon")),
            iconAllowOverlap(true),
            iconIgnorePlacement(true),
            iconAnchor(Property.ICON_ANCHOR_BOTTOM),
            iconOffset(arrayOf(0f, -10f)),
        ),
    )
}

private fun tegnPunkter(s: Style, punkter: List<KortPunkt>, taethed: Float, groen: Int, flade: Int) {
    val prikker = punkter.map { p ->
        val ikon = "ansigt:" + p.emoji
        s.addImage(ikon, ansigt(p.emoji, taethed, groen, flade))
        Feature.fromGeometry(Point.fromLngLat(p.placering.lng, p.placering.lat)).apply {
            addStringProperty("id", p.id)
            addStringProperty("ikon", ikon)
        }
    }
    val cirkler = punkter.map { p ->
        val ring = cirkel(p.placering.lat, p.placering.lng, p.placering.noejagtighedMeter.toDouble())
            .map { (lat, lng) -> Point.fromLngLat(lng, lat) }
        Feature.fromGeometry(Polygon.fromLngLats(listOf(ring)))
    }
    s.getSourceAs<GeoJsonSource>(PUNKTER)?.setGeoJson(FeatureCollection.fromFeatures(prikker))
    s.getSourceAs<GeoJsonSource>(CIRKLER)?.setGeoJson(FeatureCollection.fromFeatures(cirkler))
}

/** Barnets figur i en rund ramme med en grøn kant, som billede til kortet. */
private fun ansigt(emoji: String, taethed: Float, ring: Int, flade: Int): Bitmap {
    val side = (40 * taethed).roundToInt()
    val billede = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
    val laerred = Canvas(billede)
    val midte = side / 2f
    val streg = 2.5f * taethed
    val maling = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = flade }
    laerred.drawCircle(midte, midte, midte - streg / 2, maling)
    maling.style = Paint.Style.STROKE
    maling.strokeWidth = streg
    maling.color = ring
    laerred.drawCircle(midte, midte, midte - streg / 2, maling)
    val tekst = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = side * 0.5f
        textAlign = Paint.Align.CENTER
    }
    laerred.drawText(emoji, midte, midte - (tekst.descent() + tekst.ascent()) / 2, tekst)
    return billede
}
