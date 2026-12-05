package dk.skaermro.foraelder

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dk.skaermro.sky.Sky
import java.util.concurrent.TimeUnit

/**
 * Forælderens telefon kigger hvert kvarter efter nye hændelser fra børnenes
 * telefoner og viser dem som notifikationer. Det er reserven: normalt lytter
 * [BeskedTjeneste] og viser dem med det samme. Lukker telefonen tjenesten,
 * prøver arbejderen også at starte den igen.
 */
class HaendelsesArbejder(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        if (!Sky.start(ctx) || Sky.bruger == null) return Result.success()
        BeskedTjeneste.opdater(ctx)
        // Tjenesten lytter allerede og viser beskederne med det samme.
        if (BeskedTjeneste.koerer) return Result.success()
        return try {
            val fund = Sky.nyeHaendelser(Beskeder.graense(ctx)).flatMap { b ->
                b.haendelser.map { Beskeder.Fund(b.fid, b.barn, it, b.haendelser) }
            }
            Beskeder.vis(ctx, fund, live = false)
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    companion object {
        private const val NAVN = "haendelser"

        fun planlaeg(ctx: Context) {
            WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(
                NAVN,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<HaendelsesArbejder>(15, TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build(),
            )
        }

        fun stop(ctx: Context) = WorkManager.getInstance(ctx).cancelUniqueWork(NAVN)
    }
}
