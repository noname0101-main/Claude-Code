package dk.skaermro.logik

import dk.skaermro.model.Regler
import java.time.LocalTime
import java.time.ZonedDateTime

/** Det, en forælder kan vælge for en enkelt app. */
sealed interface AppValg {
    /** Appen følger bare den daglige grænse, sengetid og pause. */
    data object Tilladt : AppValg
    data class Graense(val minutter: Int) : AppValg
    data object Spaerret : AppValg
    /** Må altid bruges, også ved sengetid og pause, og tæller ikke med i skærmtiden. */
    data object AltidTilladt : AppValg
}

fun Regler.appValg(pakke: String): AppValg = when {
    pakke in blokerede -> AppValg.Spaerret
    pakke in altidTilladte -> AppValg.AltidTilladt
    appGraenser[pakke] != null -> AppValg.Graense(appGraenser.getValue(pakke))
    else -> AppValg.Tilladt
}

/** Sætter valget for en app. En app står kun ét sted ad gangen. */
fun Regler.medAppValg(pakke: String, valg: AppValg): Regler {
    val uden = copy(
        appGraenser = appGraenser - pakke,
        blokerede = blokerede - pakke,
        altidTilladte = altidTilladte - pakke,
    )
    return when (valg) {
        AppValg.Tilladt -> uden
        is AppValg.Graense -> uden.copy(appGraenser = uden.appGraenser + (pakke to valg.minutter.coerceIn(1, 24 * 60)))
        AppValg.Spaerret -> uden.copy(blokerede = uden.blokerede + pakke)
        AppValg.AltidTilladt -> uden.copy(altidTilladte = uden.altidTilladte + pakke)
    }
}

/** Næste gang klokken er [tid]: i dag, hvis vi ikke er nået dertil endnu, ellers i morgen. */
fun naesteGang(tid: LocalTime, nu: ZonedDateTime): Long {
    val idag = nu.toLocalDate().atTime(tid).atZone(nu.zone)
    val gang = if (idag.isAfter(nu)) idag else nu.toLocalDate().plusDays(1).atTime(tid).atZone(nu.zone)
    return gang.toInstant().toEpochMilli()
}

/** "Pause til i morgen" slutter, når sengetiden slutter, eller kl. 7, hvis der ingen sengetid er. */
fun morgen(regler: Regler): LocalTime = klokken(regler.sengetidTil) ?: LocalTime.of(7, 0)

/** Pause i [minutter], eller til i morgen tidlig (se [morgen]), når [minutter] er null. */
fun Regler.medPause(minutter: Int?, nu: ZonedDateTime): Regler =
    copy(pauseTil = if (minutter != null) nu.toInstant().toEpochMilli() + minutter * 60_000L else naesteGang(morgen(this), nu))

/** Er pausen i gang? */
fun erPaaPause(regler: Regler, nuMs: Long): Boolean = (regler.pauseTil ?: 0) > nuMs

/** Barnets telefon sender status hvert kvarter. Er der gået længe, er der nok noget galt. */
const val TAVS_EFTER_MS = 2 * 60 * 60_000L

fun erTavs(opdateret: Long?, nuMs: Long): Boolean = opdateret == null || opdateret == 0L || nuMs - opdateret > TAVS_EFTER_MS
