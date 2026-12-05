package dk.skaermro

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/** Notifikationer: den faste på barnets telefon og beskeder til forældrene. */
object Notifikationer {

    const val KANAL_AKTIV = "aktiv"
    const val KANAL_HAENDELSER = "haendelser"
    const val KANAL_PAAMINDELSER = "paamindelser"
    const val KANAL_ANMODNINGER = "anmodninger"
    const val KANAL_FORBINDELSE = "forbindelse"
    const val ID_AKTIV = 1
    private const val ID_PAAMINDELSE = 4
    const val ID_SENDER = 6

    fun opretKanaler(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(KANAL_AKTIV, "Skærmro er slået til", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Viser på barnets telefon, at Skærmro holder øje med skærmtiden."
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(KANAL_PAAMINDELSER, "Påmindelser", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "På barnets telefon, fx når der kun er 5 minutter tilbage."
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(KANAL_HAENDELSER, "Besked fra børnenes telefoner", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Fx når et barn installerer en ny app, når en grænse er nået, eller når beskyttelsen slås fra."
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(KANAL_ANMODNINGER, "Når et barn beder om noget", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Mere tid, lov til en app eller lov til at hente en app. Du kan svare direkte fra beskeden."
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(KANAL_FORBINDELSE, "Forbindelse til børnenes telefoner", NotificationManager.IMPORTANCE_MIN).apply {
                description = "Holder forbindelsen åben, så beskeder fra børnene kommer med det samme. Du kan slå denne notifikation fra; beskederne kommer stadig."
                setShowBadge(false)
            },
        )
    }

    fun aabnApp(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0,
        Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    /** Barnet skal altid kunne se, at telefonen er under forældrekontrol. */
    fun aktiv(ctx: Context, navn: String?) = NotificationCompat.Builder(ctx, KANAL_AKTIV)
        .setSmallIcon(R.drawable.ic_notifikation)
        .setContentTitle("Skærmro er slået til")
        .setContentText("${navn?.let { "$it, dine" } ?: "Dine"} forældre kan se din skærmtid, dine apps og hvor telefonen er.")
        .setStyle(NotificationCompat.BigTextStyle())
        .setOngoing(true)
        .setShowWhen(false)
        .setContentIntent(aabnApp(ctx))
        .build()

    fun visAktiv(ctx: Context, navn: String?) {
        if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return
        runCatching { NotificationManagerCompat.from(ctx).notify(ID_AKTIV, aktiv(ctx, navn)) }
    }

    /** Barnets telefon sender noget til forældrene med det samme (kun synlig på Android 11 og ældre). */
    fun sender(ctx: Context) = NotificationCompat.Builder(ctx, KANAL_AKTIV)
        .setSmallIcon(R.drawable.ic_notifikation)
        .setContentTitle("Skærmro sender besked til dine forældre")
        .setSilent(true)
        .setShowWhen(false)
        .build()

    fun skjulAktiv(ctx: Context) = NotificationManagerCompat.from(ctx).cancel(ID_AKTIV)

    /** En påmindelse på barnets telefon, fx at der snart ikke er mere tid. */
    fun paamindelse(ctx: Context, titel: String, tekst: String) {
        if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return
        val n = NotificationCompat.Builder(ctx, KANAL_PAAMINDELSER)
            .setSmallIcon(R.drawable.ic_notifikation)
            .setContentTitle(titel)
            .setContentText(tekst)
            .setAutoCancel(true)
            .setTimeoutAfter(10 * 60_000L)
            .setContentIntent(aabnApp(ctx))
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(ID_PAAMINDELSE, n) }
    }

    fun haendelse(ctx: Context, id: Int, titel: String, tekst: String) {
        if (!NotificationManagerCompat.from(ctx).areNotificationsEnabled()) return
        val n = NotificationCompat.Builder(ctx, KANAL_HAENDELSER)
            .setSmallIcon(R.drawable.ic_notifikation)
            .setContentTitle(titel)
            .setContentText(tekst)
            .setStyle(NotificationCompat.BigTextStyle().bigText(tekst))
            .setAutoCancel(true)
            .setContentIntent(aabnApp(ctx))
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(id, n) }
    }
}
