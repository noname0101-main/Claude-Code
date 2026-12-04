package dk.skaermro.sky

import android.content.Context
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.tasks.await

/** Forældre logger ind med deres Google-konto. Firebase bruger det samme login. */
object GoogleLogin {

    class LoginFejl(besked: String) : Exception(besked)

    /**
     * Viser Googles login-vindue og logger ind i Firebase.
     * [context] skal være en Activity, fordi vinduet vises oven på den.
     * Returnerer false, hvis brugeren selv lukkede vinduet.
     */
    suspend fun logInd(context: Context, webKlientId: String): Boolean {
        val valg = GetSignInWithGoogleOption.Builder(serverClientId = webKlientId).build()
        val forespoergsel = GetCredentialRequest.Builder().addCredentialOption(valg).build()
        val svar = try {
            CredentialManager.create(context).getCredential(context, forespoergsel)
        } catch (e: GetCredentialCancellationException) {
            return false
        } catch (e: NoCredentialException) {
            throw LoginFejl("Der er ingen Google-konto på telefonen. Tilføj en under Indstillinger → Konti.")
        } catch (e: GetCredentialException) {
            throw LoginFejl(
                "Google-login virkede ikke (${e.type}). Tjek i Firebase, at Google er slået til under " +
                    "Authentication, og at appens SHA-1 er tilføjet under Projektindstillinger.",
            )
        }
        val cred = svar.credential
        if (cred !is CustomCredential || cred.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            throw LoginFejl("Google sendte et ukendt svar.")
        }
        val token = GoogleIdTokenCredential.createFrom(cred.data).idToken
        try {
            FirebaseAuth.getInstance().signInWithCredential(GoogleAuthProvider.getCredential(token, null)).await()
        } catch (e: Exception) {
            throw LoginFejl("Firebase afviste login: ${e.message}")
        }
        return true
    }

    suspend fun logUd(context: Context) {
        Sky.logUd()
        runCatching { CredentialManager.create(context).clearCredentialState(ClearCredentialStateRequest()) }
    }
}
