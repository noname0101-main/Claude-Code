package dk.skaermro.logik

import dk.skaermro.model.Regler
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit

/*
 * Reglen for, om barnet må bruge en app lige nu. Barnets telefon spørger her,
 * hver gang en ny app kommer frem, og jævnligt mens den er åben.
 */

enum class Grund {
    PAUSE, SENGETID, SKOLETID, BLOKERET,
    /** En ny app, som forældrene ikke har sagt ja til endnu. */
    IKKE_GODKENDT,
    /** Appen hører til en kategori, forældrene har spærret, fx spil. */
    KATEGORI,
    /** En app-butik eller installation af en app, mens butikkerne er låst. */
    APP_BUTIK,
    APP_GRAENSE, DAGLIG_GRAENSE,
}

sealed interface Afgoerelse {
    data object Tilladt : Afgoerelse

    /** [til] er det klokkeslæt, spærringen slutter, hvis det er kendt. [kategori] er sat, når grunden er [Grund.KATEGORI]. */
    data class Spaerret(val grund: Grund, val til: LocalTime? = null, val kategori: Kategori? = null) : Afgoerelse
}

/** Det, barnets telefon ved om appen ud over pakkenavnet. */
data class AppFakta(
    val kategori: Kategori? = null,
    /** Appen er installeret, efter forældrene slog godkendelse af nye apps til. */
    val ny: Boolean = false,
    /** Appen er en app-butik eller installerer apps. */
    val butik: Boolean = false,
)

/**
 * @param forbrug hvor mange millisekunder hver app (pakkenavn) er brugt i dag
 * @param altidTilladt apps, der aldrig spærres: Skærmro selv, startskærmen, telefon-appen osv.
 */
fun afgoer(
    pakke: String,
    nu: LocalDateTime,
    nuMs: Long,
    forbrug: Map<String, Long>,
    regler: Regler,
    altidTilladt: Set<String>,
    fakta: AppFakta = AppFakta(),
): Afgoerelse {
    // Forældrenes eget valg for appen går forud for alt andet.
    if (pakke in regler.altidTilladte) return Afgoerelse.Tilladt
    // Installation af apps hører til systemet, men kræver lov, når butikkerne er låst.
    if (fakta.butik && erButikLaast(regler, nuMs)) return Afgoerelse.Spaerret(Grund.APP_BUTIK)
    if (pakke in altidTilladt) return Afgoerelse.Tilladt

    val pauseTil = regler.pauseTil
    if (pauseTil != null && nuMs < pauseTil) {
        val slut = nu.plusNanos((pauseTil - nuMs) * 1_000_000)
        return Afgoerelse.Spaerret(Grund.PAUSE, if (slut.toLocalDate() == nu.toLocalDate()) slut.toLocalTime() else null)
    }

    val fra = klokken(regler.sengetidFra)
    val til = klokken(regler.sengetidTil)
    if (fra != null && til != null && erIndenfor(nu.toLocalTime(), fra, til)) {
        return Afgoerelse.Spaerret(Grund.SENGETID, til)
    }

    if (erSkoletid(regler, nu)) return Afgoerelse.Spaerret(Grund.SKOLETID, klokken(regler.skoletidTil))

    if (pakke in regler.blokerede) return Afgoerelse.Spaerret(Grund.BLOKERET)

    // Har forældrene sagt ja til appen eller givet den en tidsgrænse, har de taget stilling til den.
    val undtaget = pakke in regler.godkendte || pakke in regler.appGraenser
    if (fakta.ny && regler.nyeAppsFra != null && !undtaget) return Afgoerelse.Spaerret(Grund.IKKE_GODKENDT)
    val kategori = fakta.kategori
    if (kategori != null && kategori.noegle in regler.spaerredeKategorier && !undtaget) {
        return Afgoerelse.Spaerret(Grund.KATEGORI, kategori = kategori)
    }

    val ekstra = ekstraMinutter(regler, nu.toLocalDate())
    regler.appGraenser[pakke]?.let { graense ->
        if ((forbrug[pakke] ?: 0) >= (graense + ekstra) * MINUT) return Afgoerelse.Spaerret(Grund.APP_GRAENSE)
    }

    regler.dagligGraense?.let { graense ->
        if (samletForbrug(forbrug, altidTilladt + regler.altidTilladte) >= (graense + ekstra) * MINUT) {
            return Afgoerelse.Spaerret(Grund.DAGLIG_GRAENSE)
        }
    }
    return Afgoerelse.Tilladt
}

const val MINUT = 60_000L

/** Skærmtid i alt. Apps, der altid er tilladt (startskærmen, Skærmro …), tæller ikke med. */
fun samletForbrug(forbrug: Map<String, Long>, altidTilladt: Set<String>): Long =
    forbrug.filterKeys { it !in altidTilladt }.values.sum()

fun ekstraMinutter(regler: Regler, dag: LocalDate): Int =
    if (regler.ekstraDato == dag.toString()) regler.ekstraMinutter else 0

/** Minutter tilbage af den daglige grænse, eller null hvis der ingen grænse er. */
fun minutterTilbage(regler: Regler, dag: LocalDate, brugtMs: Long): Int? {
    val graense = regler.dagligGraense ?: return null
    return ((graense + ekstraMinutter(regler, dag)) - (brugtMs / MINUT).toInt()).coerceAtLeast(0)
}

fun appMinutterTilbage(regler: Regler, pakke: String, dag: LocalDate, brugtMs: Long): Int? {
    val graense = regler.appGraenser[pakke] ?: return null
    return ((graense + ekstraMinutter(regler, dag)) - (brugtMs / MINUT).toInt()).coerceAtLeast(0)
}

/**
 * Advarslen, før tiden er brugt: hvilken grænse det gælder (pakkenavnet eller
 * "dagen") og hvor mange minutter der er tilbage. null, hvis der er mere end
 * [foer] minutter tilbage, ingen grænse er, eller tiden allerede er brugt.
 */
fun snartBrugt(
    pakke: String,
    dag: LocalDate,
    forbrug: Map<String, Long>,
    regler: Regler,
    altidTilladt: Set<String>,
    foer: Int = 5,
): Pair<String, Int>? {
    if (pakke in altidTilladt || pakke in regler.altidTilladte) return null
    val app = appMinutterTilbage(regler, pakke, dag, forbrug[pakke] ?: 0)
    val dagen = minutterTilbage(regler, dag, samletForbrug(forbrug, altidTilladt + regler.altidTilladte))
    return when {
        app != null && app in 1..foer && (dagen == null || app <= dagen) -> pakke to app
        dagen != null && dagen in 1..foer -> "dagen" to dagen
        else -> null
    }
}

/** Er app-butikkerne låst lige nu? De kan være åbnet en halv time af forældrene. */
fun erButikLaast(regler: Regler, nuMs: Long): Boolean = regler.butikLaast && (regler.butikAabenTil ?: 0) <= nuMs

/**
 * Er det skoletid? Skoletiden gælder på [Regler.skoledage]. Går den hen over
 * midnat, hører tiden efter midnat til dagen før.
 */
fun erSkoletid(regler: Regler, nu: LocalDateTime): Boolean {
    val fra = klokken(regler.skoletidFra) ?: return false
    val til = klokken(regler.skoletidTil) ?: return false
    val tid = nu.toLocalTime()
    if (!erIndenfor(tid, fra, til)) return false
    val dag = if (fra > til && tid < til) nu.toLocalDate().minus(1, ChronoUnit.DAYS) else nu.toLocalDate()
    return dag.dayOfWeek.value in regler.skoledage
}

/** Er sengetiden i gang? Sengetid kan gå hen over midnat (20:30–07:00). */
fun erSengetid(regler: Regler, tid: LocalTime): Boolean {
    val fra = klokken(regler.sengetidFra) ?: return false
    val til = klokken(regler.sengetidTil) ?: return false
    return erIndenfor(tid, fra, til)
}

fun erIndenfor(tid: LocalTime, fra: LocalTime, til: LocalTime): Boolean = when {
    fra == til -> false
    fra < til -> tid >= fra && tid < til
    else -> tid >= fra || tid < til
}

fun klokken(tekst: String?): LocalTime? = tekst?.let { runCatching { LocalTime.parse(it) }.getOrNull() }

/** Giver ekstra tid i dag. Har barnet allerede fået ekstra tid i dag, lægges det oveni. */
fun Regler.medEkstraTid(minutter: Int, dag: LocalDate): Regler {
    val allerede = ekstraMinutter(this, dag)
    return copy(ekstraDato = dag.toString(), ekstraMinutter = allerede + minutter)
}
