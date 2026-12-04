package dk.familietavlen.data

import dk.familietavlen.model.FamilieData
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Gemmer familiens data som JSON i én fil. Filen skrives først til en
 * midlertidig fil og flyttes så på plads, så den aldrig står halvt skrevet,
 * hvis telefonen løber tør for strøm midt i det.
 */
class Lager(private val fil: File) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun hent(): FamilieData {
        if (!fil.exists()) return FamilieData()
        return try {
            json.decodeFromString(FamilieData.serializer(), fil.readText())
        } catch (e: Exception) {
            // Filen kan ikke læses. Gem den til side i stedet for at skrive oven i den.
            fil.copyTo(File(fil.parentFile, "${fil.name}.fejl-${System.currentTimeMillis()}"), overwrite = true)
            FamilieData()
        }
    }

    @Synchronized
    fun gem(data: FamilieData) {
        fil.parentFile?.mkdirs()
        val midlertidig = File(fil.parentFile, "${fil.name}.ny")
        midlertidig.writeText(json.encodeToString(FamilieData.serializer(), data))
        if (!midlertidig.renameTo(fil)) {
            midlertidig.copyTo(fil, overwrite = true)
            midlertidig.delete()
        }
    }
}
