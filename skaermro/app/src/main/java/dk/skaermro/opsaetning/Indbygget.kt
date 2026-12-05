package dk.skaermro.opsaetning

import android.content.Context
import com.google.firebase.FirebaseOptions

/**
 * Familiens Firebase-projekt, når appen er bygget med app/google-services.json.
 * Så skal forælderen ikke selv vælge filen, og den samme opsætning sendes videre
 * til barnets telefon i QR-koden. Uden filen er der ingen indbygget opsætning.
 */
fun indbyggetKonfig(ctx: Context): FirebaseKonfig? {
    val options = FirebaseOptions.fromResource(ctx) ?: return null
    val projekt = options.projectId ?: return null
    // Ressourcen findes kun, når google-services-pluginet har læst filen.
    val webId = ctx.resources.getIdentifier("default_web_client_id", "string", ctx.packageName)
        .takeIf { it != 0 }?.let { ctx.getString(it) }
    return FirebaseKonfig(options.apiKey, options.applicationId, projekt, webId)
}

/** Opsætningen, appen skal bruge: den, telefonen har fået (fil eller QR-kode), ellers den indbyggede. */
fun aktuelKonfig(ctx: Context): FirebaseKonfig? = Lager(ctx).konfig ?: indbyggetKonfig(ctx)
