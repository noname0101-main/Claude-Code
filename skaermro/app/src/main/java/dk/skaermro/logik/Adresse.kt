package dk.skaermro.logik

/*
 * E-mailadresser og telefonnumre, som forældre logger ind og inviteres med.
 * Ren Kotlin, så det kan testes uden en telefon.
 */

private val emailMoenster = Regex("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")

fun erEmail(tekst: String): Boolean = emailMoenster.matches(tekst.trim())

/**
 * Et telefonnummer i den form, Firebase bruger (+4512345678). Danske numre kan
 * skrives uden +45. Mellemrum, bindestreger og parenteser fjernes.
 * null, hvis det ikke ligner et telefonnummer.
 */
fun normaliserTelefon(tekst: String): String? {
    var t = tekst.trim().replace(Regex("[\\s\\-().]"), "")
    if (t.startsWith("00")) t = "+" + t.removePrefix("00")
    if (Regex("^\\d{8}$").matches(t)) t = "+45$t"
    return t.takeIf { Regex("^\\+[1-9]\\d{7,14}$").matches(it) }
}

/** En invitation står på en e-mail med små bogstaver eller et telefonnummer. null, hvis det er ingen af delene. */
fun invitationsadresse(tekst: String): String? = when {
    erEmail(tekst) -> tekst.trim().lowercase()
    else -> normaliserTelefon(tekst)
}

/** +4512345678 → +45 12 34 56 78. Andre lande vises, som de er. */
fun visTelefon(nummer: String): String =
    if (nummer.startsWith("+45") && nummer.length == 11) {
        "+45 " + nummer.drop(3).chunked(2).joinToString(" ")
    } else {
        nummer
    }
