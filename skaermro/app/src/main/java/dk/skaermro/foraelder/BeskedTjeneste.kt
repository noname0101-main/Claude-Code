package dk.skaermro.foraelder

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dk.skaermro.Notifikationer
import dk.skaermro.R
import dk.skaermro.model.Barn
import dk.skaermro.opsaetning.Lager
import dk.skaermro.opsaetning.Rolle
import dk.skaermro.sky.Sky
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Holder forbindelsen til familiens Firestore åben på forælderens telefon,
 * så beskeder fra børnene vises med det samme, fx når et barn beder om mere
 * tid. Firebase kan ikke sende push-beskeder uden en server, så telefonen
 * lytter selv, ligesom fx ntfy gør.
 *
 * Kører som forgrundstjeneste med en lille, stille notifikation. Kører den
 * ikke (fordi den er slået fra i Indstillinger, eller fordi telefonen har
 * lukket den), kigger [HaendelsesArbejder] stadig efter beskeder hvert kvarter.
 */
class BeskedTjeneste : Service() {

    private val omraade = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var lytter: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        koerer = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android kræver, at tjenesten går i forgrunden, også hvis den stopper igen med det samme.
        val forgrund = runCatching {
            ServiceCompat.startForeground(
                this,
                ID_FORBINDELSE,
                notifikation(),
                if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
            )
        }.isSuccess
        if (!forgrund || !skalKoere(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (lytter?.isActive != true) lytter = omraade.launch { lyt() }
        return START_STICKY
    }

    override fun onDestroy() {
        koerer = false
        omraade.cancel()
        super.onDestroy()
    }

    private suspend fun lyt() {
        var vent = FOERSTE_PAUSE_MS
        while (true) {
            val start = System.currentTimeMillis()
            try {
                if (!skalKoere(this)) {
                    stopSelf()
                    return
                }
                val familier = Sky.mineFamilier()
                // Lyttene kører, indtil der sker en fejl (fx ingen forbindelse eller logget ud).
                coroutineScope { familier.forEach { f -> launch { lytTilFamilie(f.id) } } }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Prøv igen om lidt.
            }
            if (System.currentTimeMillis() - start > 10 * 60_000L) vent = FOERSTE_PAUSE_MS
            delay(vent)
            vent = (vent * 2).coerceAtMost(MAKS_PAUSE_MS)
        }
    }

    private suspend fun lytTilFamilie(fid: String) = coroutineScope {
        val boern = MutableStateFlow<Map<String, Barn>?>(null)
        launch {
            Sky.lytTilBoern(fid).collect { liste ->
                boern.value = liste.associateBy { it.id }
                Beskeder.ryd(this@BeskedTjeneste, liste)
            }
        }
        // Ét lyttende øre pr. barn. Kommer der et barn til, eller forsvinder et, startes de forfra.
        boern.filterNotNull().map { it.keys }.distinctUntilChanged().collectLatest { ids ->
            coroutineScope {
                for (bid in ids) {
                    launch {
                        Sky.lytTilNyeHaendelser(fid, bid).collect { billede ->
                            val barn = boern.value?.get(bid) ?: return@collect
                            Beskeder.besvaret(this@BeskedTjeneste, bid, billede.besvarede)
                            Beskeder.vis(this@BeskedTjeneste, billede.nye.map { Beskeder.Fund(fid, barn, it, billede.alle) }, billede.live)
                        }
                    }
                }
            }
        }
    }

    private fun notifikation(): Notification = NotificationCompat.Builder(this, Notifikationer.KANAL_FORBINDELSE)
        .setSmallIcon(R.drawable.ic_notifikation)
        .setContentTitle("Klar til beskeder fra børnene")
        .setContentText("Du får besked med det samme, når et barn beder om noget.")
        .setOngoing(true)
        .setShowWhen(false)
        .setPriority(NotificationCompat.PRIORITY_MIN)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
        .setContentIntent(Notifikationer.aabnApp(this))
        .build()

    companion object {
        private const val ID_FORBINDELSE = 5
        private const val FOERSTE_PAUSE_MS = 5_000L
        private const val MAKS_PAUSE_MS = 5 * 60_000L

        /** Kører tjenesten i denne proces lige nu? */
        @Volatile
        var koerer = false
            private set

        /** Forælderens telefon, logget ind, og beskeder med det samme er slået til. */
        fun skalKoere(ctx: Context): Boolean {
            val lager = Lager(ctx)
            if (lager.rolle != Rolle.FORAELDER || !lager.beskederStraks) return false
            if (!Sky.start(ctx)) return false
            val b = Sky.bruger ?: return false
            return !b.isAnonymous
        }

        /** Starter tjenesten, hvis den skal køre, og stopper den ellers. */
        fun opdater(ctx: Context) {
            val intent = Intent(ctx, BeskedTjeneste::class.java)
            if (!skalKoere(ctx)) {
                if (koerer) ctx.stopService(intent)
                return
            }
            if (koerer) return
            try {
                ContextCompat.startForegroundService(ctx, intent)
            } catch (_: Exception) {
                // Fra Android 12 må en app i baggrunden ikke altid starte en forgrundstjeneste
                // (det må den, hvis den er undtaget fra batterioptimering). Så tager HaendelsesArbejder over.
            }
        }
    }
}
