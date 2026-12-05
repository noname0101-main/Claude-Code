package dk.skaermro.barn

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dk.skaermro.BuildConfig
import dk.skaermro.Notifikationer
import dk.skaermro.logik.MINUT
import dk.skaermro.logik.venterPaaLov
import dk.skaermro.model.AppBrug
import dk.skaermro.model.Beskyttelse
import dk.skaermro.model.HaendelsesType
import dk.skaermro.model.Status
import dk.skaermro.opsaetning.Lager
import dk.skaermro.sky.Sky
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/**
 * Sender barnets status til forældrene hvert kvarter (og med det samme, når
 * der sker noget): skærmtid pr. app, installerede apps, batteri, placering og
 * om beskyttelsen virker. Fortæller også om nye apps og om beskyttelsen er
 * slået fra.
 */
class StatusArbejder(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    /** Kun på Android 11 og ældre, hvor et hastejob kører som forgrundstjeneste med en notifikation. */
    override suspend fun getForegroundInfo(): ForegroundInfo =
        ForegroundInfo(Notifikationer.ID_SENDER, Notifikationer.sender(applicationContext))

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
            val kendskab = Kendskab(ctx, lager)
            val apps = Telefon.installeredeApps(ctx).map { it.copy(kategori = kendskab.kategori(it.pakke)?.noegle) }
            val beskyttelse = Telefon.beskyttelse(ctx)
            val regler = lager.regler
            val grundlag = kendskab.grundlag(regler)
            val venter = venterPaaLov(apps.map { it.pakke }, grundlag, regler)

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
                venter = venter,
            )
            val idag = (forbrug.values.sum() / MINUT).toInt()
            val medUge = status.copy(uge = Telefon.tidligereDage(ctx, lager, altid) + (LocalDate.now().toString() to idag))

            // Nye apps siden sidst
            val kendte = lager.kendteApps
            if (kendte != null) {
                val gamle = kendte.map { it.pakke }.toSet()
                for (ny in apps.filter { it.pakke !in gamle }) {
                    val tekst = if (ny.pakke in venter) {
                        "$navn har installeret ${ny.navn}. Den kan først bruges, når I siger ja."
                    } else {
                        "$navn har installeret ${ny.navn}."
                    }
                    Sky.skrivHaendelse(fid, bid, HaendelsesType.NY_APP, tekst, ny.pakke)
                }
            }

            meldBeskyttelse(fid, bid, navn, lager.sidsteBeskyttelse, beskyttelse)

            val placering = if (beskyttelse.placering) Telefon.placering(ctx) else null
            Sky.sendStatus(fid, bid, medUge, apps.takeIf { it != kendte }, placering)
            lager.kendteApps = apps
            lager.sidsteBeskyttelse = beskyttelse
            sendIkoner(lager, fid, bid, apps.map { it.pakke })
            Result.success()
        } catch (e: Exception) {
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    /**
     * Sender logoerne for de apps, forældrene ikke har fået endnu. Går det galt
     * (fx fordi familiens sikkerhedsregler er fra før logoerne), prøver vi igen
     * næste gang, uden at resten af status lider under det.
     */
    private suspend fun sendIkoner(lager: Lager, fid: String, bid: String, pakker: List<String>) {
        val sendt = lager.sendteIkoner(bid)
        val mangler = pakker.filter { it !in sendt }.take(60)
        if (mangler.isEmpty()) return
        val ikoner = mangler.mapNotNull { p -> Telefon.ikon(applicationContext, p)?.let { p to it } }
        runCatching { Sky.sendIkoner(fid, bid, ikoner) }
            .onSuccess { lager.gemSendteIkoner(bid, sendt + mangler) }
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
                // Et hastejob, så forældrene får besked med det samme om en ny app eller slået-fra-beskyttelse.
                OneTimeWorkRequestBuilder<StatusArbejder>()
                    .setConstraints(net)
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .build(),
            )
        }
    }
}
