package net.nover.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import net.nover.android.AppContainer
import net.nover.android.R
import net.nover.android.data.SessionState
import net.nover.android.ui.account.AccountScreen
import net.nover.android.ui.account.ChangePasswordScreen
import net.nover.android.ui.account.DeleteAccountScreen
import net.nover.android.ui.account.DevicesScreen
import net.nover.android.ui.account.SessionsScreen
import net.nover.android.ui.account.VerifyEmailScreen
import net.nover.android.ui.auth.LoginScreen
import net.nover.android.ui.auth.RegisterScreen
import net.nover.android.ui.auth.ResetConfirmScreen
import net.nover.android.ui.auth.ResetRequestScreen
import net.nover.android.ui.components.Gap
import net.nover.android.ui.components.NoverLogo
import net.nover.android.ui.components.PrimaryButton
import net.nover.android.ui.dashboard.DashboardScreen
import net.nover.android.ui.help.HelpScreen
import net.nover.android.ui.history.HistoryScreen
import net.nover.android.ui.lock.LockScreen
import net.nover.android.ui.navigation.Navigator
import net.nover.android.ui.navigation.Route
import net.nover.android.ui.security.SecurityCheckScreen
import net.nover.android.ui.security.SplitTunnelScreen
import net.nover.android.ui.servers.ServersScreen
import net.nover.android.ui.settings.AlwaysOnScreen
import net.nover.android.ui.settings.DeveloperScreen
import net.nover.android.ui.settings.DnsScreen
import net.nover.android.ui.settings.SettingsScreen
import net.nover.android.ui.theme.NoverColors
import net.nover.android.ui.theme.NoverDimens

@Composable
fun AppRoot(c: AppContainer) {
    val endpoint by c.apiConfig.endpoint.collectAsStateWithLifecycle()
    val session by c.session.state.collectAsStateWithLifecycle()
    val root = when {
        !endpoint.configured -> Route.NotConfigured
        session is SessionState.SignedIn -> Route.Dashboard
        else -> Route.Login
    }
    val navigator = remember { Navigator(root) }
    val saveable = rememberSaveableStateHolder()
    navigator.onRemoved = saveable::removeState
    LaunchedEffect(root) { navigator.resetTo(root) }
    // The tile or widget asked to connect: that happens on the dashboard.
    val connectRequest by c.connectRequest.collectAsStateWithLifecycle()
    LaunchedEffect(connectRequest) {
        if (connectRequest != null && root == Route.Dashboard) navigator.resetTo(Route.Dashboard)
    }
    val locked by c.lock.locked.collectAsStateWithLifecycle()
    BackHandler(enabled = navigator.canGoBack && !locked) { navigator.pop() }

    val entry = navigator.current
    Box(
        Modifier
            .fillMaxSize()
            .background(NoverColors.Background)
            .safeDrawingPadding(),
    ) {
        if (locked) {
            // Nothing of the app is composed behind the lock screen.
            LockScreen(c)
            return@Box
        }
        saveable.SaveableStateProvider(entry.key) {
            CompositionLocalProvider(LocalViewModelStoreOwner provides entry) {
                Screen(entry.route, navigator, c)
            }
        }
    }
}

@Composable
private fun Screen(route: Route, nav: Navigator, c: AppContainer) {
    val back: () -> Unit = { nav.pop() }
    val developer: (() -> Unit)? = if (c.apiConfig.isDebugBuild) ({ nav.push(Route.Developer) }) else null
    when (route) {
        Route.NotConfigured -> NotConfiguredScreen(onDeveloper = developer)
        Route.Login -> LoginScreen(
            c,
            onRegister = { nav.push(Route.Register) },
            onForgot = { nav.push(Route.ResetRequest) },
            onDeveloper = developer,
        )
        Route.Register -> RegisterScreen(c, onBack = back)
        Route.ResetRequest -> ResetRequestScreen(c, onBack = back, onCodeSent = { nav.push(Route.ResetConfirm(it)) })
        is Route.ResetConfirm -> ResetConfirmScreen(c, route.email, onBack = back, onDone = { nav.resetTo(Route.Login) })
        Route.Dashboard -> DashboardScreen(
            c,
            onServers = { nav.push(Route.Servers) },
            onAccount = { nav.push(Route.Account) },
            onSettings = { nav.push(Route.Settings) },
            onSecurityCheck = { nav.push(Route.SecurityCheck) },
            onHistory = { nav.push(Route.History) },
            onHelp = { nav.push(Route.Help) },
        )
        Route.Servers -> ServersScreen(c, onBack = back)
        Route.Settings -> SettingsScreen(
            c,
            onBack = back,
            onAlwaysOn = { nav.push(Route.AlwaysOn) },
            onDns = { nav.push(Route.Dns) },
            onAccount = { nav.push(Route.Account) },
            onDeveloper = developer,
            onSecurityCheck = { nav.push(Route.SecurityCheck) },
            onSplitTunnel = { nav.push(Route.SplitTunnel) },
            onHistory = { nav.push(Route.History) },
            onHelp = { nav.push(Route.Help) },
        )
        Route.AlwaysOn -> AlwaysOnScreen(c, onBack = back)
        Route.Dns -> DnsScreen(c, onBack = back)
        Route.Account -> AccountScreen(
            c,
            onBack = back,
            onDevices = { nav.push(Route.Devices) },
            onSessions = { nav.push(Route.Sessions) },
            onChangePassword = { nav.push(Route.ChangePassword) },
            onDeleteAccount = { nav.push(Route.DeleteAccount) },
            onVerifyEmail = { nav.push(Route.VerifyEmail) },
        )
        Route.Devices -> DevicesScreen(c, onBack = back)
        Route.Sessions -> SessionsScreen(c, onBack = back)
        Route.ChangePassword -> ChangePasswordScreen(c, onBack = back)
        Route.DeleteAccount -> DeleteAccountScreen(c, onBack = back)
        Route.VerifyEmail -> VerifyEmailScreen(c, onBack = back)
        Route.SecurityCheck -> SecurityCheckScreen(
            c,
            onBack = back,
            onDns = { nav.push(Route.Dns) },
            onSplitTunnel = { nav.push(Route.SplitTunnel) },
        )
        Route.SplitTunnel -> SplitTunnelScreen(c, onBack = back)
        Route.History -> HistoryScreen(c, onBack = back)
        Route.Help -> HelpScreen(c, onBack = back, onSecurityCheck = { nav.push(Route.SecurityCheck) })
        Route.Developer -> if (c.apiConfig.isDebugBuild) DeveloperScreen(c, onBack = back)
    }
}

/** Shown when the build has no API URL (and, in debug builds, none was entered). */
@Composable
private fun NotConfiguredScreen(onDeveloper: (() -> Unit)?) {
    Column(
        Modifier.fillMaxSize().padding(NoverDimens.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 440.dp).fillMaxWidth()) {
            Gap(NoverDimens.xxl)
            NoverLogo(height = 24.dp)
            Gap(NoverDimens.xl)
            Text(
                stringResource(R.string.not_configured_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.semantics { heading() },
            )
            Gap(NoverDimens.sm)
            Text(stringResource(R.string.not_configured_text), style = MaterialTheme.typography.bodyMedium, color = NoverColors.TextSecondary)
            if (onDeveloper != null) {
                Gap(NoverDimens.lg)
                Text(stringResource(R.string.not_configured_debug), style = MaterialTheme.typography.bodyMedium, color = NoverColors.TextSecondary)
                Gap(NoverDimens.md)
                PrimaryButton(stringResource(R.string.developer_title), onDeveloper)
            }
        }
    }
}
