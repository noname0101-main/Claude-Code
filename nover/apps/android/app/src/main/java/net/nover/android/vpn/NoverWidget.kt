package net.nover.android.vpn

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import net.nover.android.AppContainer
import net.nover.android.MainActivity
import net.nover.android.NoverApplication
import net.nover.android.R
import net.nover.android.core.tunnel.ServerRef
import net.nover.android.core.tunnel.VpnPhase
import net.nover.android.core.tunnel.VpnState
import net.nover.android.ui.text.serverLabel
import net.nover.android.ui.text.vpnErrorText
import net.nover.android.ui.theme.NoverColors

/** What the widget shows; it is redrawn only when this changes. */
data class WidgetState(val phase: VpnPhase, val server: ServerRef?, val error: String?) {
    companion object {
        fun of(context: Context, s: VpnState) = WidgetState(s.phase, s.server, s.error?.let { vpnErrorText(context, it) })
    }
}

/**
 * Home screen widget: the connection state and one button. It shows the
 * state the app publishes (the same as the dashboard), never its own guess.
 */
class NoverWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val c = (context.applicationContext as NoverApplication).container
        render(context, c, manager, ids, WidgetState.of(context, c.vpn.state.value))
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_TOGGLE) {
            super.onReceive(context, intent)
            return
        }
        val c = (context.applicationContext as NoverApplication).container
        val pending = goAsync()
        scope.launch {
            try {
                // A tap on a widget may start the VPN service from the background.
                QuickToggle.toggle(c, showErrors = true)
            } finally {
                // Also redraws when nothing changed (e.g. the consent went missing).
                update(context, c, WidgetState.of(context, c.vpn.state.value))
                pending.finish()
            }
        }
    }

    companion object {
        private const val ACTION_TOGGLE = "net.nover.android.action.WIDGET_TOGGLE"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        /** Redraws every placed widget (called by AppContainer on state changes). */
        fun update(context: Context, c: AppContainer, state: WidgetState) {
            val manager = AppWidgetManager.getInstance(context) ?: return
            val ids = try {
                manager.getAppWidgetIds(ComponentName(context, NoverWidget::class.java))
            } catch (_: RuntimeException) {
                return
            }
            if (ids.isNotEmpty()) render(context, c, manager, ids, state)
        }

        private fun render(context: Context, c: AppContainer, manager: AppWidgetManager, ids: IntArray, state: WidgetState) {
            val views = RemoteViews(context.packageName, R.layout.widget_nover)
            val busy = state.phase != VpnPhase.Disconnected && state.phase != VpnPhase.Error
            views.setTextViewText(R.id.widget_status, context.getString(VpnNotifications.phaseLabel(state.phase)))
            views.setTextColor(
                R.id.widget_status,
                when (state.phase) {
                    VpnPhase.Connected -> NoverColors.Success
                    VpnPhase.Connecting, VpnPhase.Reconnecting -> NoverColors.Warning
                    VpnPhase.Error -> NoverColors.Danger
                    VpnPhase.Disconnected, VpnPhase.Disconnecting -> NoverColors.TextPrimary
                }.toArgb(),
            )
            val detail = when {
                state.phase == VpnPhase.Error && state.error != null -> state.error
                state.server != null -> serverLabel(state.server)
                else -> c.prefs.selectedServer.value?.let(::serverLabel) ?: context.getString(R.string.widget_no_server)
            }
            views.setTextViewText(R.id.widget_detail, detail)
            views.setTextViewText(
                R.id.widget_button,
                context.getString(if (busy) R.string.action_disconnect else R.string.action_connect),
            )
            views.setOnClickPendingIntent(R.id.widget_root, openApp(context, connect = false))
            // Connecting needs the app when the VPN consent is missing (first
            // use, or another VPN app took over) or nobody is signed in.
            val needsApp = !busy && (c.vpn.consentIntent() != null || !c.session.hasSession())
            views.setOnClickPendingIntent(
                R.id.widget_button,
                if (needsApp) openApp(context, connect = c.session.hasSession()) else toggle(context),
            )
            manager.updateAppWidget(ids, views)
        }

        private fun openApp(context: Context, connect: Boolean): PendingIntent = PendingIntent.getActivity(
            context,
            if (connect) 11 else 10,
            MainActivity.intent(context, connect),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        private fun toggle(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context,
            12,
            Intent(context, NoverWidget::class.java).setAction(ACTION_TOGGLE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
