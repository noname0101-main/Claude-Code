package dk.skaermro.foraelder

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.graphics.drawable.toBitmap
import dk.skaermro.MainActivity
import dk.skaermro.Notifikationer
import dk.skaermro.R
import dk.skaermro.logik.URE_SLAEK_MS
import dk.skaermro.logik.beskedNoegle
import dk.skaermro.logik.besvares
import dk.skaermro.logik.erstatter
import dk.skaermro.logik.hurtigeSvar
import dk.skaermro.logik.klaredeBeskeder
import dk.skaermro.logik.skalVises
import dk.skaermro.model.Barn
import dk.skaermro.model.Haendelse
import dk.skaermro.opsaetning.Lager
import java.io.File

/**
 * Notifikationer på forælderens telefon om det, der sker på børnenes telefoner.
 * Bruges både af [BeskedTjeneste] (med det samme) og [HaendelsesArbejder]
 * (hvert kvarter), så intet må vises to gange.
 */
object Beskeder {

    /** Alle beskeder fra børnene har dette id og hver sin nøgle (tag), se [beskedNoegle]. */
    const val ID = 10
    private const val ID_OVERSIGT = 2

    /** Flere beskeder end dette på én gang samles i én (anmodninger vises altid hver for sig). */
    private const val MAKS = 4

    /** Barnet, hvis side appen skal åbne på. */
    const val EKSTRA_BARN = "barn"

    /** En hændelse fra et barn og de andre seneste hændelser fra samme barn. */
    data class Fund(val fid: String, val barn: Barn, val haendelse: Haendelse, val alle: List<Haendelse>)

    /**
     * Hændelser fra før dette tidspunkt er set. Første gang er det nu, så
     * forælderen ikke får alt det gamle.
     */
    @Synchronized
    fun graense(ctx: Context, nuMs: Long = System.currentTimeMillis()): Long {
        val lager = Lager(ctx)
        val sidst = lager.sidstSetHaendelse
        if (sidst == 0L) {
            lager.sidstSetHaendelse = nuMs
            lager.vist = emptyList()
            return nuMs
        }
        // Uden en liste over viste beskeder (Skærmro 1.3) kan der ikke kigges længere tilbage uden at vise noget igen.
        return if (lager.vist == null) sidst else sidst - URE_SLAEK_MS
    }

    /**
     * Viser de hændelser i [fund], der ikke er vist før.
     *
     * @param live hændelserne kom, mens telefonen lyttede (se [dk.skaermro.sky.HaendelsesBillede.live])
     */
    @Synchronized
    fun vis(ctx: Context, fund: List<Fund>, live: Boolean) {
        if (fund.isEmpty()) return
        val nu = System.currentTimeMillis()
        val efter = graense(ctx, nu)
        val lager = Lager(ctx)
        val vist = lager.vist.orEmpty()
        val nye = fund.filter { skalVises(it.haendelse, vist.toSet(), efter, live, nu) }
            .distinctBy { it.haendelse.id }
            .sortedBy { it.haendelse.tid }
        if (nye.isEmpty()) return
        // Huskes, også hvis notifikationer er slået fra, så de ikke alle kommer på én gang senere.
        lager.vist = vist + nye.map { it.haendelse.id }
        // Et barns ur kan gå forkert. Kom ikke længere frem end forælderens eget ur.
        lager.sidstSetHaendelse = maxOf(lager.sidstSetHaendelse, minOf(nye.maxOf { it.haendelse.tid }, nu))

        if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return
        // Anmodninger vises altid hver for sig, så forælderen kan svare på dem.
        val (anmodninger, andre) = nye.partition { hurtigeSvar(it.haendelse, it.barn.regler).isNotEmpty() }
        anmodninger.forEach { enkelt(ctx, it) }
        if (andre.size > MAKS) {
            val navne = andre.map { it.barn.navn }.distinct().joinToString(" og ")
            Notifikationer.haendelse(ctx, ID_OVERSIGT, "${andre.size} nye beskeder", "Fra $navne. Åbn Skærmro for at se dem.")
        } else {
            andre.forEach { enkelt(ctx, it) }
        }
    }

    private fun enkelt(ctx: Context, f: Fund) {
        val (fid, barn, h, alle) = f
        val svar = hurtigeSvar(h, barn.regler)
        val noegle = beskedNoegle(barn.id, h)
        val titel = "${h.type.emoji} ${barn.emoji} ${barn.navn}"
        val appNavn = h.pakke?.let { p -> barn.apps.firstOrNull { it.pakke == p }?.navn }
        val b = NotificationCompat.Builder(ctx, if (svar.isNotEmpty()) Notifikationer.KANAL_ANMODNINGER else Notifikationer.KANAL_HAENDELSER)
            .setSmallIcon(R.drawable.ic_notifikation)
            .setContentTitle(titel)
            .setContentText(h.tekst)
            .setStyle(NotificationCompat.BigTextStyle().bigText(h.tekst))
            .setWhen(h.tid)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setContentIntent(aabnBarn(ctx, barn.id))
        h.pakke?.let { logo(ctx, it) }?.let { b.setLargeIcon(it) }
        if (svar.isNotEmpty()) {
            b.setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                // På låseskærmen står der kun, at barnet beder om noget, og knapperne kræver, at telefonen
                // låses op. Ellers kunne barnet selv sige ja på forælderens telefon.
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(
                    NotificationCompat.Builder(ctx, Notifikationer.KANAL_ANMODNINGER)
                        .setSmallIcon(R.drawable.ic_notifikation)
                        .setContentTitle(titel)
                        .setContentText("Beder om noget. Lås telefonen op for at svare.")
                        .build(),
                )
            val ids = besvares(h, alle).map { it.id }
            for (s in svar) {
                val handling = SvarModtager.Svar(fid, barn.id, barn.navn, h.pakke, appNavn, ids, noegle, s)
                b.addAction(
                    NotificationCompat.Action.Builder(0, s.knap, SvarModtager.handling(ctx, handling))
                        .setAuthenticationRequired(true)
                        .build(),
                )
            }
        }
        val nm = NotificationManagerCompat.from(ctx)
        erstatter(barn.id, h)?.let { nm.cancel(it, ID) }
        try {
            nm.notify(noegle, ID, b.build())
        } catch (_: SecurityException) {
            // Forælderen har ikke givet lov til notifikationer.
        }
    }

    /** En forælder har svaret, her eller på den anden forælders telefon: beskeden er klaret. */
    fun besvaret(ctx: Context, bid: String, besvarede: List<Haendelse>) {
        if (besvarede.isEmpty()) return
        val nm = NotificationManagerCompat.from(ctx)
        for (h in besvarede) {
            nm.cancel(beskedNoegle(bid, h), ID)
            erstatter(bid, h)?.let { nm.cancel(it, ID) }
        }
    }

    /** Fjerner beskeder om nye apps, der ikke længere venter på lov (fx fordi en forælder har sagt ja i appen). */
    fun ryd(ctx: Context, boern: List<Barn>) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val aktive = runCatching { nm.activeNotifications.filter { it.id == ID }.mapNotNull { it.tag } }.getOrDefault(emptyList())
        klaredeBeskeder(aktive, boern).forEach { nm.cancel(it, ID) }
    }

    /** Svaret kunne ikke sendes, fx fordi telefonen ikke har internet. */
    fun ikkeSendt(ctx: Context, s: SvarModtager.Svar) {
        if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return
        val tekst = "Dit svar til ${s.barnNavn} blev ikke sendt. Tryk for at åbne Skærmro og svare der."
        val n = NotificationCompat.Builder(ctx, Notifikationer.KANAL_ANMODNINGER)
            .setSmallIcon(R.drawable.ic_notifikation)
            .setContentTitle("Svaret blev ikke sendt")
            .setContentText(tekst)
            .setStyle(NotificationCompat.BigTextStyle().bigText(tekst))
            .setAutoCancel(true)
            .setSilent(true)
            .setContentIntent(aabnBarn(ctx, s.bid))
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(s.noegle, ID, n) }
    }

    /** Åbner appen på barnets side. */
    fun aabnBarn(ctx: Context, bid: String): PendingIntent = PendingIntent.getActivity(
        ctx,
        bid.hashCode(),
        Intent(ctx, MainActivity::class.java)
            .putExtra(EKSTRA_BARN, bid)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Appens logo: fra forælderens egen telefon, hvis appen er der, ellers det, barnets telefon har sendt. */
    private fun logo(ctx: Context, pakke: String): Bitmap? {
        val px = (48 * ctx.resources.displayMetrics.density).toInt()
        runCatching { return ctx.packageManager.getApplicationIcon(pakke).toBitmap(px, px) }
        return runCatching {
            File(File(ctx.filesDir, "ikoner"), "$pakke.webp").takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }
        }.getOrNull()
    }
}
