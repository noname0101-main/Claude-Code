package dk.skaermro.barn

import android.app.admin.DevicePolicyManager
import android.content.Context
import androidx.work.WorkManager
import dk.skaermro.Notifikationer
import dk.skaermro.model.HaendelsesType
import dk.skaermro.opsaetning.Lager
import dk.skaermro.opsaetning.QrIndhold
import dk.skaermro.opsaetning.Rolle
import dk.skaermro.sky.Sky

/** At gøre en telefon til barnets, og at slippe den igen. */
object Barnetilstand {

    suspend fun par(ctx: Context, qr: QrIndhold): String {
        val navn = Sky.parTelefon(ctx, qr, Telefon.enhed())
        Lager(ctx).apply {
            rolle = Rolle.BARN
            konfig = qr.konfig.copy(webKlientId = null)
            familieId = qr.familieId
            barnId = qr.barnId
            barnNavn = navn
            kendteApps = null
            sidsteBeskyttelse = null
        }
        runCatching {
            Sky.skrivHaendelse(qr.familieId!!, qr.barnId!!, HaendelsesType.PARRET, "${ejefald(navn)} telefon (${Telefon.enhed().model}) er forbundet.")
        }
        StatusArbejder.planlaeg(ctx)
        return navn
    }

    /** Forælderen har fjernet telefonen: hold op med at spærre, og tillad at appen afinstalleres. */
    fun afbryd(ctx: Context) {
        Lager(ctx).apply {
            familieId = null
            barnId = null
            regler = dk.skaermro.model.Regler()
            kendteApps = null
            sidsteBeskyttelse = null
        }
        WorkManager.getInstance(ctx).cancelUniqueWork(StatusArbejder.PERIODISK)
        Notifikationer.skjulAktiv(ctx)
        runCatching {
            ctx.getSystemService(DevicePolicyManager::class.java).removeActiveAdmin(Telefon.adminKomponent(ctx))
        }
        runCatching { Sky.logUd() }
        Notifikationer.haendelse(ctx, 2, "Skærmro er slået fra", "Telefonen er ikke længere forbundet til forældrenes telefon. Du kan afinstallere Skærmro.")
    }

    fun ejefald(navn: String): String = if (navn.lowercase().endsWith("s") || navn.lowercase().endsWith("x") || navn.lowercase().endsWith("z")) "$navn'" else "${navn}s"
}
