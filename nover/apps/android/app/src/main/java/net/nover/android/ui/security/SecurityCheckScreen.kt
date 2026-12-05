package net.nover.android.ui.security

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.nover.android.AppContainer
import net.nover.android.R
import net.nover.android.core.security.AlwaysOnState
import net.nover.android.core.security.Finding
import net.nover.android.core.security.Level
import net.nover.android.core.security.SecurityCheck
import net.nover.android.core.security.SecurityInputs
import net.nover.android.core.tunnel.DnsMode
import net.nover.android.core.tunnel.VpnPhase
import net.nover.android.ui.components.CardDivider
import net.nover.android.ui.components.Gap
import net.nover.android.ui.components.LinkButton
import net.nover.android.ui.components.MessageBanner
import net.nover.android.ui.components.NoverCard
import net.nover.android.ui.components.NoverIcon
import net.nover.android.ui.components.SectionLabel
import net.nover.android.ui.components.Tone
import net.nover.android.ui.lock.AuthResult
import net.nover.android.ui.lock.deviceSecure
import net.nover.android.ui.lock.rememberDeviceAuthenticator
import net.nover.android.ui.settings.BodyText
import net.nover.android.ui.settings.SettingsPage
import net.nover.android.ui.settings.openSafely
import net.nover.android.ui.theme.NoverColors
import net.nover.android.ui.theme.NoverDimens

/** Android's Private DNS host in strict mode, for the network the app uses now (the VPN while connected). */
fun Context.privateDnsHost(): String? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
    val cm = getSystemService(ConnectivityManager::class.java) ?: return null
    val lp = try {
        cm.getLinkProperties(cm.activeNetwork)
    } catch (_: SecurityException) {
        null
    } ?: return null
    return if (lp.isPrivateDnsActive) lp.privateDnsServerName else null
}

@Composable
fun SecurityCheckScreen(
    c: AppContainer,
    onBack: () -> Unit,
    onDns: () -> Unit,
    onSplitTunnel: () -> Unit,
) {
    val context = LocalContext.current
    val vpn by c.vpn.state.collectAsStateWithLifecycle()
    val flags by c.vpn.systemFlags.collectAsStateWithLifecycle()
    val applied by c.vpn.excludedApps.collectAsStateWithLifecycle()
    val selected by c.prefs.excludedApps.collectAsStateWithLifecycle()
    val dnsMode by c.prefs.dnsMode.collectAsStateWithLifecycle()
    val customDns by c.prefs.customDns.collectAsStateWithLifecycle()
    val appLock by c.prefs.appLock.collectAsStateWithLifecycle()
    val secureScreen by c.prefs.secureScreen.collectAsStateWithLifecycle()

    // Read again whenever the page comes back (the user may have changed
    // the screen lock or Private DNS in Android's settings) or the
    // connection changes network.
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        refresh++
        onPauseOrDispose { }
    }
    val deviceSecure = remember(refresh) { context.deviceSecure() }
    val privateDns = remember(refresh, vpn.phase) { context.privateDnsHost() }
    var lockFailed by remember { mutableStateOf(false) }
    val enableLock = rememberDeviceAuthenticator(
        title = stringResource(R.string.lock_enable_prompt_title),
        subtitle = stringResource(R.string.lock_prompt_subtitle),
        onStarted = c.lock::onAuthenticationStarted,
    ) { result ->
        c.lock.onAuthenticationFinished(false)
        if (result == AuthResult.Success) c.prefs.setAppLock(true)
        lockFailed = result != AuthResult.Success
    }

    val findings = SecurityCheck.evaluate(
        SecurityInputs(
            vpn = vpn,
            systemFlagsSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q,
            alwaysOn = flags?.alwaysOn,
            lockdown = flags?.lockdown,
            dnsMode = dnsMode,
            customDns = customDns,
            privateDnsHost = privateDns,
            excludedSelected = selected.size,
            excludedApplied = applied.size,
            deviceSecure = deviceSecure,
            appLock = appLock,
            secureScreen = secureScreen,
        ),
    )
    SecurityCheckContent(
        findings = findings,
        lockFailed = lockFailed,
        actions = SecurityActions(
            onBack = onBack,
            onVpnSettings = { context.openSafely(Intent(Settings.ACTION_VPN_SETTINGS)) },
            onDns = onDns,
            onSplitTunnel = onSplitTunnel,
            onScreenLockSettings = { context.openSafely(Intent(Settings.ACTION_SECURITY_SETTINGS)) },
            onEnableAppLock = {
                lockFailed = false
                enableLock()
            },
            onEnableSecureScreen = { c.prefs.setSecureScreen(true) },
        ),
    )
}

data class SecurityActions(
    val onBack: () -> Unit = {},
    val onVpnSettings: () -> Unit = {},
    val onDns: () -> Unit = {},
    val onSplitTunnel: () -> Unit = {},
    val onScreenLockSettings: () -> Unit = {},
    val onEnableAppLock: () -> Unit = {},
    val onEnableSecureScreen: () -> Unit = {},
)

@Composable
fun SecurityCheckContent(findings: List<Finding>, actions: SecurityActions, lockFailed: Boolean = false) {
    SettingsPage(stringResource(R.string.security_title), actions.onBack) {
        Gap(NoverDimens.xs)
        val toFix = SecurityCheck.toFix(findings)
        MessageBanner(
            if (toFix == 0) {
                stringResource(R.string.security_summary_ok)
            } else {
                pluralStringResource(R.plurals.security_summary_fix, toFix, toFix)
            },
            tone = if (toFix == 0) Tone.Success else Tone.Info,
        )
        Gap(NoverDimens.sm)
        BodyText(stringResource(R.string.security_explain))
        if (lockFailed) {
            Gap(NoverDimens.sm)
            MessageBanner(stringResource(R.string.lock_enable_failed), tone = Tone.Error)
        }
        Gap(NoverDimens.lg)
        SectionLabel(stringResource(R.string.security_section_connection))
        NoverCard {
            findings.filter { it.isConnectionItem() }.forEachIndexed { i, f ->
                if (i > 0) CardDivider()
                FindingRow(f, actions)
            }
        }
        Gap(NoverDimens.lg)
        SectionLabel(stringResource(R.string.security_section_device))
        NoverCard {
            findings.filterNot { it.isConnectionItem() }.forEachIndexed { i, f ->
                if (i > 0) CardDivider()
                FindingRow(f, actions)
            }
        }
    }
}

private fun Finding.isConnectionItem() = when (this) {
    is Finding.Tunnel, is Finding.AlwaysOn, is Finding.Ipv6, is Finding.Dns, is Finding.SplitTunnel -> true
    is Finding.ScreenLock, is Finding.AppLock, is Finding.SecureScreen -> false
}

private data class FindingText(val title: String, val detail: String, val action: String? = null, val onAction: (() -> Unit)? = null)

@Composable
private fun FindingRow(f: Finding, actions: SecurityActions) {
    val t = findingText(f, actions)
    val (icon, tint) = levelIcon(f.level)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = NoverDimens.md, vertical = NoverDimens.sm)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.Top,
    ) {
        NoverIcon(icon, stringResource(levelLabel(f.level)), modifier = Modifier.padding(top = 2.dp).size(20.dp), tint = tint)
        Column(Modifier.padding(start = NoverDimens.sm).weight(1f)) {
            Text(t.title, style = MaterialTheme.typography.bodyLarge, color = NoverColors.TextPrimary)
            Gap(NoverDimens.xxs)
            Text(t.detail, style = MaterialTheme.typography.bodyMedium, color = NoverColors.TextSecondary)
            if (t.action != null && t.onAction != null) {
                LinkButton(t.action, t.onAction, color = NoverColors.TextPrimary, modifier = Modifier.padding(top = NoverDimens.xxs))
            }
        }
    }
}

private fun levelIcon(level: Level): Pair<Int, Color> = when (level) {
    Level.Good -> R.drawable.ic_check_circle to NoverColors.Success
    Level.Warning -> R.drawable.ic_warning to NoverColors.Warning
    Level.Bad -> R.drawable.ic_error to NoverColors.Danger
    Level.Info -> R.drawable.ic_info to NoverColors.TextSecondary
}

private fun levelLabel(level: Level): Int = when (level) {
    Level.Good -> R.string.security_level_good
    Level.Warning -> R.string.security_level_warning
    Level.Bad -> R.string.security_level_bad
    Level.Info -> R.string.security_level_info
}

@Composable
private fun findingText(f: Finding, a: SecurityActions): FindingText = when (f) {
    is Finding.Tunnel -> when (f.phase) {
        VpnPhase.Connected -> FindingText(
            stringResource(R.string.security_tunnel_on),
            if (f.exitIp != null) stringResource(R.string.security_tunnel_on_detail_ip, f.exitIp) else stringResource(R.string.security_tunnel_on_detail),
        )
        VpnPhase.Connecting, VpnPhase.Reconnecting, VpnPhase.Disconnecting -> FindingText(
            stringResource(R.string.security_tunnel_busy),
            stringResource(R.string.security_tunnel_busy_detail),
        )
        VpnPhase.Disconnected, VpnPhase.Error -> FindingText(
            stringResource(R.string.security_tunnel_off),
            stringResource(R.string.security_tunnel_off_detail),
        )
    }
    is Finding.AlwaysOn -> when (f.state) {
        AlwaysOnState.OnWithLockdown -> FindingText(stringResource(R.string.security_always_on_full), stringResource(R.string.security_always_on_full_detail))
        AlwaysOnState.OnWithoutLockdown -> FindingText(
            stringResource(R.string.security_always_on_no_lockdown),
            stringResource(R.string.security_always_on_no_lockdown_detail),
            stringResource(R.string.always_on_open),
            a.onVpnSettings,
        )
        AlwaysOnState.Off -> FindingText(
            stringResource(R.string.security_always_on_off),
            stringResource(R.string.security_always_on_off_detail),
            stringResource(R.string.always_on_open),
            a.onVpnSettings,
        )
        AlwaysOnState.UnknownUntilConnected -> FindingText(
            stringResource(R.string.always_on_title),
            stringResource(R.string.security_always_on_unknown_detail),
            stringResource(R.string.always_on_open),
            a.onVpnSettings,
        )
        AlwaysOnState.NotReported -> FindingText(
            stringResource(R.string.always_on_title),
            stringResource(R.string.security_always_on_not_reported_detail),
            stringResource(R.string.always_on_open),
            a.onVpnSettings,
        )
    }
    is Finding.Ipv6 -> FindingText(
        stringResource(R.string.security_ipv6),
        stringResource(if (f.connected) R.string.security_ipv6_on_detail else R.string.security_ipv6_off_detail),
    )
    is Finding.Dns -> when {
        f.privateDnsHost != null -> FindingText(
            stringResource(R.string.security_dns_private),
            stringResource(R.string.security_dns_private_detail, f.privateDnsHost),
        )
        f.mode == DnsMode.Custom -> FindingText(
            stringResource(R.string.security_dns_custom),
            stringResource(R.string.security_dns_custom_detail, f.custom.joinToString(", ")),
            stringResource(R.string.action_change),
            a.onDns,
        )
        else -> FindingText(stringResource(R.string.security_dns_nover), stringResource(R.string.security_dns_nover_detail))
    }
    is Finding.SplitTunnel -> if (f.selected == 0 && f.applied == 0) {
        FindingText(stringResource(R.string.security_split_none), stringResource(R.string.security_split_none_detail))
    } else {
        val n = if (f.connected) f.applied else f.selected
        FindingText(
            pluralStringResource(R.plurals.split_bypass_count, n, n),
            stringResource(
                if (f.connected && f.applied != f.selected) R.string.security_split_detail_pending else R.string.security_split_detail,
            ),
            stringResource(R.string.split_title),
            a.onSplitTunnel,
        )
    }
    is Finding.ScreenLock -> if (f.level == Level.Good) {
        FindingText(stringResource(R.string.security_screen_lock_on), stringResource(R.string.security_screen_lock_on_detail))
    } else {
        FindingText(
            stringResource(R.string.security_screen_lock_off),
            stringResource(R.string.security_screen_lock_off_detail),
            stringResource(R.string.action_open_settings),
            a.onScreenLockSettings,
        )
    }
    is Finding.AppLock -> if (f.level == Level.Good) {
        FindingText(stringResource(R.string.settings_app_lock), stringResource(R.string.security_app_lock_on_detail))
    } else {
        FindingText(
            stringResource(R.string.settings_app_lock),
            stringResource(if (f.available) R.string.security_app_lock_off_detail else R.string.settings_app_lock_unavailable),
            if (f.available) stringResource(R.string.action_turn_on) else null,
            if (f.available) a.onEnableAppLock else null,
        )
    }
    is Finding.SecureScreen -> if (f.level == Level.Good) {
        FindingText(stringResource(R.string.settings_secure_screen), stringResource(R.string.security_secure_screen_on_detail))
    } else {
        FindingText(
            stringResource(R.string.settings_secure_screen),
            stringResource(R.string.security_secure_screen_off_detail),
            stringResource(R.string.action_turn_on),
            a.onEnableSecureScreen,
        )
    }
}
