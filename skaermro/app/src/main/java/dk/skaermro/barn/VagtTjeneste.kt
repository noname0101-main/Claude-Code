package dk.skaermro.barn

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat
import dk.skaermro.Notifikationer
import dk.skaermro.logik.Afgoerelse
import dk.skaermro.logik.Grund
import dk.skaermro.logik.afgoer
import dk.skaermro.logik.snartBrugt
import dk.skaermro.model.HaendelsesType
import dk.skaermro.opsaetning.Lager
import dk.skaermro.sky.Sky
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Hjertet på barnets telefon. Android fortæller tjenesten, hver gang en ny app
 * kommer frem på skærmen. Er appen ikke tilladt lige nu, sender vi barnet til
 * startskærmen og viser spærreskærmen.
 *
 * Tjenesten lytter også efter nye regler fra forældrene og holder dermed appen
 * kørende i baggrunden, så længe den er slået til.
 */
class VagtTjeneste : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var lager: Lager
    private var altidTilladt: Set<String> = emptySet()
    private var nuvaerende: String? = null
    private var forbrug: Map<String, Long> = emptyMap()
    private var forbrugHentet = 0L
    private var sidstSpaerret = 0L
    private var lytter: Job? = null
    private var sidstePlaceringskommando: Long? = null

    private val nyApp = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
            altidTilladt = Telefon.altidTilladt(this@VagtTjeneste)
            StatusArbejder.nu(this@VagtTjeneste)
        }
    }

    override fun onServiceConnected() {
        lager = Lager(this)
        altidTilladt = Telefon.altidTilladt(this)
        ContextCompat.registerReceiver(
            this, nyApp,
            IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply { addDataScheme("package") },
            ContextCompat.RECEIVER_EXPORTED,
        )
        start()
        scope.launch {
            while (isActive) {
                delay(30_000)
                // Telefonen kan være blevet parret (igen), mens tjenesten kørte.
                if (lytter?.isActive != true) start()
                // Tjek også jævnligt, mens den samme app er åben, så en grænse slår til midt i en video.
                nuvaerende?.let { tjek(it, nytForbrug = true) }
            }
        }
    }

    private fun start() {
        if (lager.familieId == null) return
        Notifikationer.visAktiv(this, lager.barnNavn)
        lytTilForaeldrene()
        StatusArbejder.planlaeg(this)
        StatusArbejder.nu(this)
    }

    private fun lytTilForaeldrene() {
        val fid = lager.familieId ?: return
        val bid = lager.barnId ?: return
        if (!Sky.start(this)) return
        lytter?.cancel()
        lytter = scope.launch {
            Sky.lytTilMigSelv(fid, bid).collect { barn ->
                if (barn == null) {
                    if (Sky.erFjernet(fid, bid)) afbryd()
                    return@collect
                }
                lager.regler = barn.regler
                if (barn.navn != lager.barnNavn) {
                    lager.barnNavn = barn.navn
                    Notifikationer.visAktiv(this@VagtTjeneste, barn.navn)
                }
                val kommando = barn.placeringOenskes
                if (kommando != null && kommando != sidstePlaceringskommando) {
                    if (sidstePlaceringskommando != null || System.currentTimeMillis() - kommando < 10 * 60_000) {
                        StatusArbejder.nu(this@VagtTjeneste)
                    }
                    sidstePlaceringskommando = kommando
                }
                nuvaerende?.let { tjek(it, nytForbrug = false) }
            }
        }
    }

    /** Forælderen har fjernet telefonen. Så holder vi op med at spærre. */
    private fun afbryd() {
        lytter?.cancel()
        Barnetilstand.afbryd(this)
        nuvaerende = null
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pakke = event.packageName?.toString() ?: return
        if (pakke == packageName) {
            nuvaerende = pakke
            return
        }
        nuvaerende = pakke
        tjek(pakke, nytForbrug = false)
    }

    private fun tjek(pakke: String, nytForbrug: Boolean) {
        if (lager.familieId == null || pakke in altidTilladt) return
        val nu = System.currentTimeMillis()
        if (nytForbrug || nu - forbrugHentet > 10_000) {
            forbrug = Telefon.forbrugIDag(this)
            forbrugHentet = nu
        }
        val svar = afgoer(pakke, LocalDateTime.now(), nu, forbrug, lager.regler, altidTilladt)
        if (svar is Afgoerelse.Spaerret) spaer(pakke, svar) else advar(pakke)
    }

    /** Sig til barnet, når der er 5 minutter tilbage, så det ikke kommer bag på det. */
    private fun advar(pakke: String) {
        val idag = LocalDate.now()
        val (hvad, minutter) = snartBrugt(pakke, idag, forbrug, lager.regler, altidTilladt) ?: return
        val noegle = "$idag|advarsel|$hvad"
        if (lager.erMeldt(noegle)) return
        lager.meld(noegle, idag.toString())
        val tid = if (minutter == 1) "1 minut" else "$minutter minutter"
        val tekst = if (hvad == "dagen") {
            "Du har $tid skærmtid tilbage i dag."
        } else {
            "Du har $tid tilbage i ${Telefon.appNavn(this, pakke)} i dag."
        }
        Notifikationer.paamindelse(this, "Snart slut for i dag", tekst)
    }

    private fun spaer(pakke: String, svar: Afgoerelse.Spaerret) {
        val nu = System.currentTimeMillis()
        if (nu - sidstSpaerret < 800) return
        sidstSpaerret = nu
        val navn = Telefon.appNavn(this, pakke)
        performGlobalAction(GLOBAL_ACTION_HOME)
        startActivity(SpaerreAktivitet.intent(this, pakke, navn, svar.grund, svar.til))
        meldGraense(pakke, navn, svar.grund)
    }

    /** Fortæl forældrene én gang om dagen pr. app, når en grænse er nået. */
    private fun meldGraense(pakke: String, navn: String, grund: Grund) {
        if (grund != Grund.APP_GRAENSE && grund != Grund.DAGLIG_GRAENSE) return
        val dag = LocalDate.now().toString()
        val noegle = if (grund == Grund.DAGLIG_GRAENSE) "$dag|dagen" else "$dag|$pakke"
        if (lager.erMeldt(noegle)) return
        lager.meld(noegle, dag)
        val barn = lager.barnNavn ?: "Barnet"
        val tekst = if (grund == Grund.DAGLIG_GRAENSE) "$barn har brugt al dagens skærmtid." else "$barn har brugt al tiden i $navn i dag."
        val fid = lager.familieId ?: return
        val bid = lager.barnId ?: return
        scope.launch { runCatching { Sky.skrivHaendelse(fid, bid, HaendelsesType.GRAENSE_NAAET, tekst) } }
    }

    override fun onInterrupt() {}

    override fun onUnbind(intent: Intent?): Boolean {
        // Tjenesten er slået fra i indstillingerne. Statusarbejderen fortæller forældrene det.
        StatusArbejder.nu(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(nyApp) }
        scope.cancel()
        super.onDestroy()
    }
}
