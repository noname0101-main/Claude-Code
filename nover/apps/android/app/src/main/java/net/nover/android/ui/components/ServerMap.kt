package net.nover.android.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import net.nover.android.R
import net.nover.android.core.api.Server
import net.nover.android.core.servers.MapPlace
import net.nover.android.core.servers.WorldMapLayout
import net.nover.android.core.servers.WorldMapProjection
import net.nover.android.core.tunnel.VpnPhase
import net.nover.android.core.tunnel.VpnState
import net.nover.android.ui.theme.NoverColors
import net.nover.android.ui.theme.NoverDimens

private val MarkerSize = 32.dp

/**
 * The dotted world map with one marker per place from [layout]. Only servers
 * whose location an administrator entered are placed; a note says how many
 * are not. Tapping a marker opens a panel with the latency measured on this
 * device and the load the server reported, and [useLabel] chooses the best
 * online server there. The marker of the server in use takes the state's
 * colour: green ("Protected") only once the connection is verified.
 */
@Composable
fun ServerMap(
    layout: WorldMapLayout,
    latency: Map<String, Int>,
    vpn: VpnState,
    selectedId: String?,
    useLabel: String,
    onUse: (Server) -> Unit,
    modifier: Modifier = Modifier,
    initiallyOpen: String? = null,
) {
    var open by remember { mutableStateOf(initiallyOpen) }
    val inUseId = if (vpn.isBusy) vpn.server?.id else null
    val openPlace = layout.places.firstOrNull { it.key == open }

    BoxWithConstraints(modifier.fillMaxWidth()) {
        val mapWidth = maxWidth
        val mapHeight = maxWidth / WorldMapProjection.ASPECT_RATIO
        Column(Modifier.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth().aspectRatio(WorldMapProjection.ASPECT_RATIO)) {
                Image(
                    painter = painterResource(R.drawable.world_map),
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    alpha = 0.2f,
                    modifier = Modifier.fillMaxSize(),
                )
                // In use on top, then the open and selected places.
                val ordered = layout.places.sortedBy {
                    when {
                        it.contains(inUseId) -> 3
                        it.key == open -> 2
                        it.contains(selectedId) -> 1
                        else -> 0
                    }
                }
                for (place in ordered) {
                    val inUse = place.contains(inUseId)
                    Marker(
                        place = place,
                        color = when {
                            inUse -> NoverColors.forPhase(vpn.phase)
                            place.best != null -> NoverColors.TextPrimary
                            else -> NoverColors.TextTertiary
                        },
                        inUse = inUse,
                        ring = !inUse && (place.key == open || place.contains(selectedId)),
                        available = place.best != null,
                        description = markerDescription(place, if (inUse) vpn.phase else null),
                        modifier = Modifier.offset(
                            x = mapWidth * place.point.x - MarkerSize / 2,
                            y = mapHeight * place.point.y - MarkerSize / 2,
                        ),
                        onClick = { open = if (open == place.key) null else place.key },
                        isOpen = place.key == open,
                    )
                }
            }
            if (openPlace != null) {
                // Every place under the finger, not only the one drawn on top.
                val near = layout.near(openPlace, mapWidth.value, mapHeight.value, MarkerSize.value / 2)
                near.forEachIndexed { i, place ->
                    if (i > 0) CardDivider()
                    PlacePanel(place, latency, inUseId, if (place.contains(inUseId)) vpn.phase else null, useLabel, onUse)
                }
            }
            val note = when {
                layout.places.isEmpty() -> stringResource(R.string.map_no_locations)
                layout.unplaced > 0 -> pluralStringResource(R.plurals.map_unplaced, layout.unplaced, layout.unplaced)
                else -> null
            }
            if (note != null) {
                Text(
                    note,
                    style = MaterialTheme.typography.bodySmall,
                    color = NoverColors.TextTertiary,
                    modifier = Modifier.padding(top = NoverDimens.xs),
                )
            }
        }
    }
}

@Composable
private fun Marker(
    place: MapPlace,
    color: Color,
    inUse: Boolean,
    ring: Boolean,
    available: Boolean,
    description: String,
    isOpen: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .size(MarkerSize)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = description
                selected = isOpen
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(MarkerSize)) {
            val c = Offset(size.width / 2, size.height / 2)
            if (inUse) drawCircle(color.copy(alpha = 0.25f), radius = 12.dp.toPx(), center = c)
            if (ring) drawCircle(color, radius = 9.dp.toPx(), center = c, style = Stroke(1.5.dp.toPx()))
            if (available || inUse) {
                drawCircle(color, radius = 5.dp.toPx(), center = c)
            } else {
                drawCircle(color, radius = 4.5.dp.toPx(), center = c, style = Stroke(1.5.dp.toPx()))
            }
        }
    }
}

@Composable
private fun markerDescription(place: MapPlace, phase: VpnPhase?): String {
    val state = phase?.let { stringResource(phaseLabel(it)) }
        ?: if (place.best == null) stringResource(R.string.server_status_offline) else null
    return listOfNotNull(place.title, state).joinToString(", ")
}

private fun phaseLabel(phase: VpnPhase): Int = when (phase) {
    VpnPhase.Connected -> R.string.state_connected
    VpnPhase.Connecting -> R.string.state_connecting
    VpnPhase.Reconnecting -> R.string.state_reconnecting
    VpnPhase.Disconnecting -> R.string.state_disconnecting
    VpnPhase.Disconnected -> R.string.state_disconnected
    VpnPhase.Error -> R.string.state_error
}

@Composable
private fun PlacePanel(place: MapPlace, latency: Map<String, Int>, inUseId: String?, phase: VpnPhase?, useLabel: String, onUse: (Server) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = NoverDimens.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NoverDimens.sm),
    ) {
        Column(Modifier.weight(1f)) {
            Text(place.title, style = MaterialTheme.typography.titleSmall)
            for (s in place.servers) {
                val parts = buildList {
                    if (s.id == inUseId && phase != null) {
                        add(stringResource(phaseLabel(phase)))
                    } else if (!s.isOnline) {
                        add(stringResource(if (s.status == Server.STATUS_MAINTENANCE) R.string.server_status_maintenance else R.string.server_status_offline))
                    }
                    add(latency[s.id]?.let { stringResource(R.string.latency_ms, it) } ?: "—")
                    s.load?.let { add(stringResource(R.string.server_load, it)) }
                    add(s.id)
                }
                Text(
                    parts.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (s.id == inUseId && phase != null) NoverColors.forPhase(phase) else NoverColors.TextSecondary,
                )
            }
        }
        val best = place.best
        if (best != null && !place.contains(inUseId)) SecondaryButton(useLabel, { onUse(best) })
    }
}
