package dk.skaermro.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dk.skaermro.Aabning
import dk.skaermro.foraelder.ForaelderVM
import dk.skaermro.foraelder.appensSha1
import dk.skaermro.logik.erPaaPause
import dk.skaermro.logik.medPause
import dk.skaermro.model.Placering
import dk.skaermro.opsaetning.indbyggetKonfig
import kotlinx.coroutines.delay
import java.time.ZonedDateTime

/** Forælderens app: opsætning → login → familie → børn. */
@Composable
fun ForaelderApp(onTilbage: () -> Unit, onBarn: () -> Unit = onTilbage, vm: ForaelderVM = viewModel()) {
    val t by vm.tilstand.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    // Appernes logoer hentes fra familiens Firebase, når familien er kendt.
    val fid = t.familie?.id
    val ikoner = remember(fid) { fid?.let { FamiliensIkoner(ctx, it) } }
    CompositionLocalProvider(LocalIkonKilde provides ikoner) { ForaelderIndhold(onTilbage, onBarn, vm) }
}

@Composable
private fun ForaelderIndhold(onTilbage: () -> Unit, onBarn: () -> Unit, vm: ForaelderVM) {
    val t by vm.tilstand.collectAsStateWithLifecycle()
    val parring by vm.parring.collectAsStateWithLifecycle()
    val haendelser by vm.haendelser.collectAsStateWithLifecycle()
    val beskedValg by vm.beskedValg.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val nuMs by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(30_000)
            value = System.currentTimeMillis()
        }
    }

    val vaelgFil = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.importerFil(uri)
    }

    val konfig = t.konfig
    if (konfig == null) {
        BackHandler(onBack = onTilbage)
        OpsaetningSkaerm(
            sha1 = remember { appensSha1(ctx) },
            arbejder = t.arbejder,
            fejl = t.fejl,
            onVaelgFil = { vaelgFil.launch(arrayOf("application/json", "application/octet-stream", "text/plain", "*/*")) },
            onScan = { vm.scanKonfig(ctx) },
            onKopier = { titel, tekst -> kopier(ctx, titel, tekst) },
            onKopierRegler = { kopierRegler(ctx) },
            onLukFejl = vm::lukFejl,
            onTilbage = onTilbage,
        )
        return
    }

    // Er projektet bygget ind i appen, er der ikke noget at glemme.
    val indbygget = remember { indbyggetKonfig(ctx) }
    val onGlem: (() -> Unit)? = if (konfig == indbygget) null else ({ vm.glemOpsaetning() })

    val bruger = t.bruger
    if (bruger == null) {
        BackHandler(enabled = t.sms == null, onBack = onTilbage)
        LoginSkaerm(
            projekt = konfig.projektId,
            arbejder = t.arbejder,
            fejl = t.fejl,
            besked = t.besked,
            sms = t.sms,
            h = remember(vm) {
                LoginHandlinger(
                    google = { vm.logInd(ctx) },
                    emailLogInd = vm::logIndEmail,
                    emailOpret = vm::opretEmail,
                    glemtAdgangskode = vm::nulstilAdgangskode,
                    sendSms = { nummer, navn -> vm.sendSms(ctx, nummer, navn) },
                    bekraeftSms = vm::bekraeftSms,
                    gensendSms = { vm.gensendSms(ctx) },
                    annullerSms = vm::annullerSms,
                    lukFejl = vm::lukFejl,
                    lukBesked = vm::lukBesked,
                )
            },
            onGlem = onGlem,
            onTilbage = onTilbage,
            onBarn = onBarn,
        )
        return
    }

    val familie = t.familie
    if (familie == null) {
        if (!t.hentet) {
            val fejl = t.fejl
            if (fejl != null) {
                IndlaesFejlSkaerm(fejl, t.arbejder, onProevIgen = { vm.hentFamilie() }, onLogUd = { vm.logUd() })
            } else {
                Indlaeser()
            }
        } else {
            FamilieStartSkaerm(
                bruger, t.invitationer, t.arbejder, t.fejl, vm::opretFamilie, vm::tagImod, vm::lukFejl, vm::logUd,
                besked = t.besked,
                onLukBesked = vm::lukBesked,
                onTjekEmail = vm::tjekEmail,
                onSendIgen = vm::sendBekraeftelseIgen,
            )
        }
        return
    }

    BedOmNotifikationer()

    var skaerm by rememberSaveable { mutableStateOf("boern") }
    var valgtId by rememberSaveable { mutableStateOf<String?>(null) }
    // Kortet over hele skærmen: barnets id, "" for alle børn og null, når det er lukket.
    var kortFor by rememberSaveable { mutableStateOf<String?>(null) }
    var kortOpdater by rememberSaveable { mutableStateOf(false) }
    var nytBarn by rememberSaveable { mutableStateOf(false) }
    val beskedStatus = rememberBeskedStatus()

    // Åbnet fra en besked om et barn: vis barnets side, når børnene er hentet.
    val aabnBarn by Aabning.barn.collectAsStateWithLifecycle()
    LaunchedEffect(aabnBarn, t.boern) {
        val id = aabnBarn ?: return@LaunchedEffect
        if (t.boern.any { it.id == id }) {
            valgtId = id
            kortFor = null
            skaerm = "boern"
            Aabning.barn.value = null
        }
    }

    val p = parring
    if (p != null) {
        BackHandler { vm.lukParring() }
        val barnet = t.boern.firstOrNull { it.id == p.barnId }
        // Vent på, at barnet først står som ikke forbundet, så en gammel telefon ikke tæller.
        var saaUforbundet by remember(p.qr) { mutableStateOf(false) }
        LaunchedEffect(barnet?.parret) { if (barnet?.parret != true) saaUforbundet = true }
        ParringSkaermForaelder(p, forbundet = saaUforbundet && barnet?.parret == true, onLuk = vm::lukParring)
        return
    }

    val valgt = t.boern.firstOrNull { it.id == valgtId }
    LaunchedEffect(valgt?.id) { vm.lytTilHaendelser(valgt) }

    // Skærmene glider ind fra højre, når man går et skridt længere ind, og tilbage igen.
    val side = when {
        kortFor != null -> "kort"
        skaerm == "indstillinger" -> "indstillinger"
        valgt != null -> "barn:" + valgt.id
        else -> "boern"
    }
    // Hvor dybt inde en skærm er: forsiden, så barnet eller indstillingerne, så kortet.
    fun dybde(s: String) = when (s) {
        "boern" -> 0
        "kort" -> 2
        else -> 1
    }
    AnimatedContent(
        side,
        transitionSpec = {
            val frem = dybde(targetState) > dybde(initialState)
            val ind = slideInHorizontally(tween(320)) { if (frem) it / 6 else -it / 6 } + fadeIn(tween(220, delayMillis = 60))
            val ud = slideOutHorizontally(tween(320)) { if (frem) -it / 6 else it / 6 } + fadeOut(tween(120))
            (ind togetherWith ud).using(SizeTransform(clip = false))
        },
        label = "side",
    ) { s ->
        val barnet = if (s.startsWith("barn:")) t.boern.firstOrNull { it.id == s.removePrefix("barn:") } else null
        when {
            s == "kort" -> {
                BackHandler { kortFor = null }
                KortSkaerm(
                    boern = t.boern,
                    valgtId = kortFor?.ifEmpty { null },
                    nuMs = nuMs,
                    opdaterNu = kortOpdater,
                    onVaelg = { kortFor = it; kortOpdater = false },
                    onOpdater = { vm.bedOmPlacering(it) },
                    onRute = { b -> b.placering?.let { rutevejledning(ctx, it) } },
                    onTilbage = { kortFor = null },
                )
            }
            s == "indstillinger" -> {
                BackHandler { skaerm = "boern" }
                IndstillingerSkaerm(
                    familie = familie,
                    bruger = bruger,
                    projekt = konfig.projektId,
                    konfigQr = remember(konfig) { vm.konfigQr() },
                    arbejder = t.arbejder,
                    fejl = t.fejl,
                    onInviter = vm::inviter,
                    onFjernInvitation = vm::fjernInvitation,
                    onKopierRegler = { kopierRegler(ctx) },
                    onLogUd = vm::logUd,
                    onGlem = onGlem,
                    onLukFejl = vm::lukFejl,
                    onTilbage = { skaerm = "boern" },
                    beskeder = {
                        BeskederGruppe(
                            straks = beskedValg.straks,
                            status = beskedStatus,
                            onStraks = vm::beskederStraks,
                            onNotifikationer = { aabnNotifikationsIndstillinger(ctx) },
                            onBatteri = { bedOmBaggrund(ctx) },
                        )
                    },
                )
            }
            barnet != null -> {
                BackHandler { valgtId = null }
                BarnDetalje(
                    barn = barnet,
                    haendelser = haendelser,
                    nuMs = nuMs,
                    fejl = t.fejl,
                    onRegler = { vm.gemRegler(barnet, it) },
                    onOpdaterPlacering = { vm.bedOmPlacering(barnet) },
                    onVisKort = { opdater -> kortFor = barnet.id; kortOpdater = opdater },
                    onNyParring = { vm.nyParring(barnet) },
                    onOmdoeb = { navn, emoji -> vm.omdoeb(barnet, navn, emoji) },
                    onFjern = { vm.fjernBarn(barnet); valgtId = null },
                    onLukFejl = vm::lukFejl,
                    onTilbage = { valgtId = null },
                    onKopierRegler = { kopierRegler(ctx) },
                    onSvar = { anmodninger, svar, regler -> vm.svar(barnet, anmodninger, svar, regler) },
                )
            }
            s.startsWith("barn:") -> Box(Modifier.fillMaxSize())
            else -> {
                BoernSkaerm(
                    boern = t.boern,
                    nuMs = nuMs,
                    arbejder = t.arbejder,
                    fejl = t.fejl,
                    onBarn = { valgtId = it.id },
                    onTilfoej = { nytBarn = true },
                    onIndstillinger = { skaerm = "indstillinger" },
                    onLukFejl = vm::lukFejl,
                    onPause = { minutter ->
                        val nu = ZonedDateTime.now()
                        t.boern.filter { it.parret }.forEach { vm.gemRegler(it, it.regler.medPause(minutter, nu)) }
                    },
                    onStopPause = {
                        val nu = System.currentTimeMillis()
                        t.boern.filter { erPaaPause(it.regler, nu) }.forEach { vm.gemRegler(it, it.regler.copy(pauseTil = null)) }
                    },
                    onVisKort = { b -> kortFor = b?.id ?: ""; kortOpdater = false },
                    banner = beskedProblem(beskedStatus, beskedValg.straks, beskedValg.batteriAfvist)?.let { problem ->
                        {
                            BeskedBanner(
                                problem,
                                onRet = {
                                    when (problem) {
                                        BeskedProblem.NOTIFIKATIONER -> aabnNotifikationsIndstillinger(ctx)
                                        BeskedProblem.BATTERI -> bedOmBaggrund(ctx)
                                    }
                                },
                                onIkkeNu = vm::afvisBatteri,
                            )
                        }
                    },
                )
            }
        }
    }

    if (nytBarn) {
        BarnDialog("Tilføj barn", "Næste", onGem = { navn, emoji -> vm.opretBarn(navn, emoji) }, onLuk = { nytBarn = false })
    }
}

/** Forælderen skal kunne få besked, når et barn beder om mere tid. */
@Composable
private fun BedOmNotifikationer() {
    if (Build.VERSION.SDK_INT < 33) return
    val ctx = LocalContext.current
    val spoerg = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    var spurgt by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!spurgt && ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            spurgt = true
            spoerg.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

private fun kopier(ctx: Context, titel: String, tekst: String) {
    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(titel, tekst))
    // Fra Android 13 viser telefonen selv, at noget er kopieret.
    if (Build.VERSION.SDK_INT < 33) Toast.makeText(ctx, "$titel er kopieret", Toast.LENGTH_SHORT).show()
}

private fun kopierRegler(ctx: Context) {
    val regler = ctx.assets.open("firestore.rules").bufferedReader().use { it.readText() }
    kopier(ctx, "Sikkerhedsreglerne", regler)
}

/** Rutevejledning til stedet i Google Maps, eller i browseren, hvis Google Maps ikke er på telefonen. */
private fun rutevejledning(ctx: Context, p: Placering) {
    val rute = Uri.parse("https://www.google.com/maps/dir/?api=1&destination=${p.lat},${p.lng}")
    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, rute)) }
}
