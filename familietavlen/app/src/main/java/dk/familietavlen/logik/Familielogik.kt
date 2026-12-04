package dk.familietavlen.logik

import dk.familietavlen.model.Begivenhed
import dk.familietavlen.model.Beloenning
import dk.familietavlen.model.FamilieData
import dk.familietavlen.model.Indloesning
import dk.familietavlen.model.Medlem
import dk.familietavlen.model.Opgave
import dk.familietavlen.model.Udfoersel
import dk.familietavlen.model.Vare
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters
import java.util.UUID

/*
 * Reglerne bag Familietavlen. Alt her er almindelige funktioner uden Android,
 * så de kan testes direkte (se src/test). Ændringer returnerer en ny FamilieData
 * i stedet for at ændre den gamle.
 */

fun nyId(): String = UUID.randomUUID().toString()

// ---------- Opgaver ----------

/** En opgave, som én person (eller hvem som helst, når [medlemId] er null) skal lave på en bestemt dag. */
data class Dagsopgave(
    val opgave: Opgave,
    val medlemId: String?,
    val udfoersel: Udfoersel?,
) {
    val erFaerdig: Boolean get() = udfoersel != null
}

/**
 * Faste opgaver hører til de ugedage, de er sat til. En engangsopgave bliver på
 * listen, indtil den er lavet, og forsvinder dagen efter.
 */
fun FamilieData.erAktuel(opgave: Opgave, medlemId: String?, dag: LocalDate): Boolean =
    if (opgave.ugedage.isNotEmpty()) {
        dag.dayOfWeek.value in opgave.ugedage
    } else {
        udfoersler.none { it.passer(opgave, medlemId) && it.dato < dag }
    }

fun FamilieData.udfoertPaa(opgave: Opgave, medlemId: String?, dag: LocalDate): Udfoersel? =
    udfoersler.firstOrNull { it.passer(opgave, medlemId) && it.dato == dag }

private fun Udfoersel.passer(opgave: Opgave, medlemId: String?) =
    opgaveId == opgave.id && (medlemId == null || this.medlemId == medlemId)

/** Dagens opgaver: én linje pr. ansvarlig, og én linje for opgaver, hvem som helst kan tage. */
fun FamilieData.dagensOpgaver(dag: LocalDate): List<Dagsopgave> = buildList {
    for (opgave in opgaver) {
        val hvem: List<String?> =
            if (opgave.ansvarlige.isEmpty()) listOf(null)
            else opgave.ansvarlige.filter { id -> medlemmer.any { it.id == id } }
        for (medlemId in hvem) {
            if (erAktuel(opgave, medlemId, dag)) {
                add(Dagsopgave(opgave, medlemId, udfoertPaa(opgave, medlemId, dag)))
            }
        }
    }
}

fun FamilieData.markerUdfoert(
    opgave: Opgave,
    medlemId: String,
    dag: LocalDate,
    id: String = nyId(),
): FamilieData {
    val ansvarlig = if (opgave.ansvarlige.isEmpty()) null else medlemId
    if (udfoertPaa(opgave, ansvarlig, dag) != null) return this
    val ny = Udfoersel(id, opgave.id, medlemId, dag, opgave.point, opgave.titel)
    return copy(udfoersler = udfoersler + ny)
}

/** Fortryder en afkrydsning. [medlemId] er null for opgaver, hvem som helst kan tage. */
fun FamilieData.fortrydUdfoert(opgave: Opgave, medlemId: String?, dag: LocalDate): FamilieData =
    copy(udfoersler = udfoersler.filterNot { it.passer(opgave, medlemId) && it.dato == dag })

fun FamilieData.gemOpgave(opgave: Opgave): FamilieData = copy(opgaver = opgaver.erstat(opgave) { it.id })

/** Point, der allerede er givet for opgaven, bliver ved med at tælle. */
fun FamilieData.sletOpgave(id: String): FamilieData = copy(opgaver = opgaver.filterNot { it.id == id })

// ---------- Point og belønninger ----------

fun FamilieData.saldo(medlemId: String): Int =
    udfoersler.filter { it.medlemId == medlemId }.sumOf { it.point } -
        indloesninger.filter { it.medlemId == medlemId }.sumOf { it.point }

/** Point optjent i ugen (mandag til søndag), som [dag] ligger i. */
fun FamilieData.pointIUgen(medlemId: String, dag: LocalDate): Int {
    val mandag = dag.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val soendag = mandag.plusDays(6)
    return udfoersler
        .filter { it.medlemId == medlemId && it.dato in mandag..soendag }
        .sumOf { it.point }
}

/** En linje i et medlems pointhistorik. Positive point er optjent, negative er brugt. */
data class Pointlinje(val dato: LocalDate, val tekst: String, val point: Int)

fun FamilieData.pointhistorik(medlemId: String): List<Pointlinje> =
    (udfoersler.filter { it.medlemId == medlemId }.map { Pointlinje(it.dato, it.titel, it.point) } +
        indloesninger.filter { it.medlemId == medlemId }.map { Pointlinje(it.dato, it.titel, -it.point) })
        .filter { it.point != 0 }
        .sortedByDescending { it.dato }

fun FamilieData.kanIndloese(medlemId: String, beloenning: Beloenning): Boolean =
    saldo(medlemId) >= beloenning.pris

/** Bruger point på en belønning. Er der ikke point nok, sker der ingenting. */
fun FamilieData.indloes(
    medlemId: String,
    beloenning: Beloenning,
    dag: LocalDate,
    id: String = nyId(),
): FamilieData {
    if (!kanIndloese(medlemId, beloenning)) return this
    val ny = Indloesning(id, medlemId, "${beloenning.emoji} ${beloenning.titel}", beloenning.pris, dag)
    return copy(indloesninger = indloesninger + ny)
}

fun FamilieData.gemBeloenning(b: Beloenning): FamilieData = copy(beloenninger = beloenninger.erstat(b) { it.id })

fun FamilieData.sletBeloenning(id: String): FamilieData = copy(beloenninger = beloenninger.filterNot { it.id == id })

// ---------- Familien ----------

fun FamilieData.gemMedlem(m: Medlem): FamilieData = copy(medlemmer = medlemmer.erstat(m) { it.id })

/**
 * Fjerner et medlem og alt, der kun handlede om det: opgaver, som kun var
 * medlemmets, samt dets point. Fælles opgaver og aftaler bliver, uden medlemmet.
 */
fun FamilieData.sletMedlem(id: String): FamilieData = copy(
    medlemmer = medlemmer.filterNot { it.id == id },
    opgaver = opgaver
        .filterNot { it.ansvarlige == listOf(id) }
        .map { it.copy(ansvarlige = it.ansvarlige - id) },
    udfoersler = udfoersler.filterNot { it.medlemId == id },
    indloesninger = indloesninger.filterNot { it.medlemId == id },
    begivenheder = begivenheder.map { it.copy(medlemmer = it.medlemmer - id) },
)

// ---------- Indkøb ----------

fun FamilieData.tilfoejVare(navn: String, id: String = nyId()): FamilieData {
    val renset = navn.trim().replace(Regex("\\s+"), " ")
    if (renset.isEmpty()) return this
    val noegle = renset.lowercase()
    val historik = varehistorik + (noegle to (varehistorik[noegle] ?: 0) + 1)
    val findes = varer.firstOrNull { it.navn.lowercase() == noegle }
    val nyeVarer = when {
        findes == null -> varer + Vare(id, renset)
        findes.koebt -> varer.filterNot { it.id == findes.id } + findes.copy(koebt = false)
        else -> varer // Står der allerede
    }
    return copy(varer = nyeVarer, varehistorik = historik)
}

fun FamilieData.skiftVare(id: String): FamilieData =
    copy(varer = varer.map { if (it.id == id) it.copy(koebt = !it.koebt) else it })

fun FamilieData.sletVare(id: String): FamilieData = copy(varer = varer.filterNot { it.id == id })

fun FamilieData.rydKoebte(): FamilieData = copy(varer = varer.filterNot { it.koebt })

/** Varer, familien ofte køber, som ikke allerede står på listen. */
fun FamilieData.vareforslag(antal: Int = 8): List<String> {
    val paaListen = varer.filterNot { it.koebt }.map { it.navn.lowercase() }.toSet()
    return varehistorik.entries
        .filter { it.key !in paaListen }
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .take(antal)
        .map { e -> e.key.replaceFirstChar { it.uppercase() } }
}

/** Listen som tekst, så den kan sendes i en besked. */
fun FamilieData.indkoebslisteSomTekst(): String {
    val mangler = varer.filterNot { it.koebt }
    if (mangler.isEmpty()) return "Indkøbslisten er tom."
    return "Indkøbsliste:\n" + mangler.joinToString("\n") { "• ${it.navn}" }
}

// ---------- Kalender ----------

fun Begivenhed.erPaa(dag: LocalDate): Boolean =
    if (ugentlig) dag >= dato && dag.dayOfWeek == dato.dayOfWeek else dag == dato

/** Dagens aftaler. Aftaler uden klokkeslæt ("hele dagen") kommer først. */
fun FamilieData.begivenhederPaa(dag: LocalDate): List<Begivenhed> =
    begivenheder.filter { it.erPaa(dag) }.sortedWith(compareBy({ it.tid ?: LocalTime.MIN }, { it.titel }))

/** De næste [antalDage] dage, der har aftaler, med aftalerne. */
fun FamilieData.kommendeDage(fra: LocalDate, antalDage: Int): List<Pair<LocalDate, List<Begivenhed>>> =
    (0 until antalDage)
        .map { fra.plusDays(it.toLong()) }
        .map { it to begivenhederPaa(it) }
        .filter { it.second.isNotEmpty() }

fun FamilieData.gemBegivenhed(b: Begivenhed): FamilieData = copy(begivenheder = begivenheder.erstat(b) { it.id })

fun FamilieData.sletBegivenhed(id: String): FamilieData = copy(begivenheder = begivenheder.filterNot { it.id == id })

// ---------- Hjælpere ----------

/** Udskifter elementet med samme nøgle, eller sætter det bagest, hvis det er nyt. */
private fun <T> List<T>.erstat(ny: T, noegle: (T) -> String): List<T> =
    if (any { noegle(it) == noegle(ny) }) map { if (noegle(it) == noegle(ny)) ny else it } else this + ny
