package dk.skaermro.barn

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import dk.skaermro.logik.ANMODNING_PAUSE_MS
import dk.skaermro.logik.Anmodning
import dk.skaermro.logik.Grund
import dk.skaermro.logik.Kategori
import dk.skaermro.logik.anmodningFor
import dk.skaermro.logik.anmodningsTekst
import dk.skaermro.opsaetning.Lager
import dk.skaermro.sky.Sky
import dk.skaermro.ui.LocalIkonKilde
import dk.skaermro.ui.SpaerreSkaerm
import dk.skaermro.ui.TelefonensIkoner
import dk.skaermro.ui.tema.SkaermroTema
import java.time.LocalTime

/** Vises, når barnet åbner en app, der ikke er tilladt lige nu. */
class SpaerreAktivitet : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Appen er altid mørk, så statuslinjens ikoner skal altid være lyse.
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        val appNavn = intent.getStringExtra(APP_NAVN) ?: "Appen"
        val grund = intent.getStringExtra(GRUND)?.let { runCatching { Grund.valueOf(it) }.getOrNull() } ?: Grund.BLOKERET
        val til = intent.getStringExtra(TIL)?.let { runCatching { LocalTime.parse(it) }.getOrNull() }
        val kategori = Kategori.fra(intent.getStringExtra(KATEGORI))
        val anmodning = anmodningFor(grund)

        val pakke = intent.getStringExtra(PAKKE)
        val ikoner = TelefonensIkoner(this)

        setContent {
            SkaermroTema {
                BackHandler { tilStartskaermen() }
                CompositionLocalProvider(LocalIkonKilde provides ikoner) {
                    SpaerreSkaerm(
                        appNavn = appNavn,
                        grund = grund,
                        til = til,
                        anmodning = anmodning,
                        onBed = { if (anmodning != null) sendAnmodning(anmodning, pakke, appNavn) else false },
                        onHjem = { tilStartskaermen() },
                        pakke = pakke,
                        kategori = kategori,
                    )
                }
            }
        }
    }

    /**
     * Sender barnets anmodning til forældrene. Har barnet lige bedt om det
     * samme, sendes den ikke igen, men barnet får at vide, at den er sendt.
     */
    private suspend fun sendAnmodning(anmodning: Anmodning, pakke: String?, appNavn: String): Boolean {
        val lager = Lager(this)
        val fid = lager.familieId ?: return false
        val bid = lager.barnId ?: return false
        val noegle = "${anmodning.name}|${pakke ?: appNavn}"
        val nu = System.currentTimeMillis()
        if (nu - lager.sidsteAnmodning(noegle) in 0 until ANMODNING_PAUSE_MS) return true
        if (!Sky.start(this)) return false
        val navn = lager.barnNavn ?: "Barnet"
        return runCatching {
            Sky.skrivHaendelse(fid, bid, anmodning.type, anmodningsTekst(navn, anmodning, appNavn), pakke)
        }.onSuccess { lager.gemAnmodning(noegle, nu) }.isSuccess
    }

    private fun tilStartskaermen() {
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    companion object {
        private const val PAKKE = "pakke"
        private const val APP_NAVN = "appNavn"
        private const val GRUND = "grund"
        private const val TIL = "til"
        private const val KATEGORI = "kategori"

        fun intent(ctx: Context, pakke: String, appNavn: String, grund: Grund, til: LocalTime?, kategori: Kategori? = null): Intent =
            Intent(ctx, SpaerreAktivitet::class.java)
                .putExtra(PAKKE, pakke)
                .putExtra(APP_NAVN, appNavn)
                .putExtra(GRUND, grund.name)
                .putExtra(TIL, til?.toString())
                .putExtra(KATEGORI, kategori?.noegle)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
    }
}
