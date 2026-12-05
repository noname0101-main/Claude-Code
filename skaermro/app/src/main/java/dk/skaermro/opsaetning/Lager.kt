package dk.skaermro.opsaetning

import android.content.Context
import androidx.core.content.edit
import dk.skaermro.model.AppInfo
import dk.skaermro.model.Beskyttelse
import dk.skaermro.model.Regler
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

enum class Rolle { FORAELDER, BARN }

/**
 * Det, telefonen husker lokalt: om den er forælderens eller barnets, familiens
 * Firebase-opsætning, og (på barnets telefon) de seneste regler, så de også
 * virker uden internet.
 */
class Lager(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("skaermro", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    var rolle: Rolle?
        get() = prefs.getString("rolle", null)?.let { runCatching { Rolle.valueOf(it) }.getOrNull() }
        set(v) = prefs.edit { putString("rolle", v?.name) }

    var konfig: FirebaseKonfig?
        get() = prefs.getString("konfig", null)?.let { runCatching { json.decodeFromString(FirebaseKonfig.serializer(), it) }.getOrNull() }
        set(v) = prefs.edit { putString("konfig", v?.let { json.encodeToString(FirebaseKonfig.serializer(), it) }) }

    // Barnets telefon: hvilken familie og hvilket barn den hører til.
    var familieId: String?
        get() = prefs.getString("familieId", null)
        set(v) = prefs.edit { putString("familieId", v) }

    var barnId: String?
        get() = prefs.getString("barnId", null)
        set(v) = prefs.edit { putString("barnId", v) }

    var barnNavn: String?
        get() = prefs.getString("barnNavn", null)
        set(v) = prefs.edit { putString("barnNavn", v) }

    var regler: Regler
        get() = prefs.getString("regler", null)?.let { runCatching { json.decodeFromString(Regler.serializer(), it) }.getOrNull() } ?: Regler()
        set(v) = prefs.edit { putString("regler", json.encodeToString(Regler.serializer(), v)) }

    /** Apps, der var installeret sidst, så vi kan se, når der kommer en ny. */
    var kendteApps: List<AppInfo>?
        get() = prefs.getString("kendteApps", null)?.let { runCatching { json.decodeFromString(ListSerializer(AppInfo.serializer()), it) }.getOrNull() }
        set(v) = prefs.edit { putString("kendteApps", v?.let { json.encodeToString(ListSerializer(AppInfo.serializer()), it) }) }

    /**
     * Barnets telefon: apps, der var installeret, da forældrene slog "nye apps
     * skal godkendes" til ([grundFra] er reglens tidspunkt). Alle andre apps er nye.
     */
    var grundApps: Set<String>
        get() = prefs.getStringSet("grundApps", emptySet())!!
        set(v) = prefs.edit { putStringSet("grundApps", v) }

    var grundFra: Long?
        get() = prefs.getLong("grundFra", 0).takeIf { it != 0L }
        set(v) = prefs.edit { putLong("grundFra", v ?: 0) }

    /** Barnets telefon: hvornår barnet sidst bad om noget ("butik|com.android.vending" → tid). */
    fun sidsteAnmodning(noegle: String): Long = prefs.getLong("anmodning|$noegle", 0)

    fun gemAnmodning(noegle: String, tid: Long) = prefs.edit { putLong("anmodning|$noegle", tid) }

    var sidsteBeskyttelse: Beskyttelse?
        get() = prefs.getString("beskyttelse", null)?.let { runCatching { json.decodeFromString(Beskyttelse.serializer(), it) }.getOrNull() }
        set(v) = prefs.edit { putString("beskyttelse", v?.let { json.encodeToString(Beskyttelse.serializer(), it) }) }

    /** Barnets telefon: skærmtid for tidligere dage ("2026-12-03" → 95). De ændrer sig ikke, så de regnes kun ud én gang. */
    var dagsforbrug: Map<String, Int>
        get() = prefs.getString("dagsforbrug", null)?.let {
            runCatching { json.decodeFromString(MapSerializer(String.serializer(), Int.serializer()), it) }.getOrNull()
        } ?: emptyMap()
        set(v) = prefs.edit { putString("dagsforbrug", json.encodeToString(MapSerializer(String.serializer(), Int.serializer()), v)) }

    /** Barnets telefon: apps, hvis logo allerede er sendt til familien. Hører til barnet, så en ny parring sender dem igen. */
    fun sendteIkoner(barnId: String): Set<String> = prefs.getStringSet("ikoner|$barnId", emptySet())!!

    fun gemSendteIkoner(barnId: String, pakker: Set<String>) = prefs.edit { putStringSet("ikoner|$barnId", pakker) }

    /** Farver fra baggrundsbilledet (Material You) på Android 12 og nyere. */
    var dynamiskeFarver: Boolean
        get() = prefs.getBoolean("dynamiskeFarver", true)
        set(v) = prefs.edit { putBoolean("dynamiskeFarver", v) }

    /** Hvilke grænser der allerede er meldt til forældrene i dag ("2026-12-04|com.youtube"). */
    fun erMeldt(noegle: String): Boolean = prefs.getStringSet("meldt", emptySet())!!.contains(noegle)

    fun meld(noegle: String, dag: String) = prefs.edit {
        val beholdte = prefs.getStringSet("meldt", emptySet())!!.filter { it.startsWith(dag) }.toSet()
        putStringSet("meldt", beholdte + noegle)
    }

    // Forælderens telefon: tidspunktet for den sidste hændelse, der er vist som notifikation.
    var sidstSetHaendelse: Long
        get() = prefs.getLong("sidstSetHaendelse", 0)
        set(v) = prefs.edit { putLong("sidstSetHaendelse", v) }

    fun glemAlt() = prefs.edit { clear() }
}
