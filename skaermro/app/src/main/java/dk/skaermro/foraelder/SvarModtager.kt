package dk.skaermro.foraelder

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.app.NotificationManagerCompat
import androidx.core.net.toUri
import com.google.firebase.firestore.FirebaseFirestoreException
import dk.skaermro.logik.HurtigtSvar
import dk.skaermro.logik.medHurtigtSvar
import dk.skaermro.logik.svarTekst
import dk.skaermro.sky.Sky
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.time.Instant
import java.time.ZoneId

/**
 * Forælderen trykker på en knap i en notifikation, fx "+30 min". Svaret
 * gemmes på samme måde som fra "Venter på dig" i appen: reglerne ændres, og
 * barnets anmodninger markeres som besvaret.
 */
class SvarModtager : BroadcastReceiver() {

    /** Svaret og det, der skal til for at sende det. */
    data class Svar(
        val fid: String,
        val bid: String,
        val barnNavn: String,
        val pakke: String?,
        val appNavn: String?,
        /** Barnets anmodninger, som svaret gælder. */
        val ids: List<String>,
        /** Notifikationens nøgle. */
        val noegle: String,
        val svar: HurtigtSvar,
    ) {
        fun tilIntent(ctx: Context): Intent = Intent(ctx, SvarModtager::class.java)
            .setAction(HANDLING)
            // Gør intentionen entydig, så knapperne i forskellige notifikationer ikke blandes sammen.
            .setData("skaermro://svar/${Uri.encode(noegle)}/${svar.noegle}".toUri())
            .putExtra("fid", fid)
            .putExtra("bid", bid)
            .putExtra("barnNavn", barnNavn)
            .putExtra("pakke", pakke)
            .putExtra("appNavn", appNavn)
            .putExtra("ids", ids.toTypedArray())
            .putExtra("noegle", noegle)
            .putExtra("svar", svar.noegle)

        companion object {
            fun fra(i: Intent): Svar? {
                if (i.action != HANDLING) return null
                return Svar(
                    fid = i.getStringExtra("fid") ?: return null,
                    bid = i.getStringExtra("bid") ?: return null,
                    barnNavn = i.getStringExtra("barnNavn") ?: "Barnet",
                    pakke = i.getStringExtra("pakke"),
                    appNavn = i.getStringExtra("appNavn"),
                    ids = i.getStringArrayExtra("ids")?.toList().orEmpty(),
                    noegle = i.getStringExtra("noegle") ?: return null,
                    svar = HurtigtSvar.fra(i.getStringExtra("svar")) ?: return null,
                )
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val s = Svar.fra(intent) ?: return
        val ctx = context.applicationContext
        // Notifikationen forsvinder med det samme, så det føles hurtigt.
        NotificationManagerCompat.from(ctx).cancel(s.noegle, Beskeder.ID)
        val afslut = goAsync()
        omraade.launch {
            try {
                withTimeout(9_000) { send(ctx, s) }
                Toast.makeText(ctx, svarTekst(s.svar, s.barnNavn, s.appNavn), Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Beskeder.ikkeSendt(ctx, s)
            } finally {
                afslut.finish()
            }
        }
    }

    private suspend fun send(ctx: Context, s: Svar) {
        check(Sky.start(ctx) && Sky.bruger != null) { "Ikke logget ind" }
        val nu = System.currentTimeMillis()
        val dag = Instant.ofEpochMilli(nu).atZone(ZoneId.systemDefault()).toLocalDate()
        Sky.aendrRegler(s.fid, s.bid) { it.medHurtigtSvar(s.svar, s.pakke, dag, nu) }
        try {
            Sky.svarPaa(s.fid, s.bid, s.ids, s.svar.svar)
        } catch (e: FirebaseFirestoreException) {
            // Familiens sikkerhedsregler er fra før Skærmro 1.3. Reglerne er gemt; kun svaret mangler.
            if (e.code != FirebaseFirestoreException.Code.PERMISSION_DENIED) throw e
        }
    }

    companion object {
        private const val HANDLING = "dk.skaermro.SVAR"
        private val omraade = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        fun handling(ctx: Context, s: Svar): PendingIntent = PendingIntent.getBroadcast(
            ctx,
            (s.noegle + "|" + s.svar.noegle).hashCode(),
            s.tilIntent(ctx),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
