package net.nover.android.vpn

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import net.nover.android.MainActivity
import net.nover.android.R
import net.nover.android.core.tunnel.VpnPhase
import net.nover.android.core.tunnel.VpnState
import net.nover.android.ui.text.serverLabel
import net.nover.android.ui.text.vpnErrorText

/**
 * The persistent notification of the running VPN (state, server,
 * Disconnect) and the optional connection alerts (Settings → Notifications).
 */
class VpnNotifications(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_STATUS, context.getString(R.string.channel_status), NotificationManager.IMPORTANCE_LOW).apply {
                description = context.getString(R.string.channel_status_description)
                setShowBadge(false)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ALERTS, context.getString(R.string.channel_alerts), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = context.getString(R.string.channel_alerts_description)
            },
        )
    }

    fun ongoing(state: VpnState): Notification {
        val title = context.getString(phaseLabel(state.phase))
        val server = state.server?.let { serverLabel(it) } ?: context.getString(R.string.server_none_selected)
        val actionLabel = if (state.phase == VpnPhase.Connected || state.phase == VpnPhase.Reconnecting) {
            R.string.action_disconnect
        } else {
            R.string.action_cancel
        }
        return NotificationCompat.Builder(context, CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_stat_nover)
            .setContentTitle(title)
            .setContentText(server)
            .setContentIntent(openApp())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, context.getString(actionLabel), disconnect())
            .build()
    }

    fun updateOngoing(state: VpnState) {
        if (canNotify()) manager.notify(ID_ONGOING, ongoing(state))
    }

    /** Posts an alert for Protected / Reconnecting / failed, when the user enabled alerts. */
    fun alert(enabled: Boolean, previous: VpnPhase?, state: VpnState) {
        if (!enabled || !canNotify()) return
        val (title, text) = when (state.phase) {
            VpnPhase.Connected -> if (previous == VpnPhase.Reconnecting) {
                R.string.alert_restored_title to state.server?.let(::serverLabel)
            } else {
                R.string.alert_connected_title to state.server?.let(::serverLabel)
            }
            VpnPhase.Reconnecting -> R.string.alert_reconnecting_title to context.getString(R.string.alert_reconnecting_text)
            VpnPhase.Error -> R.string.alert_failed_title to state.error?.let { vpnErrorText(context, it) }
            else -> return
        }
        val n = NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_nover)
            .setContentTitle(context.getString(title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
        manager.notify(ID_ALERT, n)
    }

    fun cancelAlert() = manager.cancel(ID_ALERT)

    private fun canNotify(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun openApp(): PendingIntent = PendingIntent.getActivity(
        context,
        0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun disconnect(): PendingIntent = PendingIntent.getService(
        context,
        1,
        NoverVpnService.disconnectIntent(context),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        const val CHANNEL_STATUS = "vpn_status"
        const val CHANNEL_ALERTS = "vpn_alerts"
        const val ID_ONGOING = 1
        const val ID_ALERT = 2

        fun phaseLabel(phase: VpnPhase): Int = when (phase) {
            VpnPhase.Disconnected -> R.string.state_disconnected
            VpnPhase.Connecting -> R.string.state_connecting
            VpnPhase.Connected -> R.string.state_connected
            VpnPhase.Reconnecting -> R.string.state_reconnecting
            VpnPhase.Disconnecting -> R.string.state_disconnecting
            VpnPhase.Error -> R.string.state_error
        }
    }
}
