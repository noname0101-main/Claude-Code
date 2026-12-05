package dk.skaermro.model

import kotlinx.serialization.Serializable

/*
 * Det, der deles mellem forældrenes og barnets telefon gennem Firestore:
 *
 * familier/{familieId}                         Familie
 * familier/{familieId}/boern/{barnId}          Barn (med Regler, Status, apps og placering)
 * familier/{familieId}/boern/{barnId}/haendelser/{id}   Haendelse
 *
 * Firestore læses og skrives som Map-objekter (se sky/Konvertering.kt), så klasserne
 * her ikke afhænger af Firebase og kan testes direkte.
 */

/** Hvad forældrene har bestemt. Barnets telefon håndhæver det. */
@Serializable
data class Regler(
    /** Samlet skærmtid pr. dag i minutter. null = ingen grænse. */
    val dagligGraense: Int? = null,
    /** Grænse i minutter pr. app (pakkenavn → minutter). */
    val appGraenser: Map<String, Int> = emptyMap(),
    /** Apps, der slet ikke må åbnes. */
    val blokerede: List<String> = emptyList(),
    /** Sengetid, fx "20:30" til "07:00". Begge null = ingen sengetid. */
    val sengetidFra: String? = null,
    val sengetidTil: String? = null,
    /** Telefonen er sat på pause indtil dette tidspunkt (epoch-millisekunder). */
    val pauseTil: Long? = null,
    /** Ekstra minutter, der kun gælder på [ekstraDato] ("2026-12-04"). */
    val ekstraDato: String? = null,
    val ekstraMinutter: Int = 0,
    /** Apps, der altid må bruges, også ved pause og sengetid (fx en lommeregner eller skole-app). */
    val altidTilladte: List<String> = emptyList(),
    /**
     * Nye apps skal godkendes, før de kan åbnes. Tidspunktet (epoch-millisekunder),
     * hvor forældrene slog det til: apps, der var installeret før, er ikke "nye".
     * null = slået fra.
     */
    val nyeAppsFra: Long? = null,
    /** Apps, forældrene har sagt ja til: nye apps og apps i en spærret kategori. */
    val godkendte: List<String> = emptyList(),
    /** App-butikker (Play Butik, Galaxy Store …) og installation af apps kræver lov. */
    val butikLaast: Boolean = false,
    /** Forældrene har åbnet app-butikkerne indtil dette tidspunkt (epoch-millisekunder). */
    val butikAabenTil: Long? = null,
    /** Spærrede kategorier, fx "spil" og "sociale" (se logik/Kategori.kt). */
    val spaerredeKategorier: List<String> = emptyList(),
    /** Skoletid, fx "08:00" til "14:00" på [skoledage]. Begge null = ingen skoletid. */
    val skoletidFra: String? = null,
    val skoletidTil: String? = null,
    /** Ugedage med skoletid: 1 = mandag … 7 = søndag. */
    val skoledage: List<Int> = listOf(1, 2, 3, 4, 5),
)

/** En app og hvor længe den er brugt i dag. */
@Serializable
data class AppBrug(val pakke: String, val navn: String, val minutter: Int)

/** En installeret app, som barnet kan åbne. [kategori] er fx "spil" (se logik/Kategori.kt), hvis den kendes. */
@Serializable
data class AppInfo(val pakke: String, val navn: String, val kategori: String? = null)

/** Hvilke tilladelser barnets telefon har givet Skærmro. */
@Serializable
data class Beskyttelse(
    val brugsadgang: Boolean = false,
    val tilgaengelighed: Boolean = false,
    val administrator: Boolean = false,
    val placering: Boolean = false,
    val notifikationer: Boolean = false,
) {
    /** Uden de to første kan Skærmro hverken se skærmtid eller spærre apps. */
    val virker: Boolean get() = brugsadgang && tilgaengelighed
    val mangler: List<String>
        get() = buildList {
            if (!brugsadgang) add("Brugsadgang")
            if (!tilgaengelighed) add("Tilgængelighed")
            if (!administrator) add("Beskyttelse mod afinstallation")
            if (!placering) add("Placering")
            if (!notifikationer) add("Notifikationer")
        }
}

/** Det, barnets telefon fortæller om sig selv. */
@Serializable
data class Status(
    /** Hvornår status sidst blev sendt (epoch-millisekunder). */
    val opdateret: Long = 0,
    val skaermtidMinutter: Int = 0,
    val apps: List<AppBrug> = emptyList(),
    val batteri: Int? = null,
    val beskyttelse: Beskyttelse = Beskyttelse(),
    val version: String = "",
    /** Skærmtid i minutter for de seneste dage ("2026-12-03" → 95), også i dag. Dage uden målinger mangler. */
    val uge: Map<String, Int> = emptyMap(),
    /** Nye apps, der venter på, at forældrene siger ja (pakkenavne). */
    val venter: List<String> = emptyList(),
)

@Serializable
data class Placering(
    val lat: Double,
    val lng: Double,
    val noejagtighedMeter: Float,
    val tid: Long,
)

@Serializable
data class Enhed(val model: String, val android: Int)

data class Barn(
    val id: String,
    val navn: String,
    val emoji: String,
    val regler: Regler = Regler(),
    val status: Status? = null,
    val apps: List<AppInfo> = emptyList(),
    val placering: Placering? = null,
    val enhed: Enhed? = null,
    /** Barnets telefon er parret, når den har gjort krav på barnet. */
    val parret: Boolean = false,
    /** Hvornår forælderen sidst bad om en frisk placering. */
    val placeringOenskes: Long? = null,
)

data class Familie(
    val id: String,
    val navn: String,
    val foraeldre: List<String>,
    val foraeldreNavne: Map<String, String> = emptyMap(),
    val inviterede: List<String> = emptyList(),
)

enum class HaendelsesType(val noegle: String, val emoji: String) {
    PARRET("parret", "🔗"),
    NY_APP("ny_app", "📲"),
    BESKYTTELSE_FRA("beskyttelse_fra", "⚠️"),
    BESKYTTELSE_TIL("beskyttelse_til", "✅"),
    GRAENSE_NAAET("graense_naaet", "⏰"),
    /** Barnet beder om mere tid. */
    ANMODNING("anmodning", "🙋"),
    /** Barnet beder om lov til at bruge en app (ny, spærret eller i en spærret kategori). */
    GODKEND_APP("godkend_app", "🙏"),
    /** Barnet beder om lov til at hente en app i app-butikken. */
    BUTIK("butik", "🛒"),
    ;

    /** Barnet beder om noget, som forældrene kan svare ja eller nej til. */
    val erAnmodning: Boolean get() = this == ANMODNING || this == GODKEND_APP || this == BUTIK

    companion object {
        fun fra(noegle: String?): HaendelsesType = entries.firstOrNull { it.noegle == noegle } ?: BESKYTTELSE_FRA
    }
}

data class Haendelse(
    val id: String,
    val type: HaendelsesType,
    val tekst: String,
    val tid: Long,
    /** Den app, det handler om, hvis der er en. */
    val pakke: String? = null,
    /** Forældrenes svar på en anmodning: "ja" eller "nej". null = ikke besvaret. */
    val svar: String? = null,
)
