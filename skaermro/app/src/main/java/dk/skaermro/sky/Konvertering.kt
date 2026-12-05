package dk.skaermro.sky

import dk.skaermro.model.AppBrug
import dk.skaermro.model.AppInfo
import dk.skaermro.model.Barn
import dk.skaermro.model.Beskyttelse
import dk.skaermro.model.Enhed
import dk.skaermro.model.Familie
import dk.skaermro.model.Haendelse
import dk.skaermro.model.HaendelsesType
import dk.skaermro.model.Placering
import dk.skaermro.model.Regler
import dk.skaermro.model.Status

/*
 * Firestore-dokumenter ↔ appens klasser. Firestore giver tal tilbage som Long
 * og Double, så alt læses forsigtigt. Ukendte eller manglende felter giver
 * standardværdier i stedet for at få appen til at gå ned.
 */

private fun Any?.somMap(): Map<String, Any?> = (this as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value } ?: emptyMap()
private fun Any?.somListe(): List<Any?> = (this as? List<*>) ?: emptyList()
private fun Any?.somInt(): Int? = (this as? Number)?.toInt()
private fun Any?.somLong(): Long? = (this as? Number)?.toLong()
private fun Any?.somDouble(): Double? = (this as? Number)?.toDouble()
private fun Any?.somTekst(): String? = this as? String
private fun Any?.somBool(): Boolean = this as? Boolean ?: false
private fun Any?.somTekster(): List<String> = somListe().filterIsInstance<String>()

fun Regler.tilMap(): Map<String, Any?> = mapOf(
    "dagligGraense" to dagligGraense,
    "appGraenser" to appGraenser,
    "blokerede" to blokerede,
    "sengetidFra" to sengetidFra,
    "sengetidTil" to sengetidTil,
    "pauseTil" to pauseTil,
    "ekstraDato" to ekstraDato,
    "ekstraMinutter" to ekstraMinutter,
    "altidTilladte" to altidTilladte,
    "nyeAppsFra" to nyeAppsFra,
    "godkendte" to godkendte,
    "butikLaast" to butikLaast,
    "butikAabenTil" to butikAabenTil,
    "spaerredeKategorier" to spaerredeKategorier,
    "skoletidFra" to skoletidFra,
    "skoletidTil" to skoletidTil,
    "skoledage" to skoledage,
)

fun reglerFra(v: Any?): Regler {
    val m = v.somMap()
    return Regler(
        dagligGraense = m["dagligGraense"].somInt(),
        appGraenser = m["appGraenser"].somMap().mapNotNull { (k, v) -> v.somInt()?.let { k to it } }.toMap(),
        blokerede = m["blokerede"].somTekster(),
        sengetidFra = m["sengetidFra"].somTekst(),
        sengetidTil = m["sengetidTil"].somTekst(),
        pauseTil = m["pauseTil"].somLong(),
        ekstraDato = m["ekstraDato"].somTekst(),
        ekstraMinutter = m["ekstraMinutter"].somInt() ?: 0,
        altidTilladte = m["altidTilladte"].somTekster(),
        nyeAppsFra = m["nyeAppsFra"].somLong(),
        godkendte = m["godkendte"].somTekster(),
        butikLaast = m["butikLaast"].somBool(),
        butikAabenTil = m["butikAabenTil"].somLong(),
        spaerredeKategorier = m["spaerredeKategorier"].somTekster(),
        skoletidFra = m["skoletidFra"].somTekst(),
        skoletidTil = m["skoletidTil"].somTekst(),
        skoledage = if ("skoledage" in m) m["skoledage"].somListe().mapNotNull { it.somInt() }.filter { it in 1..7 } else Regler().skoledage,
    )
}

fun Status.tilMap(): Map<String, Any?> = mapOf(
    "opdateret" to opdateret,
    "skaermtidMinutter" to skaermtidMinutter,
    "apps" to apps.map { mapOf("p" to it.pakke, "n" to it.navn, "m" to it.minutter) },
    "batteri" to batteri,
    "beskyttelse" to mapOf(
        "brugsadgang" to beskyttelse.brugsadgang,
        "tilgaengelighed" to beskyttelse.tilgaengelighed,
        "administrator" to beskyttelse.administrator,
        "placering" to beskyttelse.placering,
        "notifikationer" to beskyttelse.notifikationer,
    ),
    "version" to version,
    "uge" to uge,
    "venter" to venter,
)

fun statusFra(v: Any?): Status? {
    val m = v.somMap()
    if (m.isEmpty()) return null
    val b = m["beskyttelse"].somMap()
    return Status(
        opdateret = m["opdateret"].somLong() ?: 0,
        skaermtidMinutter = m["skaermtidMinutter"].somInt() ?: 0,
        apps = m["apps"].somListe().mapNotNull { a ->
            val am = a.somMap()
            val p = am["p"].somTekst() ?: return@mapNotNull null
            AppBrug(p, am["n"].somTekst() ?: p, am["m"].somInt() ?: 0)
        },
        batteri = m["batteri"].somInt(),
        beskyttelse = Beskyttelse(
            brugsadgang = b["brugsadgang"].somBool(),
            tilgaengelighed = b["tilgaengelighed"].somBool(),
            administrator = b["administrator"].somBool(),
            placering = b["placering"].somBool(),
            notifikationer = b["notifikationer"].somBool(),
        ),
        version = m["version"].somTekst() ?: "",
        uge = m["uge"].somMap().mapNotNull { (k, v) -> v.somInt()?.let { k to it } }.toMap(),
        venter = m["venter"].somTekster(),
    )
}

fun List<AppInfo>.tilAppListe(): List<Map<String, String>> = map { a ->
    buildMap {
        put("p", a.pakke)
        put("n", a.navn)
        a.kategori?.let { put("k", it) }
    }
}

fun Placering.tilMap(): Map<String, Any?> = mapOf("lat" to lat, "lng" to lng, "noejagtighed" to noejagtighedMeter.toDouble(), "tid" to tid)

fun Enhed.tilMap(): Map<String, Any?> = mapOf("model" to model, "android" to android)

fun barnFra(id: String, d: Map<String, Any?>): Barn {
    val pl = d["placering"].somMap()
    val lat = pl["lat"].somDouble()
    val lng = pl["lng"].somDouble()
    val en = d["enhed"].somMap()
    return Barn(
        id = id,
        navn = d["navn"].somTekst() ?: "Barn",
        emoji = d["emoji"].somTekst() ?: "🧒",
        regler = reglerFra(d["regler"]),
        status = statusFra(d["status"]),
        apps = d["apps"].somListe().mapNotNull { a ->
            val am = a.somMap()
            val p = am["p"].somTekst() ?: return@mapNotNull null
            AppInfo(p, am["n"].somTekst() ?: p, am["k"].somTekst())
        }.sortedBy { it.navn.lowercase() },
        placering = if (lat != null && lng != null) {
            Placering(lat, lng, pl["noejagtighed"].somDouble()?.toFloat() ?: 0f, pl["tid"].somLong() ?: 0)
        } else null,
        enhed = en["model"].somTekst()?.let { Enhed(it, en["android"].somInt() ?: 0) },
        parret = d["enhedUid"].somTekst() != null,
        placeringOenskes = d["kommando"].somMap()["placering"].somLong(),
    )
}

fun familieFra(id: String, d: Map<String, Any?>): Familie = Familie(
    id = id,
    navn = d["navn"].somTekst() ?: "Familien",
    foraeldre = d["foraeldre"].somTekster(),
    foraeldreNavne = d["foraeldreNavne"].somMap().mapNotNull { (k, v) -> v.somTekst()?.let { k to it } }.toMap(),
    inviterede = d["inviterede"].somTekster(),
)

fun haendelseFra(id: String, d: Map<String, Any?>): Haendelse = Haendelse(
    id = id,
    type = HaendelsesType.fra(d["type"].somTekst()),
    tekst = d["tekst"].somTekst() ?: "",
    tid = d["tid"].somLong() ?: 0,
    pakke = d["pakke"].somTekst(),
    svar = d["svar"].somTekst(),
)
