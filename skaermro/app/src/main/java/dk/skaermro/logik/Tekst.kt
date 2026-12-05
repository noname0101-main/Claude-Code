package dk.skaermro.logik

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/* Tekster på dansk: varigheder, klokkeslæt og "for 5 minutter siden". */

val dansk: Locale = Locale.forLanguageTag("da-DK")

/** 0 → "0 min", 75 → "1 t 15 min", 120 → "2 t" */
fun varighed(minutter: Int): String {
    val t = minutter / 60
    val m = minutter % 60
    return when {
        t == 0 -> "$m min"
        m == 0 -> "$t t"
        else -> "$t t $m min"
    }
}

/** Tiden til et tidspunkt som en tæller: 1_453_000 ms → "00:24:13". Aldrig under nul. */
fun nedtaelling(ms: Long): String {
    val s = (ms.coerceAtLeast(0) + 999) / 1000
    return String.format(Locale.ROOT, "%02d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
}

/** "16.30" */
fun klokkenTekst(tid: LocalTime): String = String.format(Locale.ROOT, "%02d.%02d", tid.hour, tid.minute)

/** "20:30" → "20.30" */
fun klokkenTekst(tekst: String?): String = klokken(tekst)?.let { klokkenTekst(it) } ?: ""

private val datoOgKlokken = DateTimeFormatter.ofPattern("d. MMM 'kl.' HH.mm", dansk)

/** "lige nu", "for 5 min siden", "for 3 t siden", "i går kl. 18.10", "2. dec. kl. 09.15" */
fun sidenTekst(tidMs: Long, nuMs: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val sekunder = (nuMs - tidMs) / 1000
    val tid = Instant.ofEpochMilli(tidMs).atZone(zone)
    val idag = Instant.ofEpochMilli(nuMs).atZone(zone).toLocalDate()
    return when {
        sekunder < 60 -> "lige nu"
        sekunder < 3600 -> "for ${sekunder / 60} min siden"
        sekunder < 6 * 3600 -> "for ${sekunder / 3600} t siden"
        tid.toLocalDate() == idag -> "i dag kl. ${klokkenTekst(tid.toLocalTime())}"
        tid.toLocalDate() == idag.minusDays(1) -> "i går kl. ${klokkenTekst(tid.toLocalTime())}"
        else -> datoOgKlokken.format(tid)
    }
}

fun startAfDag(dag: LocalDate, zone: ZoneId = ZoneId.systemDefault()): Long =
    dag.atStartOfDay(zone).toInstant().toEpochMilli()

/** Teksten på spærreskærmen og i hændelser. */
fun grundTekst(grund: Grund, appNavn: String, til: LocalTime?, kategori: Kategori? = null): Pair<String, String> = when (grund) {
    Grund.PAUSE -> "⏸️ Pause" to
        (if (til != null) "Dine forældre har sat telefonen på pause til kl. ${klokkenTekst(til)}." else "Dine forældre har sat telefonen på pause.")
    Grund.SENGETID -> "🌙 Det er sengetid" to
        (if (til != null) "Telefonen kan bruges igen kl. ${klokkenTekst(til)}. Sov godt!" else "Sov godt!")
    Grund.SKOLETID -> "🎒 Det er skoletid" to
        (if (til != null) "Telefonen kan bruges igen kl. ${klokkenTekst(til)}. Du kan stadig ringe og skrive hjem." else "Du kan stadig ringe og skrive hjem.")
    Grund.BLOKERET -> "⛔ $appNavn er spærret" to "Dine forældre har valgt, at du ikke må bruge $appNavn."
    Grund.IKKE_GODKENDT -> "✋ $appNavn er ny" to "Nye apps skal godkendes af dine forældre, før du kan bruge dem."
    Grund.KATEGORI -> "⛔ ${kategori?.navn ?: "Appen"} er spærret" to
        "Dine forældre har spærret ${kategori?.navn?.lowercase(dansk) ?: "denne slags apps"}, så du kan ikke bruge $appNavn lige nu."
    Grund.APP_BUTIK -> "🛒 Du skal have lov" to "Du skal have lov af dine forældre, før du kan hente eller installere apps."
    Grund.APP_GRAENSE -> "⏰ Tiden er brugt" to "Du har brugt al din tid i $appNavn i dag."
    Grund.DAGLIG_GRAENSE -> "⏰ Skærmtiden er brugt" to "Du har brugt al din skærmtid i dag. I morgen er der ny tid."
}
