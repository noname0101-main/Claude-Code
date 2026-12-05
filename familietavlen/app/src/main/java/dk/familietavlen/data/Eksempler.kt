package dk.familietavlen.data

import dk.familietavlen.model.Begivenhed
import dk.familietavlen.model.Beloenning
import dk.familietavlen.model.FamilieData
import dk.familietavlen.model.Indloesning
import dk.familietavlen.model.Medlem
import dk.familietavlen.model.Opgave
import dk.familietavlen.model.Udfoersel
import dk.familietavlen.model.Vare
import java.time.LocalDate
import java.time.LocalTime

/** En opdigtet familie, så man kan se, hvordan appen virker, før man skriver sin egen ind. */
fun eksempelFamilie(idag: LocalDate): FamilieData {
    val mor = Medlem("mor", "Mor", "👩", farve = 4, erBarn = false)
    val far = Medlem("far", "Far", "👨", farve = 3, erBarn = false)
    val emma = Medlem("emma", "Emma", "👧", farve = 6, erBarn = true)
    val oskar = Medlem("oskar", "Oskar", "👦", farve = 1, erBarn = true)

    val hverDag = (1..7).toSet()
    val opgaver = listOf(
        Opgave("seng", "Red seng", listOf(emma.id, oskar.id), point = 2, ugedage = hverDag),
        Opgave("bord", "Dæk bord", listOf(emma.id), point = 5, ugedage = setOf(1, 3, 5, 7)),
        Opgave("opvask", "Tøm opvaskemaskinen", listOf(oskar.id), point = 5, ugedage = setOf(2, 4, 6)),
        Opgave("hund", "Gå tur med Bølle", emptyList(), point = 5, ugedage = hverDag),
        Opgave("stue", "Støvsug stuen", emptyList(), point = 10, ugedage = setOf(6)),
        Opgave("vaerelse", "Ryd op på værelset", listOf(emma.id, oskar.id), point = 10, ugedage = setOf(7)),
        Opgave("flasker", "Aflevér flasker", listOf(far.id), point = 0, frist = idag.plusDays(3)),
        Opgave("tandlaege", "Bestil tid hos tandlægen", listOf(mor.id), point = 0, frist = idag.plusDays(5)),
    )

    // Lidt point fra de sidste dage, så pointtavlen ikke er tom.
    val udfoersler = buildList {
        var n = 0
        fun gjort(o: Opgave, m: Medlem, dageSiden: Long) =
            add(Udfoersel("u${n++}", o.id, m.id, idag.minusDays(dageSiden), o.point, o.titel))
        val (seng, bord, opvask, hund, stue, vaerelse) = opgaver
        for (d in 1L..6L) {
            gjort(seng, emma, d)
            if (d != 3L) gjort(seng, oskar, d)
        }
        gjort(seng, emma, 0)
        gjort(bord, emma, 2); gjort(bord, emma, 4)
        gjort(opvask, oskar, 1); gjort(opvask, oskar, 3); gjort(opvask, oskar, 5)
        gjort(hund, emma, 1); gjort(hund, oskar, 2); gjort(hund, emma, 3); gjort(hund, oskar, 4)
        gjort(stue, oskar, 6)
        gjort(vaerelse, emma, 5); gjort(vaerelse, oskar, 5)
    }

    val beloenninger = listOf(
        Beloenning("is", "Is", "🍦", 15),
        Beloenning("skaerm", "30 min ekstra skærmtid", "📱", 20),
        Beloenning("oppe", "Blive oppe en halv time længere", "🌙", 25),
        Beloenning("mad", "Vælge aftensmad", "🍕", 30),
        Beloenning("bio", "Biograftur", "🎬", 100),
    )

    return FamilieData(
        medlemmer = listOf(mor, far, emma, oskar),
        opgaver = opgaver,
        udfoersler = udfoersler,
        varer = listOf(
            Vare("v1", "Mælk"), Vare("v2", "Rugbrød"), Vare("v3", "Bananer"),
            Vare("v4", "Havregryn"), Vare("v5", "Kaffe"), Vare("v6", "Smør", koebt = true),
        ),
        varehistorik = mapOf(
            "mælk" to 12, "rugbrød" to 10, "æg" to 8, "bananer" to 7, "ost" to 6, "agurk" to 5,
            "kaffe" to 5, "pasta" to 4, "toiletpapir" to 3, "havregryn" to 3, "smør" to 3, "gulerødder" to 2,
        ),
        begivenheder = listOf(
            Begivenhed("fodbold", "Fodbold", idag, LocalTime.of(16, 30), listOf(oskar.id), ugentlig = true,
                note = "Husk benskinner"),
            Begivenhed("svoem", "Svømning", idag.plusDays(2), LocalTime.of(17, 0), listOf(emma.id), ugentlig = true),
            Begivenhed("moede", "Forældremøde", idag.plusDays(1), LocalTime.of(19, 0), listOf(mor.id)),
            Begivenhed("foedsel", "Fødselsdag hos Sofie", idag.plusDays(3), LocalTime.of(14, 0), listOf(emma.id),
                note = "Gave er købt"),
            Begivenhed("mormor", "Middag hos mormor", idag.plusDays(4), LocalTime.of(18, 0),
                listOf(mor.id, far.id, emma.id, oskar.id)),
            Begivenhed("skolefri", "Skolefri", idag.plusDays(8), null, listOf(emma.id, oskar.id)),
        ),
        beloenninger = beloenninger,
        indloesninger = listOf(Indloesning("i1", emma.id, "🍦 Is", 15, idag.minusDays(2))),
    )
}

private operator fun <T> List<T>.component6(): T = this[5]
