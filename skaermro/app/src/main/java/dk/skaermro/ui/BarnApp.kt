package dk.skaermro.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Accessibility
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.QueryStats
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import dk.skaermro.barn.Barnetilstand
import dk.skaermro.barn.StatusArbejder
import dk.skaermro.barn.Telefon
import dk.skaermro.logik.appMinutterTilbage
import dk.skaermro.logik.erSengetid
import dk.skaermro.logik.minutterTilbage
import dk.skaermro.model.AppBrug
import dk.skaermro.model.Beskyttelse
import dk.skaermro.model.HaendelsesType
import dk.skaermro.model.Regler
import dk.skaermro.opsaetning.KonfigFejl
import dk.skaermro.opsaetning.Lager
import dk.skaermro.opsaetning.QrIndhold
import dk.skaermro.sky.Sky
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalTime

data class BarnTilstand(
    val parret: Boolean = false,
    val navn: String = "",
    val regler: Regler = Regler(),
    val brugtMinutter: Int = 0,
    val apps: List<AppBrug> = emptyList(),
    val forbrug: Map<String, Long> = emptyMap(),
    /** Skærmtid for de seneste dage ("2026-12-03" → 95), uden i dag. */
    val uge: Map<String, Int> = emptyMap(),
    val beskyttelse: Beskyttelse = Beskyttelse(),
    val batteriFri: Boolean = false,
    val arbejder: Boolean = false,
    val fejl: String? = null,
)

class BarnVM(app: Application) : AndroidViewModel(app) {

    private val lager = Lager(app)
    private val _t = MutableStateFlow(BarnTilstand())
    val tilstand: StateFlow<BarnTilstand> = _t.asStateFlow()

    init {
        opdater()
    }

    /** Læser forbrug, regler og tilladelser igen, fx når skærmen kommer frem. */
    fun opdater() {
        val ctx = getApplication<Application>()
        viewModelScope.launch {
            val ny = withContext(Dispatchers.Default) {
                val altid = Telefon.altidTilladt(ctx)
                val forbrug = Telefon.forbrugIDag(ctx).filterKeys { it !in altid }
                BarnTilstand(
                    parret = lager.familieId != null,
                    navn = lager.barnNavn ?: "",
                    regler = lager.regler,
                    brugtMinutter = (forbrug.values.sum() / 60_000).toInt(),
                    apps = forbrug.entries.sortedByDescending { it.value }
                        .map { AppBrug(it.key, Telefon.appNavn(ctx, it.key), (it.value / 60_000).toInt()) }
                        .filter { it.minutter > 0 },
                    forbrug = forbrug,
                    uge = if (lager.familieId != null) Telefon.tidligereDage(ctx, lager, altid) else emptyMap(),
                    beskyttelse = Telefon.beskyttelse(ctx),
                    batteriFri = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName),
                )
            }
            _t.update { ny.copy(arbejder = it.arbejder, fejl = it.fejl) }
        }
    }

    fun scan(ctx: Context) {
        val valg = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).enableAutoZoom().build()
        viewModelScope.launch {
            _t.update { it.copy(arbejder = true, fejl = null) }
            try {
                val tekst = GmsBarcodeScanning.getClient(ctx, valg).startScan().await()?.rawValue
                if (tekst != null) {
                    Barnetilstand.par(getApplication(), QrIndhold.fraTekst(tekst))
                    opdater()
                }
            } catch (e: KonfigFejl) {
                _t.update { it.copy(fejl = e.message) }
            } catch (e: Exception) {
                if (e !is kotlinx.coroutines.CancellationException) {
                    _t.update { it.copy(fejl = "Det gik ikke: ${e.message ?: e.javaClass.simpleName}") }
                }
            } finally {
                _t.update { it.copy(arbejder = false) }
            }
        }
    }

    suspend fun bedOmTid(): Boolean {
        val fid = lager.familieId ?: return false
        val bid = lager.barnId ?: return false
        if (!Sky.start(getApplication())) return false
        return runCatching {
            Sky.skrivHaendelse(fid, bid, HaendelsesType.ANMODNING, "${lager.barnNavn ?: "Barnet"} beder om mere tid.")
        }.isSuccess
    }

    fun tilladelserFaerdige() {
        StatusArbejder.nu(getApplication())
    }
}

@Composable
fun BarnApp(onTilbage: () -> Unit, vm: BarnVM = viewModel()) {
    val t by vm.tilstand.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    var visTilladelser by rememberSaveable { mutableStateOf(false) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.opdater() }

    if (!t.parret) {
        ParringSkaerm(t.arbejder, t.fejl, onScan = { vm.scan(ctx) }, onTilbage = onTilbage)
        return
    }

    val noedvendigeMangler = !t.beskyttelse.virker || !t.beskyttelse.administrator
    if (visTilladelser || noedvendigeMangler) {
        TilladelserSkaerm(
            navn = t.navn,
            trin = tilladelsestrin(ctx, t),
            onFaerdig = {
                visTilladelser = false
                vm.tilladelserFaerdige()
            },
        )
        return
    }

    val idag = LocalDate.now()
    val ikoner = remember { TelefonensIkoner(ctx) }
    CompositionLocalProvider(LocalIkonKilde provides ikoner) { BarnHjem(
        navn = t.navn,
        regler = t.regler,
        brugtMinutter = t.brugtMinutter,
        tilbageMinutter = minutterTilbage(t.regler, idag, t.brugtMinutter * 60_000L),
        apps = t.apps,
        appTilbage = t.regler.appGraenser.keys.associateWith { p ->
            appMinutterTilbage(t.regler, p, idag, t.forbrug[p] ?: 0) ?: 0
        },
        sengetidNu = erSengetid(t.regler, LocalTime.now()),
        mangler = t.beskyttelse.mangler,
        onTilladelser = { visTilladelser = true },
        onBedOmTid = { vm.bedOmTid() },
        idag = idag,
        uge = t.uge,
    ) }
}

@SuppressLint("BatteryLife")
@Composable
private fun tilladelsestrin(ctx: Context, t: BarnTilstand): List<Trin> {
    val notifikationer = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val baggrundsplacering = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val placering = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { svar ->
        if (svar.values.any { it } && Build.VERSION.SDK_INT >= 29 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_BACKGROUND_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) {
            baggrundsplacering.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        }
    }
    val pakkeUri = Uri.fromParts("package", ctx.packageName, null)
    fun aabn(intent: Intent) = runCatching { ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }

    return listOf(
        Trin(
            "Brugsadgang",
            "Så Skærmro kan se, hvor lang tid der bruges i hver app. Find Skærmro på listen, og slå \"Tillad adgang\" til.",
            t.beskyttelse.brugsadgang, "Åbn brugsadgang", true,
            onAabn = { aabn(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) },
            ikon = Icons.Rounded.QueryStats,
        ),
        Trin(
            "Tilgængelighed",
            "Så Skærmro kan spærre apps. Vælg \"Installerede apps\" eller \"Downloadede apps\" → Skærmro → slå til. " +
                "Står der \"Begrænset indstilling\", så tryk på knappen \"Tillad begrænsede indstillinger\" først.",
            t.beskyttelse.tilgaengelighed, "Åbn tilgængelighed", true,
            onAabn = { aabn(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
            ekstra = if (Build.VERSION.SDK_INT >= 33) {
                "Tillad begrænsede indstillinger" to { aabn(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pakkeUri)) }
            } else null,
            ikon = Icons.Rounded.Accessibility,
        ),
        Trin(
            "Beskyttelse mod afinstallation",
            "Så Skærmro ikke kan slettes uden videre. Slås den fra, får forældrene besked.",
            t.beskyttelse.administrator, "Slå beskyttelse til", true,
            onAabn = {
                aabn(
                    Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                        .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, Telefon.adminKomponent(ctx))
                        .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, "Så Skærmro ikke kan afinstalleres uden at dine forældre får besked."),
                )
            },
            ikon = Icons.Rounded.Shield,
        ),
        Trin(
            "Notifikationer",
            "Så der altid står i toppen af skærmen, at Skærmro er slået til.",
            t.beskyttelse.notifikationer, "Tillad notifikationer", false,
            onAabn = {
                if (Build.VERSION.SDK_INT >= 33) notifikationer.launch(Manifest.permission.POST_NOTIFICATIONS)
                else aabn(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
            },
            ikon = Icons.Rounded.Notifications,
        ),
        Trin(
            "Placering",
            if (t.beskyttelse.placering && !Telefon.harPraecisPlacering(ctx)) {
                "Skærmro må kun se omtrent, hvor telefonen er. Tryk på knappen, og vælg \"Præcis\", så forældrene kan se det præcise sted."
            } else {
                "Så forældrene kan se præcis, hvor telefonen er. Vælg \"Præcis\" og \"Tillad altid\", så det også virker, når Skærmro ikke er åben."
            },
            t.beskyttelse.placering && Telefon.harPraecisPlacering(ctx), "Tillad placering", false,
            onAabn = {
                if (Telefon.harPraecisPlacering(ctx) && Build.VERSION.SDK_INT >= 29) {
                    baggrundsplacering.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                } else {
                    // Har telefonen kun omtrentlig placering, spørger Android nu, om den må blive præcis.
                    placering.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                }
            },
            ikon = Icons.Rounded.LocationOn,
        ),
        Trin(
            "Kør i baggrunden",
            "Så telefonen ikke lukker Skærmro for at spare strøm.",
            t.batteriFri, "Tillad", false,
            onAabn = { aabn(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pakkeUri)) },
            ikon = Icons.Rounded.BatteryFull,
        ),
    )
}
