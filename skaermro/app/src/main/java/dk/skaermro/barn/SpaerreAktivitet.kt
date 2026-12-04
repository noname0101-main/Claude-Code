package dk.skaermro.barn

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.CompositionLocalProvider
import dk.skaermro.logik.Grund
import dk.skaermro.model.HaendelsesType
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
        enableEdgeToEdge()
        val appNavn = intent.getStringExtra(APP_NAVN) ?: "Appen"
        val grund = intent.getStringExtra(GRUND)?.let { runCatching { Grund.valueOf(it) }.getOrNull() } ?: Grund.BLOKERET
        val til = intent.getStringExtra(TIL)?.let { runCatching { LocalTime.parse(it) }.getOrNull() }

        val pakke = intent.getStringExtra(PAKKE)
        val ikoner = TelefonensIkoner(this)

        setContent {
            SkaermroTema(dynamisk = Lager(this).dynamiskeFarver) {
                BackHandler { tilStartskaermen() }
                CompositionLocalProvider(LocalIkonKilde provides ikoner) {
                    SpaerreSkaerm(
                        appNavn = appNavn,
                        grund = grund,
                        til = til,
                        kanBedeOmTid = grund == Grund.APP_GRAENSE || grund == Grund.DAGLIG_GRAENSE,
                        onBedOmTid = { sendAnmodning(appNavn) },
                        onHjem = { tilStartskaermen() },
                        pakke = pakke,
                    )
                }
            }
        }
    }

    private suspend fun sendAnmodning(appNavn: String): Boolean {
        val lager = Lager(this)
        val fid = lager.familieId ?: return false
        val bid = lager.barnId ?: return false
        if (!Sky.start(this)) return false
        val navn = lager.barnNavn ?: "Barnet"
        return runCatching {
            Sky.skrivHaendelse(fid, bid, HaendelsesType.ANMODNING, "$navn beder om mere tid i $appNavn.")
        }.isSuccess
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

        fun intent(ctx: Context, pakke: String, appNavn: String, grund: Grund, til: LocalTime?): Intent =
            Intent(ctx, SpaerreAktivitet::class.java)
                .putExtra(PAKKE, pakke)
                .putExtra(APP_NAVN, appNavn)
                .putExtra(GRUND, grund.name)
                .putExtra(TIL, til?.toString())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
    }
}
