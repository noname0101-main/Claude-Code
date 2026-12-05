package dk.skaermro.logik

import dk.skaermro.model.Barn

/** Hvor godt en telefon, eller hele familien, er beskyttet. Den værste vinder. */
enum class Niveau { INGEN, BESKYTTET, DELVIST, IKKE_BESKYTTET }

/** Den store status øverst på skærmen, fx "Beskyttet" og en linje om hvorfor. */
data class Beskyttelsesstatus(val niveau: Niveau, val titel: String, val tekst: String)

/** Én telefons status. */
fun telefonstatus(barn: Barn, nuMs: Long): Beskyttelsesstatus {
    val s = barn.status
    return when {
        !barn.parret -> Beskyttelsesstatus(Niveau.INGEN, "Ikke forbundet", "${barn.navn}s telefon er ikke forbundet endnu")
        s == null -> Beskyttelsesstatus(Niveau.IKKE_BESKYTTET, "Ikke beskyttet", "${barn.navn}s telefon mangler tilladelser")
        !s.beskyttelse.virker -> Beskyttelsesstatus(Niveau.IKKE_BESKYTTET, "Ikke beskyttet", "Beskyttelsen er slået fra på ${barn.navn}s telefon")
        erTavs(s.opdateret, nuMs) -> Beskyttelsesstatus(Niveau.DELVIST, "Ikke hørt fra telefonen", "${barn.navn}s telefon meldte sig sidst ${sidenTekst(s.opdateret, nuMs)}")
        else -> Beskyttelsesstatus(Niveau.BESKYTTET, "Beskyttet", "Aktiv ${sidenTekst(s.opdateret, nuMs)}")
    }
}

/** Hele familiens status: den telefon, der har det værst, bestemmer. */
fun familiestatus(boern: List<Barn>, nuMs: Long): Beskyttelsesstatus {
    if (boern.isEmpty()) return Beskyttelsesstatus(Niveau.INGEN, "Ingen børn endnu", "Tilføj et barn for at komme i gang")
    val alle = boern.map { it to telefonstatus(it, nuMs) }
    fun med(n: Niveau) = alle.filter { it.second.niveau == n }

    val ikke = med(Niveau.IKKE_BESKYTTET)
    if (ikke.isNotEmpty()) {
        val tekst = if (ikke.size == 1) ikke.single().second.tekst else "${ikke.size} telefoner er ikke beskyttet"
        return Beskyttelsesstatus(Niveau.IKKE_BESKYTTET, "Ikke beskyttet", tekst)
    }
    val uforbundne = med(Niveau.INGEN)
    if (uforbundne.size == alle.size) {
        return Beskyttelsesstatus(
            Niveau.INGEN,
            "Ikke forbundet",
            if (alle.size == 1) "Forbind ${alle.single().first.navn}s telefon med en QR-kode" else "Forbind børnenes telefoner med en QR-kode",
        )
    }
    val delvist = med(Niveau.DELVIST) + uforbundne
    if (delvist.isNotEmpty()) {
        return Beskyttelsesstatus(Niveau.DELVIST, "Delvist beskyttet", delvist.first().second.tekst)
    }
    return Beskyttelsesstatus(
        Niveau.BESKYTTET,
        "Beskyttet",
        if (alle.size == 1) "${alle.single().first.navn}s telefon er beskyttet" else "Alle ${alle.size} telefoner er beskyttet",
    )
}
