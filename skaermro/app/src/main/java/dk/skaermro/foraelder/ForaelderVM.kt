package dk.skaermro.foraelder

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.PhoneAuthProvider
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
import dk.skaermro.opsaetning.aktuelKonfig
import dk.skaermro.opsaetning.indbyggetKonfig
import dk.skaermro.opsaetning.laesGoogleServices
import dk.skaermro.logik.erEmail
import dk.skaermro.logik.invitationsadresse
import dk.skaermro.logik.normaliserTelefon
import dk.skaermro.sky.EmailLogin
import dk.skaermro.sky.GoogleLogin
import dk.skaermro.sky.LoginFejl
import dk.skaermro.sky.Sky
import dk.skaermro.sky.TelefonLogin
import dk.skaermro.sky.saetNavn
import dk.skaermro.ui.Logoer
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

data class Bruger(
    val uid: String,
    val navn: String,
    val email: String?,
    val telefon: String? = null,
    /** Er e-mailen bekræftet? Google-konti er altid bekræftede. */
    val emailBekraeftet: Boolean = true,
)

/** Login med telefonnummer: SMS'en er sendt (eller ved at blive det) til [nummer]. */
data class SmsVenter(val nummer: String, val sendt: Boolean = false)

/** Forælderens valg om beskeder fra børnene. */
data class BeskedValg(val straks: Boolean = true, val batteriAfvist: Boolean = false)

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
    /** En god nyhed, fx at en mail er sendt. */
    val besked: String? = null,
    val sms: SmsVenter? = null,
)

class ForaelderVM(app: Application) : AndroidViewModel(app) {

    private val lager = Lager(app)
    private val _t = MutableStateFlow(ForaelderTilstand(konfig = aktuelKonfig(app)))
    val tilstand: StateFlow<ForaelderTilstand> = _t.asStateFlow()

    private val _haendelser = MutableStateFlow<List<Haendelse>>(emptyList())
    val haendelser: StateFlow<List<Haendelse>> = _haendelser.asStateFlow()

    private val _parring = MutableStateFlow<Parring?>(null)
    val parring: StateFlow<Parring?> = _parring.asStateFlow()

    private val _beskedValg = MutableStateFlow(BeskedValg(lager.beskederStraks, lager.batteriAfvist))
    val beskedValg: StateFlow<BeskedValg> = _beskedValg.asStateFlow()

    private var familieLytter: Job? = null
    private var haendelsesLytter: Job? = null

    init {
        if (Sky.start(app)) {
            Sky.bruger?.takeIf { !it.isAnonymous }?.let { b ->
                _t.update { it.copy(bruger = brugerFra(b)) }
                hentFamilie()
            }
        }
    }

    fun lukFejl() = _t.update { it.copy(fejl = null) }

    fun lukBesked() = _t.update { it.copy(besked = null) }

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
    fun konfigQr(): String? = aktuelKonfig(getApplication())?.let { QrIndhold(konfig = it).tilTekst() }

    // ---------------- Login ----------------

    fun logInd(aktivitet: Context) = udfoer {
        val konfig = _t.value.konfig ?: return@udfoer
        val klient = konfig.webKlientId ?: throw KonfigFejl(
            "Google-login er ikke slået til i Firebase endnu. Slå Google til under Authentication → Sign-in method, " +
                "hent google-services.json igen, og vælg den nye fil.",
        )
        Sky.start(getApplication(), konfig)
        if (!GoogleLogin.logInd(aktivitet, klient)) return@udfoer
        efterLogin()
    }

    fun logIndEmail(email: String, adgangskode: String) = udfoer {
        startSky()
        if (!erEmail(email)) throw LoginFejl("Det ligner ikke en e-mailadresse.")
        if (adgangskode.isEmpty()) throw LoginFejl("Skriv din adgangskode.")
        EmailLogin.logInd(email, adgangskode)
        efterLogin()
    }

    fun opretEmail(navn: String, email: String, adgangskode: String) = udfoer {
        startSky()
        if (navn.isBlank()) throw LoginFejl("Skriv dit navn, så den anden forælder kan se, hvem du er.")
        if (!erEmail(email)) throw LoginFejl("Det ligner ikke en e-mailadresse.")
        if (adgangskode.length < 6) throw LoginFejl("Adgangskoden skal have mindst 6 tegn.")
        EmailLogin.opret(navn, email, adgangskode)
        efterLogin()
        _t.update { it.copy(besked = "Vi har sendt en mail til ${email.trim()}. Tryk på linket i den for at bekræfte din e-mail.") }
    }

    fun nulstilAdgangskode(email: String) = udfoer {
        startSky()
        if (!erEmail(email)) throw LoginFejl("Skriv din e-mail først, så sender vi et link til en ny adgangskode.")
        EmailLogin.nulstil(email)
        _t.update { it.copy(besked = "Vi har sendt et link til en ny adgangskode til ${email.trim()}.") }
    }

    fun sendBekraeftelseIgen() = udfoer {
        EmailLogin.sendBekraeftelse()
        _t.update { it.copy(besked = "Mailen er sendt igen til ${it.bruger?.email.orEmpty()}.") }
    }

    /** Forælderen har trykket på linket i mailen. */
    fun tjekEmail() = udfoer {
        if (EmailLogin.erBekraeftet()) {
            Sky.bruger?.let { b -> _t.update { it.copy(bruger = brugerFra(b), besked = "Din e-mail er bekræftet.") } }
            hentFamilie()
        } else {
            _t.update { it.copy(besked = "E-mailen er ikke bekræftet endnu. Tryk på linket i mailen fra Firebase.") }
        }
    }

    // ---------------- Login med telefonnummer ----------------

    private var smsId: String? = null
    private var gensend: PhoneAuthProvider.ForceResendingToken? = null
    private var smsNavn: String? = null

    fun sendSms(ctx: Context, nummer: String, navn: String) {
        val n = normaliserTelefon(nummer)
        if (n == null) {
            _t.update { it.copy(fejl = "Det ligner ikke et telefonnummer. Skriv fx 12 34 56 78.") }
            return
        }
        smsNavn = navn
        sendSms(ctx, n, gensend = null)
    }

    fun gensendSms(ctx: Context) {
        val n = _t.value.sms?.nummer ?: return
        sendSms(ctx, n, gensend)
    }

    private fun sendSms(ctx: Context, nummer: String, gensend: PhoneAuthProvider.ForceResendingToken?) {
        val aktivitet = ctx.findActivity() ?: return
        runCatching { startSky() }.onFailure { e -> _t.update { it.copy(fejl = fejltekst(e)) }; return }
        _t.update { it.copy(arbejder = true, fejl = null, besked = null, sms = SmsVenter(nummer, sendt = it.sms?.sendt == true)) }
        TelefonLogin.sendKode(aktivitet, nummer, gensend) { svar ->
            when (svar) {
                is TelefonLogin.Svar.KodeSendt -> {
                    smsId = svar.id
                    this.gensend = svar.gensend
                    _t.update { it.copy(arbejder = false, sms = SmsVenter(nummer, sendt = true)) }
                }
                is TelefonLogin.Svar.Bekraeftet -> udfoer { TelefonLogin.logInd(svar.bevis); efterSms() }
                is TelefonLogin.Svar.Fejl -> _t.update { it.copy(arbejder = false, fejl = svar.fejl.message, sms = it.sms?.takeIf { s -> s.sendt }) }
            }
        }
    }

    fun bekraeftSms(kode: String) = udfoer {
        val id = smsId ?: throw LoginFejl("Tryk Send kode først.")
        if (kode.trim().length < 6) throw LoginFejl("Koden har 6 cifre.")
        TelefonLogin.bekraeft(id, kode)
        efterSms()
    }

    fun annullerSms() {
        smsId = null
        gensend = null
        _t.update { it.copy(sms = null, fejl = null) }
    }

    private suspend fun efterSms() {
        saetNavn(smsNavn)
        smsId = null
        gensend = null
        _t.update { it.copy(sms = null) }
        efterLogin()
    }

    // ---------------- Fælles for alle login ----------------

    private fun startSky() {
        _t.value.konfig?.let { Sky.start(getApplication(), it) } ?: throw KonfigFejl("Appen mangler Firebase-opsætningen.")
    }

    /** Husker, at det er forælderens telefon, og henter familien. */
    private fun efterLogin() {
        val b = Sky.bruger ?: return
        if (lager.rolle != Rolle.FORAELDER) {
            lager.rolle = Rolle.FORAELDER
            HaendelsesArbejder.planlaeg(getApplication())
        }
        _t.update { it.copy(bruger = brugerFra(b)) }
        hentFamilie()
    }

    private fun brugerFra(b: FirebaseUser) = Bruger(
        uid = b.uid,
        navn = Sky.visningsnavn(),
        email = b.email,
        telefon = b.phoneNumber?.takeIf { it.isNotBlank() },
        emailBekraeftet = b.email == null || b.isEmailVerified,
    )

    fun logUd() = udfoer {
        stopLyttere()
        GoogleLogin.logUd(getApplication())
        BeskedTjeneste.opdater(getApplication())
        _t.update { ForaelderTilstand(konfig = it.konfig) }
    }

    /** Glemmer Firebase-opsætningen helt, fx for at bruge et andet projekt. */
    fun glemOpsaetning() = udfoer {
        stopLyttere()
        if (Sky.erStartet) GoogleLogin.logUd(getApplication())
        HaendelsesArbejder.stop(getApplication())
        lager.glemAlt()
        BeskedTjeneste.opdater(getApplication())
        _beskedValg.value = BeskedValg(lager.beskederStraks, lager.batteriAfvist)
        _t.value = ForaelderTilstand(konfig = indbyggetKonfig(getApplication()))
    }

    // ---------------- Familien ----------------

    fun hentFamilie() = udfoer {
        val familier = Sky.mineFamilier().sortedBy { it.navn }
        val invitationer = runCatching { Sky.invitationer() }.getOrDefault(emptyList())
        _t.update { it.copy(hentet = true, familie = familier.firstOrNull(), invitationer = invitationer) }
        familier.firstOrNull()?.let { lyt(it.id) }
    }

    private fun lyt(fid: String) {
        // Familien er fundet: lyt efter beskeder fra børnene, også når appen er lukket.
        BeskedTjeneste.opdater(getApplication())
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

    fun inviter(adresse: String) = udfoer {
        val fid = _t.value.familie?.id ?: return@udfoer
        val a = invitationsadresse(adresse) ?: throw KonfigFejl("Skriv en e-mailadresse eller et telefonnummer, fx 12 34 56 78.")
        Sky.inviter(fid, a)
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

    /**
     * Svarer på barnets anmodninger ("ja" eller "nej") og gemmer de nye regler,
     * hvis svaret ændrer noget (fx at appen nu er godkendt).
     */
    fun svar(barn: Barn, anmodninger: List<Haendelse>, svar: String, regler: Regler? = null) = udfoer(visArbejde = false) {
        val f = _t.value.familie ?: return@udfoer
        val ids = anmodninger.map { it.id }.toSet()
        _haendelser.update { liste -> liste.map { if (it.id in ids) it.copy(svar = svar) else it } }
        if (regler != null) {
            _t.update { t -> t.copy(boern = t.boern.map { if (it.id == barn.id) it.copy(regler = regler) else it }) }
            Sky.gemRegler(f.id, barn.id, regler)
        }
        try {
            Sky.svarPaa(f.id, barn.id, ids.toList(), svar)
        } catch (e: FirebaseFirestoreException) {
            // Familiens sikkerhedsregler er fra før Skærmro 1.3. Reglerne er gemt; kun svaret mangler.
            if (e.code != FirebaseFirestoreException.Code.PERMISSION_DENIED) throw e
            Logoer.gamleRegler = true
        }
    }

    // ---------------- Beskeder ----------------

    /** Slår "beskeder med det samme" til eller fra (BeskedTjeneste). */
    fun beskederStraks(til: Boolean) {
        lager.beskederStraks = til
        _beskedValg.update { it.copy(straks = til) }
        BeskedTjeneste.opdater(getApplication())
    }

    /** Forælderen vil ikke lade Skærmro køre i baggrunden: spørg ikke igen på forsiden. */
    fun afvisBatteri() {
        lager.batteriAfvist = true
        _beskedValg.update { it.copy(batteriAfvist = true) }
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
    e is KonfigFejl || e is LoginFejl -> e.message ?: "Der skete en fejl."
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

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
