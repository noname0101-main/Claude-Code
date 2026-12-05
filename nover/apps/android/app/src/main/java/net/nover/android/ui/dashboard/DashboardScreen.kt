package net.nover.android.ui.dashboard

import android.Manifest
import android.app.Activity
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import net.nover.android.AppContainer
import net.nover.android.R
import net.nover.android.core.api.Server
import net.nover.android.core.net.IpLiterals
import net.nover.android.core.text.Formatting
import net.nover.android.core.tunnel.ServerRef
import net.nover.android.core.tunnel.TunnelSetup
import net.nover.android.core.tunnel.VpnPhase
import net.nover.android.data.ApiSource
import net.nover.android.data.DeviceSetup
import net.nover.android.ui.components.CardDivider
import net.nover.android.ui.components.FlagBadge
import net.nover.android.ui.components.Gap
import net.nover.android.ui.components.InfoRow
import net.nover.android.ui.components.LinkButton
import net.nover.android.ui.components.ListRow
import net.nover.android.ui.components.MessageBanner
import net.nover.android.ui.components.NoverCard
import net.nover.android.ui.components.NoverIcon
import net.nover.android.ui.components.NoverLogo
import net.nover.android.ui.components.NoverTopBar
import net.nover.android.ui.components.SecondaryButton
import net.nover.android.ui.components.SectionLabel
import net.nover.android.ui.components.ServerMap
import net.nover.android.ui.components.StatusIndicator
import net.nover.android.ui.components.Tone
import net.nover.android.ui.text.errorMessage
import net.nover.android.ui.text.serverLabel
import net.nover.android.ui.text.vpnErrorText
import net.nover.android.ui.theme.MonoStyle
import net.nover.android.ui.theme.NoverColors
import net.nover.android.ui.theme.NoverDimens
import net.nover.android.ui.theme.STATE_CHANGE_MS
import net.nover.android.vpn.VpnNotifications

@Composable
fun DashboardScreen(
    c: AppContainer,
    onServers: () -> Unit,
    onAccount: () -> Unit,
    onSettings: () -> Unit,
    onSecurityCheck: () -> Unit = {},
    onHistory: () -> Unit = {},
    onHelp: () -> Unit = {},
) {
    val vm = viewModel { DashboardViewModel(c) }
    val ui by vm.ui.collectAsStateWithLifecycle()

    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) vm.connect() else vm.onPermissionDenied()
    }
    val startConnect = {
        val intent = vm.consentIntent()
        if (intent != null) {
            try {
                consent.launch(intent)
            } catch (_: android.content.ActivityNotFoundException) {
                vm.onPermissionDenied()
            }
        } else {
            vm.connect()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && vm.takeNotificationPermissionRequest()) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }
    // Auto-connect at app start, or Connect from the tile / widget.
    val connectRequest by c.connectRequest.collectAsStateWithLifecycle()
    LaunchedEffect(connectRequest) {
        val auto = vm.takeAutoConnect()
        val asked = vm.takeConnectRequest()
        if (auto || asked) startConnect()
    }

    DashboardContent(
        ui = ui,
        actions = DashboardActions(
            onServers = onServers,
            onAccount = onAccount,
            onSettings = onSettings,
            onConnect = startConnect,
            onDisconnect = vm::disconnect,
            onUse = vm::use,
            onRetryServers = vm::refresh,
            onRetryDevice = vm::retryDevice,
            onDismissNotice = vm::dismissNotice,
            onSecurityCheck = onSecurityCheck,
            onHistory = onHistory,
            onHelp = onHelp,
        ),
    )
}

/** Everything the dashboard can ask for; [DashboardContent] holds no state of its own. */
data class DashboardActions(
    val onServers: () -> Unit = {},
    val onAccount: () -> Unit = {},
    val onSettings: () -> Unit = {},
    /** Asks for VPN consent if needed, then connects. */
    val onConnect: () -> Unit = {},
    val onDisconnect: () -> Unit = {},
    val onUse: (Server) -> Unit = {},
    val onRetryServers: () -> Unit = {},
    val onRetryDevice: () -> Unit = {},
    val onDismissNotice: () -> Unit = {},
    val onSecurityCheck: () -> Unit = {},
    val onHistory: () -> Unit = {},
    val onHelp: () -> Unit = {},
    /** A map place whose panel starts open (screenshots). */
    val initiallyOpenPlace: String? = null,
)

@Composable
fun DashboardContent(ui: DashboardUi, actions: DashboardActions) {
    val phase = ui.vpn.phase
    Column(Modifier.fillMaxSize()) {
        NoverTopBar(
            leading = { NoverLogo(height = 20.dp) },
            actions = {
                StatusIndicator(phase, modifier = Modifier.padding(end = NoverDimens.xs))
                IconButton(onClick = actions.onAccount) { NoverIcon(R.drawable.ic_account, stringResource(R.string.account_title)) }
                IconButton(onClick = actions.onSettings) { NoverIcon(R.drawable.ic_settings, stringResource(R.string.settings_title)) }
            },
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = NoverDimens.md),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Banners(ui, actions)
                Gap(NoverDimens.lg)
                StatusBlock(ui, onDismissError = actions.onDisconnect)
                Gap(NoverDimens.xl)
                ConnectButton(
                    phase = phase,
                    enabled = ui.hasDevice && phase != VpnPhase.Disconnecting,
                    onClick = {
                        when (phase) {
                            VpnPhase.Disconnected, VpnPhase.Error -> actions.onConnect()
                            else -> actions.onDisconnect()
                        }
                    },
                )
                Gap(NoverDimens.xl)
                if (ui.servers.servers.isNotEmpty()) {
                    MapSection(ui, onUse = actions.onUse, initiallyOpen = actions.initiallyOpenPlace)
                    Gap(NoverDimens.md)
                }
                ServerSection(ui, onChange = actions.onServers, onUse = actions.onUse, onRetry = actions.onRetryServers)
                Gap(NoverDimens.md)
                ConnectionSection(ui)
                Gap(NoverDimens.md)
                MoreSection(actions)
                Gap(NoverDimens.xl)
            }
        }
    }
}

@Composable
private fun Banners(ui: DashboardUi, actions: DashboardActions) {
    val context = LocalContext.current
    if (ui.endpoint?.source == ApiSource.Developer) {
        Gap(NoverDimens.xs)
        MessageBanner(stringResource(R.string.developer_api_in_use, ui.endpoint.root.toString()))
    }
    when (val setup = ui.deviceSetup) {
        is DeviceSetup.Failed -> if (!ui.hasDevice) {
            Gap(NoverDimens.xs)
            val isLimit = (setup.error as? net.nover.android.core.api.ApiException)?.code == net.nover.android.core.api.ErrorCodes.DEVICE_LIMIT
            MessageBanner(
                text = stringResource(R.string.device_setup_failed, errorMessage(context, setup.error)),
                tone = Tone.Error,
                actionLabel = stringResource(if (isLimit) R.string.action_manage_devices else R.string.action_retry),
                onAction = if (isLimit) actions.onAccount else actions.onRetryDevice,
            )
        }
        DeviceSetup.InProgress -> if (!ui.hasDevice) {
            Gap(NoverDimens.xs)
            MessageBanner(stringResource(R.string.device_setup_running))
        }
        else -> if (!ui.hasDevice) {
            Gap(NoverDimens.xs)
            MessageBanner(stringResource(R.string.device_not_registered), actionLabel = stringResource(R.string.action_register_device), onAction = actions.onRetryDevice)
        }
    }
    when (val n = ui.notice) {
        DashboardNotice.PermissionDenied -> {
            Gap(NoverDimens.xs)
            MessageBanner(stringResource(R.string.vpn_permission_denied), tone = Tone.Error, actionLabel = stringResource(R.string.action_retry), onAction = actions.onConnect)
        }
        is DashboardNotice.CannotConnect -> {
            Gap(NoverDimens.xs)
            MessageBanner(vpnErrorText(context, n.error), tone = Tone.Error, actionLabel = stringResource(R.string.action_dismiss), onAction = actions.onDismissNotice)
        }
        null -> Unit
    }
}

@Composable
private fun StatusBlock(ui: DashboardUi, onDismissError: () -> Unit) {
    val vpn = ui.vpn
    val context = LocalContext.current
    val label = stringResource(VpnNotifications.phaseLabel(vpn.phase))
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.displayMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        Gap(NoverDimens.xs)
        val server = vpn.server ?: ui.selected
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (server != null) {
                FlagBadge(server.countryCode, size = 22.dp)
                Text(
                    serverLabel(server),
                    style = MaterialTheme.typography.bodyLarge,
                    color = NoverColors.TextSecondary,
                    modifier = Modifier.padding(start = NoverDimens.xs),
                )
            } else {
                Text(stringResource(R.string.server_none_selected), style = MaterialTheme.typography.bodyLarge, color = NoverColors.TextSecondary)
            }
        }
        val since = vpn.connectedSince
        if (since != null && (vpn.phase == VpnPhase.Connected || vpn.phase == VpnPhase.Reconnecting)) {
            Gap(NoverDimens.sm)
            ConnectionTimer(since)
        }
        if (vpn.phase == VpnPhase.Error && vpn.error != null) {
            Gap(NoverDimens.sm)
            Text(
                vpnErrorText(context, vpn.error),
                style = MaterialTheme.typography.bodyMedium,
                color = NoverColors.Danger,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            LinkButton(stringResource(R.string.action_dismiss), onDismissError)
        }
    }
}

@Composable
private fun ConnectionTimer(since: Long) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(since) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(1_000)
        }
    }
    val text = Formatting.duration(now - since)
    val description = stringResource(R.string.connection_duration_description, text)
    Text(
        text,
        style = MonoStyle.copy(fontSize = 20.sp, lineHeight = 26.sp),
        color = NoverColors.TextSecondary,
        modifier = Modifier.semantics { contentDescription = description },
    )
}

@Composable
private fun ConnectButton(phase: VpnPhase, enabled: Boolean, onClick: () -> Unit) {
    val idle = phase == VpnPhase.Disconnected || phase == VpnPhase.Error
    val label = stringResource(
        when (phase) {
            VpnPhase.Disconnected -> R.string.action_connect
            VpnPhase.Error -> R.string.action_try_again
            VpnPhase.Connecting, VpnPhase.Reconnecting -> R.string.action_cancel
            VpnPhase.Connected -> R.string.action_disconnect
            VpnPhase.Disconnecting -> R.string.state_disconnecting
        },
    )
    val ring by animateColorAsState(
        if (idle) NoverColors.Border else NoverColors.forPhase(phase),
        tween(STATE_CHANGE_MS),
        label = "ring",
    )
    val fill by animateColorAsState(
        when {
            !enabled -> NoverColors.Card
            idle -> NoverColors.Accent
            else -> NoverColors.Card
        },
        tween(STATE_CHANGE_MS),
        label = "fill",
    )
    val iconTint = if (enabled && idle) NoverColors.OnAccent else NoverColors.TextPrimary
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(164.dp)
                .border(1.5.dp, ring, CircleShape)
                .padding(10.dp)
                .clip(CircleShape)
                .background(fill)
                .clickable(enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onClick)
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_power),
                contentDescription = null,
                tint = if (enabled) iconTint else NoverColors.TextTertiary,
                modifier = Modifier.size(44.dp),
            )
        }
        Gap(NoverDimens.sm)
        Text(label, style = MaterialTheme.typography.titleSmall, color = if (enabled) NoverColors.TextPrimary else NoverColors.TextSecondary)
    }
}

/**
 * The server map, with the live speed while protected. The speed is the
 * traffic through the tunnel from the engine's byte counters, not a test.
 */
@Composable
private fun MapSection(ui: DashboardUi, onUse: (Server) -> Unit, initiallyOpen: String?) {
    val vpn = ui.vpn
    Column(Modifier.fillMaxWidth()) {
        SectionLabel(stringResource(R.string.map_title))
        NoverCard {
            Column(Modifier.padding(NoverDimens.md)) {
                if (vpn.isProtected) {
                    Row(horizontalArrangement = Arrangement.spacedBy(NoverDimens.lg)) {
                        SpeedValue(stringResource(R.string.speed_down), Formatting.bitRate(vpn.throughput?.downBitsPerSecond))
                        SpeedValue(stringResource(R.string.speed_up), Formatting.bitRate(vpn.throughput?.upBitsPerSecond))
                    }
                    Text(
                        stringResource(R.string.speed_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = NoverColors.TextTertiary,
                        modifier = Modifier.padding(top = NoverDimens.xxs, bottom = NoverDimens.sm),
                    )
                } else {
                    Text(
                        stringResource(R.string.map_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = NoverColors.TextSecondary,
                        modifier = Modifier.padding(bottom = NoverDimens.sm),
                    )
                }
                ServerMap(
                    layout = ui.map,
                    latency = ui.latency,
                    vpn = vpn,
                    selectedId = ui.selected?.id,
                    useLabel = stringResource(R.string.action_use),
                    onUse = onUse,
                    initiallyOpen = initiallyOpen,
                )
            }
        }
    }
}

@Composable
private fun SpeedValue(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall, color = NoverColors.TextSecondary)
        Text(value, style = MonoStyle.copy(fontSize = 17.sp, lineHeight = 24.sp), color = NoverColors.TextPrimary)
    }
}

@Composable
private fun ServerSection(ui: DashboardUi, onChange: () -> Unit, onUse: (Server) -> Unit, onRetry: () -> Unit) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth()) {
        SectionLabel(stringResource(R.string.dashboard_server))
        NoverCard {
            val selected = ui.selected
            val recommended = ui.recommended
            when {
                selected != null -> {
                    DashboardServerRow(
                        caption = stringResource(if (recommended?.id == selected.id) R.string.server_selected_recommended else R.string.server_selected),
                        ref = selected,
                        server = ui.selectedServer,
                        latency = ui.latency[selected.id],
                        actionLabel = stringResource(R.string.action_change),
                        onAction = onChange,
                    )
                    if (recommended != null && recommended.id != selected.id) {
                        CardDivider()
                        DashboardServerRow(
                            caption = stringResource(R.string.server_recommended),
                            ref = ServerRef.of(recommended),
                            server = recommended,
                            latency = ui.latency[recommended.id],
                            actionLabel = stringResource(R.string.action_use),
                            onAction = { onUse(recommended) },
                        )
                    }
                }
                recommended != null -> DashboardServerRow(
                    caption = stringResource(R.string.server_recommended),
                    ref = ServerRef.of(recommended),
                    server = recommended,
                    latency = ui.latency[recommended.id],
                    actionLabel = stringResource(R.string.action_change),
                    onAction = onChange,
                )
                ui.servers.loading -> Text(
                    stringResource(R.string.servers_loading),
                    style = MaterialTheme.typography.bodyMedium,
                    color = NoverColors.TextSecondary,
                    modifier = Modifier.padding(NoverDimens.md),
                )
                ui.servers.error != null -> Row(
                    Modifier.fillMaxWidth().padding(start = NoverDimens.md, end = NoverDimens.xs, top = NoverDimens.xs, bottom = NoverDimens.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        errorMessage(context, ui.servers.error),
                        style = MaterialTheme.typography.bodyMedium,
                        color = NoverColors.TextSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    LinkButton(stringResource(R.string.action_retry), onRetry, color = NoverColors.TextPrimary)
                }
                else -> Row(
                    Modifier.fillMaxWidth().padding(start = NoverDimens.md, end = NoverDimens.xs, top = NoverDimens.xs, bottom = NoverDimens.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(if (ui.servers.loaded) R.string.servers_none_online else R.string.server_none_selected),
                        style = MaterialTheme.typography.bodyMedium,
                        color = NoverColors.TextSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    LinkButton(stringResource(R.string.action_change), onChange, color = NoverColors.TextPrimary)
                }
            }
        }
    }
}

@Composable
private fun DashboardServerRow(caption: String, ref: ServerRef, server: Server?, latency: Int?, actionLabel: String, onAction: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = NoverDimens.md, end = NoverDimens.sm, top = NoverDimens.sm, bottom = NoverDimens.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NoverDimens.sm),
    ) {
        FlagBadge(ref.countryCode)
        Column(Modifier.weight(1f)) {
            Text(caption.uppercase(), style = MaterialTheme.typography.labelSmall, color = NoverColors.TextSecondary)
            Text(ref.country.ifEmpty { ref.id }, style = MaterialTheme.typography.titleSmall)
            Text(serverDetails(ref, server, latency), style = MaterialTheme.typography.bodySmall, color = NoverColors.TextSecondary)
        }
        SecondaryButton(actionLabel, onAction)
    }
}

@Composable
private fun serverDetails(ref: ServerRef, server: Server?, latency: Int?): String {
    val parts = mutableListOf<String>()
    if (ref.city.isNotBlank()) parts += ref.city
    latency?.let { parts += stringResource(R.string.latency_ms, it) }
    server?.load?.let { parts += stringResource(R.string.server_load, it) }
    if (server != null && !server.isOnline) {
        parts += stringResource(if (server.status == Server.STATUS_MAINTENANCE) R.string.server_status_maintenance else R.string.server_status_offline)
    }
    return parts.joinToString(" · ").ifEmpty { "—" }
}

@Composable
private fun ConnectionSection(ui: DashboardUi) {
    val vpn = ui.vpn
    val hasTunnel = vpn.isBusy && vpn.tunnelAddresses.isNotEmpty()
    val prefixes = if (hasTunnel) vpn.tunnelAddresses.mapNotNull(TunnelSetup::parsePrefix) else emptyList()
    val v4 = prefixes.firstOrNull { IpLiterals.isIpv4(it.address) }?.address
    val v6 = prefixes.firstOrNull { it.isIpv6 }?.address
    Column(Modifier.fillMaxWidth()) {
        SectionLabel(stringResource(R.string.dashboard_connection))
        NoverCard {
            InfoRow(
                stringResource(R.string.info_protection),
                stringResource(if (vpn.isProtected) R.string.state_connected else R.string.state_disconnected),
                valueColor = if (vpn.isProtected) NoverColors.Success else NoverColors.TextSecondary,
            )
            CardDivider()
            InfoRow(stringResource(R.string.info_tunnel_ip), v4 ?: "—", mono = true)
            if (v6 != null) {
                CardDivider()
                InfoRow(stringResource(R.string.info_tunnel_ipv6), v6, mono = true)
            }
            CardDivider()
            InfoRow(stringResource(R.string.info_exit_ip), if (vpn.isProtected) vpn.exitIp ?: "—" else "—", mono = true)
            if (hasTunnel && ui.excludedApps > 0) {
                CardDivider()
                InfoRow(
                    stringResource(R.string.info_bypass),
                    pluralStringResource(R.plurals.split_apps, ui.excludedApps, ui.excludedApps),
                    valueColor = NoverColors.Warning,
                )
            }
            CardDivider()
            val rx = vpn.rxBytes
            val tx = vpn.txBytes
            InfoRow(
                stringResource(R.string.info_data),
                if (hasTunnel && rx != null && tx != null) {
                    stringResource(R.string.info_data_value, Formatting.bytes(rx), Formatting.bytes(tx))
                } else {
                    "—"
                },
            )
        }
    }
}

@Composable
private fun MoreSection(actions: DashboardActions) {
    Column(Modifier.fillMaxWidth()) {
        SectionLabel(stringResource(R.string.dashboard_more))
        NoverCard {
            ListRow(
                title = stringResource(R.string.security_title),
                subtitle = stringResource(R.string.security_row_detail),
                onClick = actions.onSecurityCheck,
                leading = { NoverIcon(R.drawable.ic_shield, null, tint = NoverColors.TextSecondary) },
                trailing = { NoverIcon(R.drawable.ic_chevron_right, null, tint = NoverColors.TextSecondary) },
            )
            CardDivider()
            ListRow(
                title = stringResource(R.string.history_title),
                subtitle = stringResource(R.string.history_row_detail),
                onClick = actions.onHistory,
                leading = { NoverIcon(R.drawable.ic_history, null, tint = NoverColors.TextSecondary) },
                trailing = { NoverIcon(R.drawable.ic_chevron_right, null, tint = NoverColors.TextSecondary) },
            )
            CardDivider()
            ListRow(
                title = stringResource(R.string.help_title),
                subtitle = stringResource(R.string.help_row_detail),
                onClick = actions.onHelp,
                leading = { NoverIcon(R.drawable.ic_help, null, tint = NoverColors.TextSecondary) },
                trailing = { NoverIcon(R.drawable.ic_chevron_right, null, tint = NoverColors.TextSecondary) },
            )
        }
    }
}
