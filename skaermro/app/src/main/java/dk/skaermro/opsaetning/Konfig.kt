package dk.skaermro.opsaetning

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/*
 * Skærmro har ingen server. Familien bruger sit eget, gratis Firebase-projekt.
 * Projektets oplysninger læses, mens appen kører (fra google-services.json eller
 * en QR-kode fra den anden telefon), så den samme APK kan bruges af alle.
 */

/** Det, appen skal vide for at tale med familiens Firebase-projekt. */
@Serializable
data class FirebaseKonfig(
    @SerialName("k") val apiKey: String,
    @SerialName("a") val appId: String,
    @SerialName("p") val projektId: String,
    /** "Web client ID", som Google-login skal bruge. Kun forældre har brug for det. */
    @SerialName("w") val webKlientId: String? = null,
)

class KonfigFejl(besked: String) : Exception(besked)

private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

/**
 * Læser google-services.json, som man henter i Firebase-konsollen.
 * Filen kan indeholde flere apps; vi tager den med vores pakkenavn.
 */
fun laesGoogleServices(tekst: String, pakke: String): FirebaseKonfig {
    val rod = try {
        json.parseToJsonElement(tekst).jsonObject
    } catch (e: Exception) {
        throw KonfigFejl("Filen er ikke en google-services.json-fil.")
    }
    val projektId = rod["project_info"]?.jsonObject?.get("project_id")?.jsonPrimitive?.contentOrNull
        ?: throw KonfigFejl("Filen mangler project_id. Er det den rigtige fil?")
    val klienter = rod["client"]?.jsonArray ?: JsonArray(emptyList())
    val klient = klienter.map { it.jsonObject }.firstOrNull { k ->
        k["client_info"]?.jsonObject?.get("android_client_info")?.jsonObject
            ?.get("package_name")?.jsonPrimitive?.contentOrNull == pakke
    } ?: throw KonfigFejl("Filen har ingen Android-app med pakkenavnet $pakke. Tilføj appen i Firebase med netop det navn.")

    val appId = klient["client_info"]?.jsonObject?.get("mobilesdk_app_id")?.jsonPrimitive?.contentOrNull
        ?: throw KonfigFejl("Filen mangler mobilesdk_app_id.")
    val apiKey = klient["api_key"]?.jsonArray?.firstOrNull()?.jsonObject?.get("current_key")?.jsonPrimitive?.contentOrNull
        ?: throw KonfigFejl("Filen mangler en API-nøgle.")
    val webKlient = alleOAuthKlienter(rod)
        .firstOrNull { it["client_type"]?.jsonPrimitive?.intOrNull == 3 }
        ?.get("client_id")?.jsonPrimitive?.contentOrNull

    return FirebaseKonfig(apiKey, appId, projektId, webKlient)
}

private fun alleOAuthKlienter(rod: JsonObject): List<JsonObject> =
    (rod["client"]?.jsonArray ?: JsonArray(emptyList())).flatMap { k ->
        val obj = k.jsonObject
        (obj["oauth_client"]?.jsonArray ?: JsonArray(emptyList())).map { it.jsonObject } +
            (obj["services"]?.jsonObject?.get("appinvite_service")?.jsonObject?.get("other_platform_oauth_client")
                ?.jsonArray ?: JsonArray(emptyList())).map { it.jsonObject }
    }

/**
 * Indholdet af QR-koden, som forælderens telefon viser.
 * Med [familieId], [barnId] og [kode] er det en parring af et barns telefon.
 * Uden dem er det bare Firebase-opsætningen, fx til den anden forælder.
 */
@Serializable
data class QrIndhold(
    @SerialName("v") val version: Int = 1,
    @SerialName("c") val konfig: FirebaseKonfig,
    @SerialName("f") val familieId: String? = null,
    @SerialName("b") val barnId: String? = null,
    @SerialName("t") val kode: String? = null,
) {
    val erParring: Boolean get() = familieId != null && barnId != null && kode != null

    fun tilTekst(): String = PRAEFIKS + json.encodeToString(serializer(), this)

    companion object {
        const val PRAEFIKS = "SKAERMRO:"

        fun fraTekst(tekst: String): QrIndhold {
            val t = tekst.trim()
            if (!t.startsWith(PRAEFIKS)) throw KonfigFejl("Det er ikke en QR-kode fra Skærmro.")
            return try {
                json.decodeFromString(serializer(), t.removePrefix(PRAEFIKS))
            } catch (e: Exception) {
                throw KonfigFejl("QR-koden kunne ikke læses. Prøv at vise en ny.")
            }
        }
    }
}
