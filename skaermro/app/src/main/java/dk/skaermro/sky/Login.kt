package dk.skaermro.sky

import android.app.Activity
import com.google.firebase.FirebaseException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import com.google.firebase.auth.PhoneAuthCredential
import com.google.firebase.auth.PhoneAuthOptions
import com.google.firebase.auth.PhoneAuthProvider
import com.google.firebase.auth.userProfileChangeRequest
import kotlinx.coroutines.tasks.await
import java.util.concurrent.TimeUnit

/** En fejl ved login, med en besked, der kan vises til forælderen. */
class LoginFejl(besked: String) : Exception(besked)

private val auth get() = FirebaseAuth.getInstance().apply { setLanguageCode("da") }

/** Giver kontoen et navn, hvis den ikke har et, så den anden forælder kan se, hvem det er. */
suspend fun saetNavn(navn: String?) {
    val b = FirebaseAuth.getInstance().currentUser ?: return
    val n = navn?.trim()?.take(60)
    if (n.isNullOrBlank() || !b.displayName.isNullOrBlank()) return
    runCatching { b.updateProfile(userProfileChangeRequest { displayName = n }).await() }
}

/** Forældre kan logge ind med e-mail og adgangskode. */
object EmailLogin {

    suspend fun logInd(email: String, adgangskode: String) {
        try {
            auth.signInWithEmailAndPassword(email.trim(), adgangskode).await()
        } catch (e: Exception) {
            throw oversaet(e)
        }
    }

    /** Opretter kontoen og sender en mail, så e-mailen kan bekræftes. */
    suspend fun opret(navn: String, email: String, adgangskode: String) {
        try {
            auth.createUserWithEmailAndPassword(email.trim(), adgangskode).await()
        } catch (e: Exception) {
            throw oversaet(e)
        }
        saetNavn(navn)
        sendBekraeftelse()
    }

    suspend fun sendBekraeftelse() {
        val b = FirebaseAuth.getInstance().currentUser ?: return
        try {
            b.sendEmailVerification().await()
        } catch (e: Exception) {
            throw oversaet(e)
        }
    }

    suspend fun nulstil(email: String) {
        try {
            auth.sendPasswordResetEmail(email.trim()).await()
        } catch (e: Exception) {
            throw oversaet(e)
        }
    }

    /**
     * Henter kontoen igen, når forælderen har trykket på linket i mailen.
     * Et nyt ID-token gør, at sikkerhedsreglerne også ser, at e-mailen er bekræftet.
     */
    suspend fun erBekraeftet(): Boolean {
        val b = FirebaseAuth.getInstance().currentUser ?: return false
        runCatching { b.reload().await() }
        val nu = FirebaseAuth.getInstance().currentUser ?: return false
        if (nu.isEmailVerified) runCatching { nu.getIdToken(true).await() }
        return nu.isEmailVerified
    }
}

/** Forældre kan logge ind med telefonnummer og en kode på SMS. */
object TelefonLogin {

    /** Hvad der skete, da koden blev bedt om. */
    sealed interface Svar {
        /** SMS'en er sendt. Forælderen skal skrive koden. */
        data class KodeSendt(val id: String, val gensend: PhoneAuthProvider.ForceResendingToken) : Svar

        /** Telefonen læste selv koden, eller nummeret blev bekræftet uden kode. Klar til login. */
        data class Bekraeftet(val bevis: PhoneAuthCredential) : Svar

        data class Fejl(val fejl: LoginFejl) : Svar
    }

    /**
     * Beder Firebase sende en SMS. Svarene kommer i [svar], også senere: læser
     * telefonen selv koden, kommer [Svar.Bekraeftet] efter [Svar.KodeSendt].
     */
    fun sendKode(
        aktivitet: Activity,
        nummer: String,
        gensend: PhoneAuthProvider.ForceResendingToken?,
        svar: (Svar) -> Unit,
    ) {
        val tilbagekald = object : PhoneAuthProvider.OnVerificationStateChangedCallbacks() {
            override fun onVerificationCompleted(bevis: PhoneAuthCredential) = svar(Svar.Bekraeftet(bevis))
            override fun onVerificationFailed(e: FirebaseException) = svar(Svar.Fejl(oversaet(e)))
            override fun onCodeSent(id: String, token: PhoneAuthProvider.ForceResendingToken) = svar(Svar.KodeSendt(id, token))
        }
        val valg = PhoneAuthOptions.newBuilder(auth)
            .setPhoneNumber(nummer)
            .setTimeout(60L, TimeUnit.SECONDS)
            .setActivity(aktivitet)
            .setCallbacks(tilbagekald)
            .apply { if (gensend != null) setForceResendingToken(gensend) }
            .build()
        PhoneAuthProvider.verifyPhoneNumber(valg)
    }

    suspend fun bekraeft(id: String, kode: String) = logInd(PhoneAuthProvider.getCredential(id, kode.trim()))

    suspend fun logInd(bevis: PhoneAuthCredential) {
        try {
            auth.signInWithCredential(bevis).await()
        } catch (e: Exception) {
            throw oversaet(e)
        }
    }
}

/** Gør Firebase Authentications fejl forståelige på dansk. */
internal fun oversaet(e: Exception): LoginFejl {
    if (e is LoginFejl) return e
    val kode = (e as? FirebaseAuthException)?.errorCode.orEmpty()
    val besked = e.message.orEmpty()
    val tekst = when {
        e is FirebaseTooManyRequestsException || kode == "ERROR_TOO_MANY_REQUESTS" ->
            "For mange forsøg. Vent lidt, og prøv igen."
        kode == "ERROR_OPERATION_NOT_ALLOWED" || besked.contains("BILLING_NOT_ENABLED") || besked.contains("OPERATION_NOT_ALLOWED") ->
            "Den måde at logge ind på er ikke slået til i Firebase endnu. Login med telefonnummer kræver, at projektet er på Blaze-planen."
        e is FirebaseAuthWeakPasswordException -> "Adgangskoden er for svag. Brug mindst 6 tegn."
        e is FirebaseAuthUserCollisionException ->
            if (kode == "ERROR_EMAIL_ALREADY_IN_USE") "Der findes allerede en konto med den e-mail. Log ind i stedet." else "Kontoen findes allerede med en anden login-metode."
        e is FirebaseAuthInvalidUserException -> when (kode) {
            "ERROR_USER_DISABLED" -> "Kontoen er slået fra."
            else -> "Der findes ingen konto med den e-mail. Opret en konto i stedet."
        }
        e is FirebaseAuthInvalidCredentialsException -> when (kode) {
            "ERROR_INVALID_EMAIL" -> "Det ligner ikke en e-mailadresse."
            "ERROR_INVALID_PHONE_NUMBER" -> "Det ligner ikke et telefonnummer. Skriv fx 12 34 56 78."
            "ERROR_INVALID_VERIFICATION_CODE" -> "Koden passer ikke. Tjek SMS'en, og prøv igen."
            "ERROR_SESSION_EXPIRED" -> "Koden er udløbet. Tryk Send igen."
            else -> "E-mail eller adgangskode passer ikke."
        }
        besked.contains("network", ignoreCase = true) -> "Ingen forbindelse. Er telefonen på nettet?"
        else -> "Login virkede ikke: ${besked.ifBlank { e.javaClass.simpleName }}"
    }
    return LoginFejl(tekst)
}
