package dk.skaermro.foraelder

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import dk.skaermro.model.Barn
import dk.skaermro.model.Familie
import dk.skaermro.model.Haendelse
import dk.skaermro.model.Regler
import dk.skaermro.opsaetning.FirebaseKonfig
import dk.skaermro.opsaetning.KonfigFejl
import dk.skaermro.opsaetning.Lager
import dk.skaermro.opsaetning.QrIndhold
import dk.skaermro.opsaetning.Rolle
import dk.skaermro.opsaetning.laesGoogleServices
import dk.skaermro.sky.GoogleLogin
import dk.skaermro.sky.Sky
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

data class Bruger(val uid: String, val navn: String, val email: String?)

/** En QR-kode, der venter på at blive scannet af barnets telefon. */
data class Parring(val barnId: String, val navn: String, val qr: String, val udloeber: Long)

data class ForaelderTilstand(
    val konfig: FirebaseKonfig? = null,
    val bruger: Bruger? = null,
    /** Familien og invitationerne er hentet. */
    val hentet: Boolean = false,
    val familie: Familie? = null,
    val invitationer: List<Familie> = emptyList(),
    val boern: List<Barn> = emptyList(),
    val arbejder: Boolean = false,
    val fejl: String? = null,
)

class ForaelderVM(app: Application) : AndroidViewModel(app) {

    private val lager = Lager(app)
    private val _t = MutableStateFlow(ForaelderTilstand(konfig = lager.konfig))
    val tilstand: StateFlow<ForaelderTilstand> = _t.asStateFlow()

    private val _haendelser = MutableStateFlow<List<Haendelse>>(emptyList())
    val haendelser: StateFlow<List<Haendelse>> = _haendelser.asStateFlow()

    private val _parring = MutableStateFlow<Parring?>(null)
    val parring: StateFlow<Parring?> = _parring.asStateFlow()

    private var familieLytter: Job? = null
    private var haendelsesLytter: Job? = null

    init {
        if (Sky.start(app)) {
            Sky.bruger?.takeIf { !it.isAnonymous }?.let { b ->
                _t.update { it.copy(bruger = Bruger(b.uid, b.displayName ?: b.email ?: "Forælder", b.email)) }
                hentFamilie()
            }
        }
    }

    fun lukFejl() = _t.update { it.copy(fejl = null) }

    // ---------------- Opsætning ----------------

    fun importerFil(uri: Uri) = udfoer {
        val ctx = getApplication<Application>()
        val tekst = withContext(Dispatchers.IO) {
            ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }
        } ?: throw KonfigFejl("Filen kunne ikke åbnes.")
        brugKonfig(laesGoogleServices(tekst, ctx.packageName))
    }

    /** Scanner opsætningen fra den anden forælders telefon. */
    fun scanKonfig(ctx: Context) = udfoer {
        val tekst = scan(ctx) ?: return@udfoer
        val qr = QrIndhold.fraTekst(tekst)
        if (qr.erParring) throw KonfigFejl("Det er en QR-kode til et barns telefon. Scan den på barnets telefon i stedet.")
        brugKonfig(qr.konfig)
    }

    private fun brugKonfig(konfig: FirebaseKonfig) {
        Sky.start(getApplication(), konfig)
        lager.konfig = konfig
        lager.rolle = Rolle.FORAELDER
        HaendelsesArbejder.planlaeg(getApplication())
        _t.update { it.copy(konfig = konfig) }
    }

    /** QR-koden, den anden forælder kan scanne for at få samme opsætning. */
    fun konfigQr(): String? = lager.konfig?.let { QrIndhold(konfig = it).tilTekst() }

    // ---------------- Login ----------------

    fun logInd(aktivitet: Context) = udfoer {
        val konfig = _t.value.konfig ?: return@udfoer
        val klient = konfig.webKlientId ?: throw KonfigFejl(
            "Google-login er ikke slået til i Firebase endnu. Slå Google til under Authentication → Sign-in method, " +
                "hent google-services.json igen, og vælg den nye fil.",
        )
        Sky.start(getApplication(), konfig)
        if (!GoogleLogin.logInd(aktivitet, klient)) return@udfoer
        val b = Sky.bruger ?: return@udfoer
        _t.update { it.copy(bruger = Bruger(b.uid, b.displayName ?: b.email ?: "Forælder", b.email)) }
        hentFamilie()
    }

    fun logUd() = udfoer {
        stopLyttere()
        GoogleLogin.logUd(getApplication())
        _t.update { ForaelderTilstand(konfig = it.konfig) }
    }

    /** Glemmer Firebase-opsætningen helt, fx for at bruge et andet projekt. */
    fun glemOpsaetning() = udfoer {
        stopLyttere()
        if (Sky.erStartet) GoogleLogin.logUd(getApplication())
        HaendelsesArbejder.stop(getApplication())
        lager.glemAlt()
        _t.value = ForaelderTilstand()
    }

    // ---------------- Familien ----------------

    fun hentFamilie() = udfoer {
        val familier = Sky.mineFamilier().sortedBy { it.navn }
        val invitationer = runCatching { Sky.invitationer() }.getOrDefault(emptyList())
        _t.update { it.copy(hentet = true, familie = familier.firstOrNull(), invitationer = invitationer) }
        familier.firstOrNull()?.let { lyt(it.id) }
    }

    private fun lyt(fid: String) {
        familieLytter?.cancel()
        familieLytter = viewModelScope.launch {
            launch {
                Sky.lytTilFamilie(fid)
                    .catch { e -> _t.update { it.copy(fejl = fejltekst(e)) } }
                    .collect { f -> _t.update { it.copy(familie = f) } }
            }
            launch {
                Sky.lytTilBoern(fid)
                    .catch { e -> _t.update { it.copy(fejl = fejltekst(e)) } }
                    .collect { b -> _t.update { it.copy(boern = b) } }
            }
        }
    }

    private fun stopLyttere() {
        familieLytter?.cancel()
        haendelsesLytter?.cancel()
        _haendelser.value = emptyList()
    }

    fun opretFamilie(navn: String) = udfoer {
        Sky.opretFamilie(navn.trim().ifBlank { "Familien" })
        hentFamilie()
    }

    fun tagImod(fid: String) = udfoer {
        Sky.tagImodInvitation(fid)
        hentFamilie()
    }

    fun inviter(email: String) = udfoer {
        val fid = _t.value.familie?.id ?: return@udfoer
        val e = email.trim().lowercase()
        if (!Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$").matches(e)) throw KonfigFejl("Det ligner ikke en e-mailadresse.")
        Sky.inviter(fid, e)
    }

    fun fjernInvitation(email: String) = udfoer {
        val fid = _t.value.familie?.id ?: return@udfoer
        Sky.fjernInvitation(fid, email)
    }

    // ---------------- Børn ----------------

    fun opretBarn(navn: String, emoji: String) = udfoer {
        val f = _t.value.familie ?: return@udfoer
        val konfig = _t.value.konfig ?: return@udfoer
        val (bid, kode) = Sky.opretBarn(f.id, navn.trim(), emoji)
        visParring(f.id, bid, navn.trim(), kode, konfig)
    }

    fun nyParring(barn: Barn) = udfoer {
        val f = _t.value.familie ?: return@udfoer
        val konfig = _t.value.konfig ?: return@udfoer
        val kode = Sky.nyParring(f.id, barn.id)
        visParring(f.id, barn.id, barn.navn, kode, konfig)
    }

    private fun visParring(fid: String, bid: String, navn: String, kode: String, konfig: FirebaseKonfig) {
        // Barnets telefon skal ikke kunne logge ind som forælder, så den får ikke web-klient-id'et.
        val qr = QrIndhold(konfig = konfig.copy(webKlientId = null), familieId = fid, barnId = bid, kode = kode).tilTekst()
        _parring.value = Parring(bid, navn, qr, System.currentTimeMillis() + Sky.PARRING_MINUTTER * 60_000L)
    }

    fun lukParring() {
        _parring.value = null
    }

    fun gemRegler(barn: Barn, regler: Regler) = udfoer(visArbejde = false) {
        val f = _t.value.familie ?: return@udfoer
        // Vis ændringen med det samme; Firestore sender den rigtige værdi lige bagefter.
        _t.update { t -> t.copy(boern = t.boern.map { if (it.id == barn.id) it.copy(regler = regler) else it }) }
        Sky.gemRegler(f.id, barn.id, regler)
    }

    fun omdoeb(barn: Barn, navn: String, emoji: String) = udfoer {
        val f = _t.value.familie ?: return@udfoer
        Sky.omdoebBarn(f.id, barn.id, navn.trim(), emoji)
    }

    fun bedOmPlacering(barn: Barn) = udfoer(visArbejde = false) {
        val f = _t.value.familie ?: return@udfoer
        Sky.bedOmPlacering(f.id, barn.id)
    }

    fun fjernBarn(barn: Barn) = udfoer {
        val f = _t.value.familie ?: return@udfoer
        Sky.fjernBarn(f.id, barn.id)
    }

    fun lytTilHaendelser(barn: Barn?) {
        haendelsesLytter?.cancel()
        _haendelser.value = emptyList()
        val f = _t.value.familie ?: return
        if (barn == null) return
        haendelsesLytter = viewModelScope.launch {
            Sky.lytTilHaendelser(f.id, barn.id)
                .catch { e -> _t.update { it.copy(fejl = fejltekst(e)) } }
                .collect { _haendelser.value = it }
        }
    }

    // ---------------- Hjælpere ----------------

    private suspend fun scan(ctx: Context): String? {
        val valg = GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).enableAutoZoom().build()
        return GmsBarcodeScanning.getClient(ctx, valg).startScan().await()?.rawValue
    }

    private fun udfoer(visArbejde: Boolean = true, blok: suspend () -> Unit) {
        viewModelScope.launch {
            if (visArbejde) _t.update { it.copy(arbejder = true, fejl = null) }
            try {
                blok()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _t.update { it.copy(fejl = fejltekst(e)) }
            } finally {
                if (visArbejde) _t.update { it.copy(arbejder = false) }
            }
        }
    }

    override fun onCleared() {
        stopLyttere()
    }
}

/** Gør Firebases fejl forståelige. */
fun fejltekst(e: Throwable): String = when {
    e is KonfigFejl || e is GoogleLogin.LoginFejl -> e.message ?: "Der skete en fejl."
    e is FirebaseFirestoreException -> when (e.code) {
        FirebaseFirestoreException.Code.PERMISSION_DENIED ->
            "Firebase afviste adgang. Har du indsat sikkerhedsreglerne fra vejledningen under Firestore → Regler?"
        FirebaseFirestoreException.Code.NOT_FOUND ->
            if (e.message?.contains("database", ignoreCase = true) == true) {
                "Firestore-databasen findes ikke endnu. Opret den i Firebase-konsollen (Firestore Database → Opret database)."
            } else {
                "Det findes ikke længere. Måske har den anden forælder slettet det."
            }
        FirebaseFirestoreException.Code.UNAVAILABLE -> "Ingen forbindelse til Firebase. Er telefonen på nettet?"
        else -> "Firebase-fejl: ${e.message}"
    }
    e.javaClass.simpleName.contains("MlKit") -> "QR-scanneren virker ikke på denne telefon: ${e.message}"
    else -> "Det gik ikke: ${e.message ?: e.javaClass.simpleName}"
}
