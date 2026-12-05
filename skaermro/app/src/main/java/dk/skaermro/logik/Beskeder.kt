package dk.skaermro.logik

import dk.skaermro.model.Barn
import dk.skaermro.model.Haendelse
import dk.skaermro.model.HaendelsesType
import dk.skaermro.model.Regler
import java.time.LocalDate

/*
 * Beskeder på forælderens telefon: hvilke hændelser der skal vises som
 * notifikation, og hvad forældrene kan svare direkte fra notifikationen.
 */

/** Forældrenes svar på en anmodning, som det står i Firestore. */
const val JA = "ja"
const val NEJ = "nej"

/** Beskeder om ting, der skete, mens telefonen var slukket, vises i et døgn. */
const val BESKED_GAELDER_MS = 24 * 60 * 60_000L

/**
 * Telefonernes ure går ikke helt ens. Når telefonen henter beskeder, den
 * ikke har set, kigger den derfor lidt længere tilbage end den sidste, den
 * viste. Beskeder, der allerede er vist, huskes, så de ikke vises to gange.
 */
const val URE_SLAEK_MS = 30 * 60_000L

/**
 * Skal [h] vises som notifikation?
 *
 * @param vist id'er på hændelser, der allerede er vist
 * @param efter hændelser fra før dette tidspunkt er set; bruges kun, når [live] er false
 * @param live hændelsen kom, mens telefonen lyttede. Ellers lå den der i forvejen
 *   (telefonen har været slukket, eller tjenesten er lige startet).
 */
fun skalVises(h: Haendelse, vist: Set<String>, efter: Long, live: Boolean, nuMs: Long): Boolean {
    // Forælderen ved godt, at telefonen lige er blevet parret, og et besvaret spørgsmål er klaret.
    if (h.type == HaendelsesType.PARRET || h.id in vist || h.svar != null) return false
    if (live) return h.tid > nuMs - BESKED_GAELDER_MS
    if (h.tid <= efter) return false
    val gaelder = when {
        h.type == HaendelsesType.ANMODNING -> MERE_TID_GAELDER_MS
        h.type.erAnmodning -> ANMODNING_GAELDER_MS
        else -> BESKED_GAELDER_MS
    }
    return nuMs - h.tid < gaelder
}

/**
 * Notifikationens nøgle. Beder barnet flere gange om det samme, erstatter den
 * nye besked den gamle i stedet for at lægge sig oveni.
 */
fun beskedNoegle(bid: String, h: Haendelse): String = when (h.type) {
    HaendelsesType.NY_APP -> h.pakke?.let { "$bid|ny|$it" } ?: "$bid|${h.id}"
    HaendelsesType.GODKEND_APP -> h.pakke?.let { "$bid|lov|$it" } ?: "$bid|${h.id}"
    HaendelsesType.ANMODNING, HaendelsesType.BUTIK -> "$bid|${h.type.noegle}|${h.pakke.orEmpty()}"
    else -> "$bid|${h.id}"
}

/** Nøglen på notifikationen om en ny app, som barnet nu beder om lov til. Den gamle fjernes. */
fun erstatter(bid: String, h: Haendelse): String? =
    if (h.type == HaendelsesType.GODKEND_APP && h.pakke != null) "$bid|ny|${h.pakke}" else null

/**
 * Notifikationer om nye apps, der ikke længere venter på lov, fx fordi den
 * anden forælder har sagt ja i appen. De kan fjernes.
 */
fun klaredeBeskeder(noegler: Collection<String>, boern: List<Barn>): List<String> = noegler.filter { n ->
    val dele = n.split('|', limit = 3)
    if (dele.size != 3 || dele[1] != "ny") return@filter false
    val barn = boern.firstOrNull { it.id == dele[0] } ?: return@filter false
    barn.regler.venterStadig(listOf(dele[2])).isEmpty()
}

/** De anmodninger, et svar på [h] gælder: alle ubesvarede om det samme. */
fun besvares(h: Haendelse, haendelser: List<Haendelse>): List<Haendelse> = when {
    h.type == HaendelsesType.NY_APP ->
        haendelser.filter { it.type == HaendelsesType.GODKEND_APP && it.pakke == h.pakke && it.svar == null }
    h.type.erAnmodning -> (listOf(h) + magen(h, haendelser)).distinctBy { it.id }
    else -> emptyList()
}

/** Et svar, forældrene kan give med en knap på notifikationen. */
enum class HurtigtSvar(val noegle: String, val knap: String, val svar: String) {
    AFVIS("nej", "Nej", NEJ),
    PLUS_15("m15", "+15 min", JA),
    PLUS_30("m30", "+30 min", JA),
    TILLAD("tillad", "Tillad", JA),
    AABN_BUTIK("butik", "Åbn i $BUTIK_AABEN_MINUTTER min", JA),
    SPAER("spaer", "Spær", NEJ),
    ;

    companion object {
        fun fra(noegle: String?): HurtigtSvar? = entries.firstOrNull { it.noegle == noegle }
    }
}

/** Knapperne på notifikationen om [h], i den rækkefølge de vises. Tom, hvis der ikke er noget at svare på. */
fun hurtigeSvar(h: Haendelse, regler: Regler): List<HurtigtSvar> {
    if (h.svar != null) return emptyList()
    val p = h.pakke
    return when (h.type) {
        HaendelsesType.ANMODNING -> listOf(HurtigtSvar.AFVIS, HurtigtSvar.PLUS_15, HurtigtSvar.PLUS_30)
        HaendelsesType.GODKEND_APP -> if (p != null) listOf(HurtigtSvar.AFVIS, HurtigtSvar.TILLAD) else emptyList()
        HaendelsesType.BUTIK -> listOf(HurtigtSvar.AFVIS, HurtigtSvar.AABN_BUTIK)
        HaendelsesType.NY_APP ->
            if (p != null && regler.venterStadig(listOf(p)).isNotEmpty()) listOf(HurtigtSvar.SPAER, HurtigtSvar.TILLAD) else emptyList()
        else -> emptyList()
    }
}

/** Reglerne efter svaret, eller null, hvis svaret ikke ændrer reglerne. Samme ændringer som knapperne under "Venter på dig". */
fun Regler.medHurtigtSvar(s: HurtigtSvar, pakke: String?, dag: LocalDate, nuMs: Long): Regler? = when (s) {
    HurtigtSvar.AFVIS -> null
    HurtigtSvar.PLUS_15 -> medEkstraTid(15, dag)
    HurtigtSvar.PLUS_30 -> medEkstraTid(30, dag)
    HurtigtSvar.TILLAD -> pakke?.let { givLov(it) }
    HurtigtSvar.AABN_BUTIK -> aabnButik(nuMs)
    HurtigtSvar.SPAER -> pakke?.let { spaerApp(it) }
}

/** Det, forælderen får at vide, når svaret er sendt. */
fun svarTekst(s: HurtigtSvar, barn: String, appNavn: String?): String = when (s) {
    HurtigtSvar.AFVIS -> "Du har sagt nej til $barn."
    HurtigtSvar.PLUS_15 -> "$barn har fået 15 minutter mere i dag."
    HurtigtSvar.PLUS_30 -> "$barn har fået 30 minutter mere i dag."
    HurtigtSvar.TILLAD -> "$barn må nu bruge ${appNavn ?: "appen"}."
    HurtigtSvar.AABN_BUTIK -> "App-butikken er åben for $barn i $BUTIK_AABEN_MINUTTER minutter."
    HurtigtSvar.SPAER -> "${appNavn ?: "Appen"} er spærret på ${barn}s telefon."
}
