package dk.skaermro.logik

import dk.skaermro.model.Haendelse
import dk.skaermro.model.HaendelsesType
import dk.skaermro.model.Regler
import java.time.LocalDate

/*
 * Når barnet beder om lov, og når forældrene svarer. Barnet beder fra
 * spærreskærmen; forældrene svarer under "Venter på dig" på barnets side.
 */

/** Hvad barnet kan bede om på spærreskærmen. */
enum class Anmodning(val type: HaendelsesType, val knap: String) {
    MERE_TID(HaendelsesType.ANMODNING, "Bed om mere tid"),
    LOV(HaendelsesType.GODKEND_APP, "Bed om lov"),
    BUTIK(HaendelsesType.BUTIK, "Bed om lov til at hente en app"),
}

/** Det, barnet kan bede om, når appen er spærret af [grund]. Ved pause, sengetid og skoletid kan det ikke bede om noget. */
fun anmodningFor(grund: Grund): Anmodning? = when (grund) {
    Grund.APP_GRAENSE, Grund.DAGLIG_GRAENSE -> Anmodning.MERE_TID
    Grund.BLOKERET, Grund.IKKE_GODKENDT, Grund.KATEGORI -> Anmodning.LOV
    Grund.APP_BUTIK -> Anmodning.BUTIK
    Grund.PAUSE, Grund.SENGETID, Grund.SKOLETID -> null
}

fun anmodningsTekst(barn: String, anmodning: Anmodning, appNavn: String): String = when (anmodning) {
    Anmodning.MERE_TID -> "$barn beder om mere tid i $appNavn."
    Anmodning.LOV -> "$barn beder om lov til at bruge $appNavn."
    Anmodning.BUTIK -> "$barn beder om lov til at hente en app i $appNavn."
}

/** Barnet kan højst bede om det samme hvert 10. minut, så forældrene ikke får en strøm af beskeder. */
const val ANMODNING_PAUSE_MS = 10 * 60_000L

/** En anmodning om lov gælder et døgn. Derefter må barnet bede igen. */
const val ANMODNING_GAELDER_MS = 24 * 60 * 60_000L

/** En anmodning om mere tid gælder kun et par timer: i morgen er der alligevel ny tid. */
const val MERE_TID_GAELDER_MS = 3 * 60 * 60_000L

/**
 * Anmodninger, forældrene ikke har svaret på, de nyeste først. Beder barnet
 * flere gange om det samme, vises det kun én gang.
 */
fun ubesvarede(haendelser: List<Haendelse>, nuMs: Long): List<Haendelse> =
    haendelser
        .filter { h ->
            val gaelder = if (h.type == HaendelsesType.ANMODNING) MERE_TID_GAELDER_MS else ANMODNING_GAELDER_MS
            h.type.erAnmodning && h.svar == null && nuMs - h.tid < gaelder
        }
        .sortedByDescending { it.tid }
        .distinctBy { it.type to it.pakke }

/** Alle ubesvarede anmodninger om det samme som [h], så de kan besvares på én gang. */
fun magen(h: Haendelse, haendelser: List<Haendelse>): List<Haendelse> =
    haendelser.filter { it.type == h.type && it.pakke == h.pakke && it.svar == null }

/** Hvorfor en app er spærret, selvom forældrene ikke har valgt noget for netop den. */
enum class Spaerring { VENTER, KATEGORI }

/**
 * @param kategori appens kategori, hvis den kendes
 * @param venter barnets telefon siger, at appen er ny og venter på lov
 */
fun Regler.ekstraSpaerring(pakke: String, kategori: Kategori?, venter: Boolean): Spaerring? {
    if (appValg(pakke) != AppValg.Tilladt || pakke in godkendte) return null
    if (venter && nyeAppsFra != null) return Spaerring.VENTER
    if (kategori != null && kategori.noegle in spaerredeKategorier) return Spaerring.KATEGORI
    return null
}

/** Nye apps, der stadig venter på lov, når man ser på reglerne, som de er nu. */
fun Regler.venterStadig(venter: List<String>): List<String> =
    venter.filter { ekstraSpaerring(it, null, venter = true) == Spaerring.VENTER }.distinct()

/** Forældrene siger ja til appen: den må bruges, også selvom den er ny, spærret eller i en spærret kategori. */
fun Regler.givLov(pakke: String): Regler {
    val r = if (appValg(pakke) == AppValg.Spaerret) medAppValg(pakke, AppValg.Tilladt) else this
    return if (pakke in r.godkendte) r else r.copy(godkendte = r.godkendte + pakke)
}

/** Forældrene spærrer appen helt. */
fun Regler.spaerApp(pakke: String): Regler = medAppValg(pakke, AppValg.Spaerret).copy(godkendte = godkendte - pakke)

/**
 * Gemmer forældrenes valg fra appens ark. Er appen spærret, fordi den er ny
 * eller i en spærret kategori, betyder "Følg de almindelige regler", at
 * forældrene giver lov.
 */
fun Regler.gemAppValg(pakke: String, valg: AppValg, kraeverLov: Boolean): Regler = when {
    valg == AppValg.Spaerret -> spaerApp(pakke)
    valg == AppValg.Tilladt && kraeverLov -> medAppValg(pakke, valg).givLov(pakke)
    else -> medAppValg(pakke, valg)
}

const val BUTIK_AABEN_MINUTTER = 30

fun Regler.aabnButik(nuMs: Long, minutter: Int = BUTIK_AABEN_MINUTTER): Regler = copy(butikAabenTil = nuMs + minutter * MINUT)

fun Regler.lukButik(): Regler = copy(butikAabenTil = null)

/** Slår godkendelse af nye apps til eller fra. Apps, der er installeret nu, behøver ikke godkendes. */
fun Regler.medGodkendelse(til: Boolean, nuMs: Long): Regler =
    if (til) copy(nyeAppsFra = nyeAppsFra ?: nuMs) else copy(nyeAppsFra = null)

/** Reglerne for et nyt barn: nye apps skal godkendes, og app-butikkerne er låst. */
fun nyeRegler(nuMs: Long): Regler = Regler(nyeAppsFra = nuMs, butikLaast = true)

/** Noget, forældrene skal tage stilling til under "Venter på dig". */
sealed interface Spoergsmaal {
    val noegle: String

    /** Barnets anmodninger, som svaret gælder (de skal markeres som besvaret). */
    val anmodninger: List<Haendelse>

    /** En ny app venter på lov. */
    data class NyApp(val pakke: String, override val anmodninger: List<Haendelse>) : Spoergsmaal {
        override val noegle: String get() = "ny:$pakke"
    }

    /** Barnet har bedt om noget: mere tid, lov til en app eller lov til at hente en app. */
    data class Anmodet(val haendelse: Haendelse, override val anmodninger: List<Haendelse>) : Spoergsmaal {
        override val noegle: String get() = "a:${haendelse.id}"
    }
}

/**
 * Det, der venter på forældrene: barnets anmodninger (de nyeste først) og
 * nye apps. Beder barnet om lov til en ny app, vises det sammen med appen.
 * Anmodninger, der allerede er klaret på anden vis, vises ikke.
 *
 * @param venter nye apps ifølge barnets telefon (Status.venter)
 */
fun spoergsmaal(regler: Regler, venter: List<String>, haendelser: List<Haendelse>, nuMs: Long): List<Spoergsmaal> {
    val nye = regler.venterStadig(venter)
    return buildList {
        for (h in ubesvarede(haendelser, nuMs)) {
            val klaret = when (h.type) {
                HaendelsesType.GODKEND_APP -> h.pakke in nye || (h.pakke != null && h.pakke in regler.godkendte)
                HaendelsesType.BUTIK -> !erButikLaast(regler, nuMs)
                else -> false
            }
            if (!klaret) add(Spoergsmaal.Anmodet(h, magen(h, haendelser)))
        }
        for (p in nye) {
            add(Spoergsmaal.NyApp(p, haendelser.filter { it.type == HaendelsesType.GODKEND_APP && it.pakke == p && it.svar == null }))
        }
    }
}

// ---------------- Barnets telefon ----------------

/**
 * Apps, der venter på lov, set fra barnets telefon.
 *
 * @param apps apps, barnet kan åbne fra startskærmen
 * @param grundlag apps, der var på telefonen, da forældrene slog godkendelse til
 */
fun venterPaaLov(apps: Collection<String>, grundlag: Set<String>, regler: Regler): List<String> {
    if (regler.nyeAppsFra == null) return emptyList()
    return regler.venterStadig(apps.filter { it !in grundlag })
}

/** Gode nyheder til barnet, når forældrene har sagt ja. */
sealed interface Nyhed {
    data class AppGodkendt(val pakke: String) : Nyhed
    data class ButikAaben(val til: Long) : Nyhed
    data class EkstraTid(val minutter: Int) : Nyhed
}

fun nyheder(foer: Regler, nu: Regler, dag: LocalDate, nuMs: Long): List<Nyhed> = buildList {
    (nu.godkendte - foer.godkendte.toSet()).forEach { add(Nyhed.AppGodkendt(it)) }
    val aaben = nu.butikAabenTil
    if (nu.butikLaast && aaben != null && aaben > nuMs && aaben != foer.butikAabenTil) add(Nyhed.ButikAaben(aaben))
    val mere = ekstraMinutter(nu, dag) - ekstraMinutter(foer, dag)
    if (mere > 0) add(Nyhed.EkstraTid(mere))
}
