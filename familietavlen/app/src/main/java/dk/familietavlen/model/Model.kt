package dk.familietavlen.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

/*
 * Alt, hvad Familietavlen husker. Det hele gemmes som én JSON-fil på telefonen
 * (se data/Lager.kt). Datoer gemmes som "2026-12-04" og klokkeslæt som "16:30".
 */

typealias Dato = @Serializable(with = DatoSerializer::class) LocalDate
typealias Klokken = @Serializable(with = KlokkenSerializer::class) LocalTime

@Serializable
data class Medlem(
    val id: String,
    val navn: String,
    val emoji: String,
    /** Plads i [Farver.medlemsfarver]. */
    val farve: Int,
    val erBarn: Boolean,
)

@Serializable
data class Opgave(
    val id: String,
    val titel: String,
    /** Hvem der skal gøre det. Tom liste betyder "hvem som helst". */
    val ansvarlige: List<String> = emptyList(),
    val point: Int = 5,
    /** Ugedage (1 = mandag … 7 = søndag), hvor opgaven skal gøres. Tom = engangsopgave. */
    val ugedage: Set<Int> = emptySet(),
    /** Seneste dag for en engangsopgave, hvis den har en frist. */
    val frist: Dato? = null,
)

/** Én gang, nogen har lavet en opgave. Giver point. */
@Serializable
data class Udfoersel(
    val id: String,
    val opgaveId: String,
    val medlemId: String,
    val dato: Dato,
    val point: Int,
    val titel: String,
)

@Serializable
data class Vare(
    val id: String,
    val navn: String,
    val koebt: Boolean = false,
)

@Serializable
data class Begivenhed(
    val id: String,
    val titel: String,
    val dato: Dato,
    val tid: Klokken? = null,
    val medlemmer: List<String> = emptyList(),
    /** Gentages samme ugedag hver uge fra [dato]. */
    val ugentlig: Boolean = false,
    val note: String = "",
)

@Serializable
data class Beloenning(
    val id: String,
    val titel: String,
    val emoji: String,
    val pris: Int,
)

/** Når nogen bruger point på en belønning. */
@Serializable
data class Indloesning(
    val id: String,
    val medlemId: String,
    val titel: String,
    val point: Int,
    val dato: Dato,
)

@Serializable
data class FamilieData(
    val version: Int = 1,
    val medlemmer: List<Medlem> = emptyList(),
    val opgaver: List<Opgave> = emptyList(),
    val udfoersler: List<Udfoersel> = emptyList(),
    val varer: List<Vare> = emptyList(),
    /** Hvor mange gange hver vare er sat på listen (nøglen er med små bogstaver). Bruges til forslag. */
    val varehistorik: Map<String, Int> = emptyMap(),
    val begivenheder: List<Begivenhed> = emptyList(),
    val beloenninger: List<Beloenning> = emptyList(),
    val indloesninger: List<Indloesning> = emptyList(),
) {
    fun medlem(id: String): Medlem? = medlemmer.firstOrNull { it.id == id }
}

object DatoSerializer : KSerializer<LocalDate> {
    override val descriptor = PrimitiveSerialDescriptor("Dato", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: LocalDate) = encoder.encodeString(value.toString())
    override fun deserialize(decoder: Decoder): LocalDate = LocalDate.parse(decoder.decodeString())
}

object KlokkenSerializer : KSerializer<LocalTime> {
    override val descriptor = PrimitiveSerialDescriptor("Klokken", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: LocalTime) =
        encoder.encodeString(String.format(Locale.ROOT, "%02d:%02d", value.hour, value.minute))
    override fun deserialize(decoder: Decoder): LocalTime = LocalTime.parse(decoder.decodeString())
}
