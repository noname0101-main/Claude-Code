package dk.skaermro.barn

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dk.skaermro.BuildConfig
import dk.skaermro.logik.MINUT
import dk.skaermro.model.AppBrug
import dk.skaermro.model.Beskyttelse
import dk.skaermro.model.HaendelsesType
import dk.skaermro.model.Status
import dk.skaermro.opsaetning.Lager
import dk.skaermro.sky.Sky
import java.util.concurrent.TimeUnit

/**
 * Sender barnets status til forældrene hvert kvarter (og med det samme, når
 * der sker noget): skærmtid pr. app, installerede apps, batteri, placering og
 * om beskyttelsen virker. Fortæller også om nye apps og om beskyttelsen er
 * slået fra.
 */
class StatusArbejder(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val lager = Lager(ctx)
        val fid = lager.familieId ?: return Result.success()
        val bid = lager.barnId ?: return Result.success()
        if (!Sky.start(ctx) || Sky.bruger == null) return Result.success()
        val navn = lager.barnNavn ?: "Barnet"

        return try {
            val altid = Telefon.altidTilladt(ctx)
            val forbrug = Telefon.forbrugIDag(ctx).filterKeys { it !in altid }
            val apps = Telefon.installeredeApps(ctx)
            val beskyttelse = Telefon.beskyttelse(ctx)

            val status = Status(
                opdateret = System.currentTimeMillis(),
                skaermtidMinutter = (forbrug.values.sum() / MINUT).toInt(),
                apps = forbrug.entries
                    .sortedByDescending { it.value }
                    .take(20)
                    .map { AppBrug(it.key, Telefon.appNavn(ctx, it.key), (it.value / MINUT).toInt()) }
                    .filter { it.minutter > 0 },
                batteri = Telefon.batteri(ctx),
                beskyttelse = beskyttelse,
                version = BuildConfig.VERSION_NAME,
            )

            // Nye apps siden sidst
            val kendte = lager.kendteApps
            if (kendte != null) {
                val gamle = kendte.map { it.pakke }.toSet()
                for (ny in apps.filter { it.pakke !in gamle }) {
                    Sky.skrivHaendelse(fid, bid, HaendelsesType.NY_APP, "$navn har installeret ${ny.navn}.")
                }
            }

            meldBeskyttelse(fid, bid, navn, lager.sidsteBeskyttelse, beskyttelse)

            val placering = if (beskyttelse.placering) Telefon.placering(ctx) else null
            Sky.sendStatus(fid, bid, status, apps.takeIf { it != kendte }, placering)
            lager.kendteApps = apps
            lager.sidsteBeskyttelse = beskyttelse
            Result.success()
        } catch (e: Exception) {
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    private suspend fun meldBeskyttelse(fid: String, bid: String, navn: String, foer: Beskyttelse?, nu: Beskyttelse) {
        if (foer == null) return
        val slaaetFra = buildList {
            if (foer.tilgaengelighed && !nu.tilgaengelighed) add("tilgængelighed (spærring af apps)")
            if (foer.brugsadgang && !nu.brugsadgang) add("brugsadgang (måling af skærmtid)")
            if (foer.administrator && !nu.administrator) add("beskyttelse mod afinstallation")
            if (foer.placering && !nu.placering) add("placering")
        }
        if (slaaetFra.isNotEmpty()) {
            Sky.skrivHaendelse(fid, bid, HaendelsesType.BESKYTTELSE_FRA, "På ${navn}s telefon er ${slaaetFra.joinToString(", ")} slået fra.")
        }
        if (!foer.virker && nu.virker) {
            Sky.skrivHaendelse(fid, bid, HaendelsesType.BESKYTTELSE_TIL, "Skærmro virker igen på ${navn}s telefon.")
        }
    }

    companion object {
        const val PERIODISK = "status-periodisk"
        private const val NU = "status-nu"

        private val net = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun planlaeg(ctx: Context) {
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
                PERIODISK,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<StatusArbejder>(15, TimeUnit.MINUTES).setConstraints(net).build(),
            )
        }

        fun nu(ctx: Context) {
            WorkManager.getInstance(ctx).enqueueUniqueWork(
                NU,
                ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<StatusArbejder>().setConstraints(net).build(),
            )
        }
    }
}
