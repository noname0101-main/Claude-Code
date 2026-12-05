package net.nover.android.vpn

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import net.nover.android.AppContainer
import net.nover.android.MainActivity
import net.nover.android.NoverApplication
import net.nover.android.R
import net.nover.android.core.tunnel.VpnState

/**
 * The Quick Settings tile: shows the real connection state and connects or
 * disconnects. "Protected" appears only in the Connected phase, which the
 * tunnel reaches after the check through the tunnel passed.
 */
class NoverTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching: Job? = null
    private val container: AppContainer get() = (application as NoverApplication).container

    override fun onStartListening() {
        super.onStartListening()
        watching?.cancel()
        watching = scope.launch { container.vpn.state.collect(::render) }
    }

    override fun onStopListening() {
        watching?.cancel()
        watching = null
        super.onStopListening()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        // On a locked phone, ask for the screen lock first.
        if (isLocked) unlockAndRun(::toggle) else toggle()
    }

    private fun toggle() {
        scope.launch {
            val outcome = QuickToggle.toggle(container, showErrors = false)
            if (outcome is QuickToggle.Outcome.OpenApp) openApp(outcome.connect)
        }
    }

    // The PendingIntent overload exists from Android 14; before it the Intent one is the only API.
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp(connect: Boolean) {
        val intent = MainActivity.intent(this, connect)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(
                PendingIntent.getActivity(
                    this,
                    if (connect) 1 else 0,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    private fun render(state: VpnState) {
        val tile = qsTile ?: return
        val phase = getString(VpnNotifications.phaseLabel(state.phase))
        tile.state = if (state.isBusy) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.app_name)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = phase
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) tile.stateDescription = phase
        tile.contentDescription = getString(R.string.tile_description, phase)
        tile.updateTile()
    }
}
