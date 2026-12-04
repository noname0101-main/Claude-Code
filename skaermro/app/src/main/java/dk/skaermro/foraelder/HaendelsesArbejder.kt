package dk.skaermro.foraelder

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dk.skaermro.Notifikationer
import dk.skaermro.model.HaendelsesType
import dk.skaermro.opsaetning.Lager
import dk.skaermro.sky.Sky
import java.util.concurrent.TimeUnit

/**
 * Forælderens telefon kigger hvert kvarter efter nye hændelser fra børnenes
 * telefoner og viser dem som notifikationer. Push-beskeder ville kræve en
 * server; det gør det her ikke.
 */
class HaendelsesArbejder(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val lager = Lager(ctx)
        if (!Sky.start(ctx) || Sky.bruger == null) return Result.success()
        val efter = lager.sidstSetHaendelse
        if (efter == 0L) {
            // Første gang: vis ikke alt det gamle.
            lager.sidstSetHaendelse = System.currentTimeMillis()
            return Result.success()
        }
        return try {
            val nye = Sky.nyeHaendelser(efter).sortedBy { it.second.tid }
            // Forælderen ved godt, at telefonen lige er blevet parret.
            val vis = nye.filter { it.second.type != HaendelsesType.PARRET }
            if (vis.size > MAKS) {
                val navne = vis.map { it.first.navn }.distinct().joinToString(" og ")
                Notifikationer.haendelse(ctx, OVERSIGT_ID, "${vis.size} nye beskeder", "Fra $navne. Åbn Skærmro for at se dem.")
            } else {
                for ((barn, h) in vis) {
                    Notifikationer.haendelse(ctx, h.id.hashCode(), "${h.type.emoji} ${barn.emoji} ${barn.navn}", h.tekst)
                }
            }
            nye.maxOfOrNull { it.second.tid }?.let { lager.sidstSetHaendelse = maxOf(it, efter) }
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    companion object {
        private const val NAVN = "haendelser"
        private const val MAKS = 4
        private const val OVERSIGT_ID = 2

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
