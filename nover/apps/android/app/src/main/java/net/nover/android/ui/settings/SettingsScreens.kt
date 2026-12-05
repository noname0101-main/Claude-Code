package net.nover.android.ui.settings

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.nover.android.AppContainer
import net.nover.android.BuildConfig
import net.nover.android.R
import net.nover.android.core.net.ApiUrlPolicy
import net.nover.android.core.text.Validation
import net.nover.android.core.tunnel.DnsMode
import net.nover.android.data.ApiSource
import net.nover.android.ui.components.CardDivider
import net.nover.android.ui.components.ChevronRow
import net.nover.android.ui.components.Gap
import net.nover.android.ui.components.InfoRow
import net.nover.android.ui.components.ListRow
import net.nover.android.ui.components.MessageBanner
import net.nover.android.ui.components.NoverCard
import net.nover.android.ui.components.NoverTextField
import net.nover.android.ui.components.NoverTopBar
import net.nover.android.ui.components.PrimaryButton
import net.nover.android.ui.components.SecondaryButton
import net.nover.android.ui.components.SectionLabel
import net.nover.android.ui.components.SwitchRow
import net.nover.android.ui.components.Tone
import net.nover.android.ui.lock.AuthResult
import net.nover.android.ui.lock.deviceSecure
import net.nover.android.ui.lock.rememberDeviceAuthenticator
import net.nover.android.ui.theme.NoverColors
import net.nover.android.ui.theme.NoverDimens

/** Scrollable page with a top bar, used by the settings and account screens. */
@Composable
fun SettingsPage(title: String, onBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().imePadding()) {
        NoverTopBar(title = title, onBack = onBack)
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = NoverDimens.md),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()) {
                content()
                Gap(NoverDimens.xl)
            }
        }
    }
}

@Composable
fun BodyText(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = NoverColors.TextSecondary, modifier = modifier.padding(horizontal = NoverDimens.xxs))
}

private fun Context.notificationsAllowed(): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

internal fun Context.openSafely(intent: Intent): Boolean = try {
    startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (_: ActivityNotFoundException) {
    // Some builds lack the screen; nothing else to offer.
    false
}

@Composable
fun SettingsScreen(
    c: AppContainer,
    onBack: () -> Unit,
    onAlwaysOn: () -> Unit,
    onDns: () -> Unit,
    onAccount: () -> Unit,
    onDeveloper: (() -> Unit)?,
    onSecurityCheck: () -> Unit = {},
    onSplitTunnel: () -> Unit = {},
    onHistory: () -> Unit = {},
    onHelp: () -> Unit = {},
) {
    val context = LocalContext.current
    val appLock by c.prefs.appLock.collectAsStateWithLifecycle()
    val secureScreen by c.prefs.secureScreen.collectAsStateWithLifecycle()
    val excluded by c.prefs.excludedApps.collectAsStateWithLifecycle()
    val keepHistory by c.prefs.keepHistory.collectAsStateWithLifecycle()
    var lockFailed by remember { mutableStateOf(false) }
    val enableLock = rememberDeviceAuthenticator(
        title = stringResource(R.string.lock_enable_prompt_title),
        subtitle = stringResource(R.string.lock_prompt_subtitle),
        onStarted = c.lock::onAuthenticationStarted,
    ) { result ->
        // Turning the lock on proves the prompt works on this phone first.
        c.lock.onAuthenticationFinished(false)
        if (result == AuthResult.Success) c.prefs.setAppLock(true)
        lockFailed = result != AuthResult.Success
    }
    val autoConnect by c.prefs.autoConnect.collectAsStateWithLifecycle()
    val alerts by c.prefs.connectionAlerts.collectAsStateWithLifecycle()
    val dnsMode by c.prefs.dnsMode.collectAsStateWithLifecycle()
    val customDns by c.prefs.customDns.collectAsStateWithLifecycle()
    val session by c.session.state.collectAsStateWithLifecycle()
    var blocked by remember { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        c.prefs.setConnectionAlerts(granted)
        blocked = !granted
    }

    SettingsContent(
        ui = SettingsUi(
            autoConnect = autoConnect,
            connectionAlerts = alerts && context.notificationsAllowed(),
            notificationsBlocked = blocked,
            customDns = if (dnsMode == DnsMode.Custom && customDns.isNotEmpty()) customDns else null,
            email = (session as? net.nover.android.data.SessionState.SignedIn)?.email,
            showLanguage = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
            showDeveloper = onDeveloper != null,
            version = BuildConfig.VERSION_NAME,
            appLock = appLock,
            appLockAvailable = context.deviceSecure(),
            appLockFailed = lockFailed,
            secureScreen = secureScreen,
            excludedApps = excluded.size,
            keepHistory = keepHistory,
        ),
        actions = SettingsActions(
            onBack = onBack,
            onAutoConnect = c.prefs::setAutoConnect,
            onAlwaysOn = onAlwaysOn,
            onDns = onDns,
            onAlerts = { on ->
                when {
                    !on -> c.prefs.setConnectionAlerts(false)
                    context.notificationsAllowed() -> c.prefs.setConnectionAlerts(true)
                    else -> permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            },
            onOpenNotificationSettings = {
                context.openSafely(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                )
            },
            onLanguage = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.openSafely(Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                }
            },
            onAccount = onAccount,
            onDeveloper = onDeveloper ?: {},
            onSecurityCheck = onSecurityCheck,
            onAppLock = { on ->
                lockFailed = false
                if (on) enableLock() else c.prefs.setAppLock(false)
            },
            onSecureScreen = c.prefs::setSecureScreen,
            onSplitTunnel = onSplitTunnel,
            onHistory = onHistory,
            onHelp = onHelp,
        ),
    )
}

data class SettingsUi(
    val autoConnect: Boolean = false,
    /** On, and the system lets the app post notifications. */
    val connectionAlerts: Boolean = false,
    /** The user refused the notification permission. */
    val notificationsBlocked: Boolean = false,
    /** Custom DNS servers, or null when NOVER's resolver is used. */
    val customDns: List<String>? = null,
    val email: String? = null,
    /** Per-app language settings exist (Android 13+). */
    val showLanguage: Boolean = false,
    val showDeveloper: Boolean = false,
    val version: String = "",
    val appLock: Boolean = false,
    /** The phone has a screen lock to check against. */
    val appLockAvailable: Boolean = true,
    /** Turning the lock on was cancelled or failed. */
    val appLockFailed: Boolean = false,
    val secureScreen: Boolean = false,
    /** Apps chosen to bypass the VPN. */
    val excludedApps: Int = 0,
    val keepHistory: Boolean = true,
)

data class SettingsActions(
    val onBack: () -> Unit = {},
    val onAutoConnect: (Boolean) -> Unit = {},
    val onAlwaysOn: () -> Unit = {},
    val onDns: () -> Unit = {},
    val onAlerts: (Boolean) -> Unit = {},
    val onOpenNotificationSettings: () -> Unit = {},
    val onLanguage: () -> Unit = {},
    val onAccount: () -> Unit = {},
    val onDeveloper: () -> Unit = {},
    val onSecurityCheck: () -> Unit = {},
    val onAppLock: (Boolean) -> Unit = {},
    val onSecureScreen: (Boolean) -> Unit = {},
    val onSplitTunnel: () -> Unit = {},
    val onHistory: () -> Unit = {},
    val onHelp: () -> Unit = {},
)

@Composable
fun SettingsContent(ui: SettingsUi, actions: SettingsActions) {
    SettingsPage(stringResource(R.string.settings_title), actions.onBack) {
        SectionLabel(stringResource(R.string.settings_connection))
        NoverCard {
            SwitchRow(
                title = stringResource(R.string.settings_auto_connect),
                subtitle = stringResource(R.string.settings_auto_connect_detail),
                checked = ui.autoConnect,
                onCheckedChange = actions.onAutoConnect,
            )
            CardDivider()
            ChevronRow(stringResource(R.string.always_on_title), stringResource(R.string.always_on_row_detail), actions.onAlwaysOn)
            CardDivider()
            ChevronRow(
                stringResource(R.string.dns_title),
                ui.customDns?.let { stringResource(R.string.dns_custom_summary, it.joinToString(", ")) } ?: stringResource(R.string.dns_nover),
                actions.onDns,
            )
        }
        Gap(NoverDimens.lg)
        SectionLabel(stringResource(R.string.settings_security))
        NoverCard {
            ChevronRow(stringResource(R.string.security_title), stringResource(R.string.security_row_detail), actions.onSecurityCheck)
            CardDivider()
            ChevronRow(
                stringResource(R.string.split_title),
                if (ui.excludedApps == 0) {
                    stringResource(R.string.split_row_none)
                } else {
                    pluralStringResource(R.plurals.split_bypass_count, ui.excludedApps, ui.excludedApps)
                },
                actions.onSplitTunnel,
            )
            CardDivider()
            SwitchRow(
                title = stringResource(R.string.settings_app_lock),
                subtitle = stringResource(if (ui.appLockAvailable || ui.appLock) R.string.settings_app_lock_detail else R.string.settings_app_lock_unavailable),
                checked = ui.appLock,
                onCheckedChange = actions.onAppLock,
                enabled = ui.appLockAvailable || ui.appLock,
            )
            CardDivider()
            SwitchRow(
                title = stringResource(R.string.settings_secure_screen),
                subtitle = stringResource(R.string.settings_secure_screen_detail),
                checked = ui.secureScreen,
                onCheckedChange = actions.onSecureScreen,
            )
            CardDivider()
            ChevronRow(
                stringResource(R.string.history_title),
                stringResource(if (ui.keepHistory) R.string.history_row_on else R.string.history_row_off),
                actions.onHistory,
            )
        }
        if (ui.appLockFailed) {
            Gap(NoverDimens.xs)
            MessageBanner(stringResource(R.string.lock_enable_failed), tone = Tone.Error)
        }
        Gap(NoverDimens.lg)
        SectionLabel(stringResource(R.string.settings_notifications))
        NoverCard {
            SwitchRow(
                title = stringResource(R.string.settings_alerts),
                subtitle = stringResource(R.string.settings_alerts_detail),
                checked = ui.connectionAlerts,
                onCheckedChange = actions.onAlerts,
            )
        }
        if (ui.notificationsBlocked) {
            Gap(NoverDimens.xs)
            MessageBanner(
                stringResource(R.string.settings_notifications_blocked),
                tone = Tone.Error,
                actionLabel = stringResource(R.string.action_open_settings),
                onAction = actions.onOpenNotificationSettings,
            )
        }
        if (ui.showLanguage) {
            Gap(NoverDimens.lg)
            SectionLabel(stringResource(R.string.settings_language))
            NoverCard {
                ChevronRow(stringResource(R.string.settings_language), stringResource(R.string.settings_language_detail), onClick = actions.onLanguage)
            }
        }
        Gap(NoverDimens.lg)
        SectionLabel(stringResource(R.string.account_title))
        NoverCard {
            ChevronRow(stringResource(R.string.account_title), ui.email, actions.onAccount)
        }
        if (ui.showDeveloper) {
            Gap(NoverDimens.lg)
            SectionLabel(stringResource(R.string.developer_section))
            NoverCard { ChevronRow(stringResource(R.string.developer_title), stringResource(R.string.developer_row_detail), actions.onDeveloper) }
        }
        Gap(NoverDimens.lg)
        SectionLabel(stringResource(R.string.help_title))
        NoverCard {
            ChevronRow(stringResource(R.string.help_title), stringResource(R.string.help_row_detail), actions.onHelp)
        }
        Gap(NoverDimens.lg)
        SectionLabel(stringResource(R.string.settings_about))
        NoverCard {
            InfoRow(stringResource(R.string.settings_version), ui.version)
        }
    }
}

@Composable
fun AlwaysOnScreen(c: AppContainer, onBack: () -> Unit) {
    val context = LocalContext.current
    val flags by c.vpn.systemFlags.collectAsStateWithLifecycle()
    SettingsPage(stringResource(R.string.always_on_title), onBack) {
        Gap(NoverDimens.xs)
        BodyText(stringResource(R.string.always_on_explain_1))
        Gap(NoverDimens.sm)
        BodyText(stringResource(R.string.always_on_explain_2))
        Gap(NoverDimens.sm)
        BodyText(stringResource(R.string.always_on_explain_3))
        Gap(NoverDimens.lg)
        SectionLabel(stringResource(R.string.always_on_status))
        NoverCard {
            val f = flags
            if (f != null) {
                InfoRow(stringResource(R.string.always_on_status_always_on), stringResource(if (f.alwaysOn) R.string.value_on else R.string.value_off))
                CardDivider()
                InfoRow(stringResource(R.string.always_on_status_lockdown), stringResource(if (f.lockdown) R.string.value_on else R.string.value_off))
            } else {
                ListRow(
                    title = stringResource(R.string.always_on_status_unknown),
                    subtitle = stringResource(R.string.always_on_status_unknown_detail),
                    role = null,
                )
            }
        }
        Gap(NoverDimens.lg)
        PrimaryButton(stringResource(R.string.always_on_open), onClick = { context.openSafely(Intent(Settings.ACTION_VPN_SETTINGS)) })
    }
}

@Composable
fun DnsScreen(c: AppContainer, onBack: () -> Unit) {
    val savedMode by c.prefs.dnsMode.collectAsStateWithLifecycle()
    val savedCustom by c.prefs.customDns.collectAsStateWithLifecycle()
    var mode by rememberSaveable { mutableStateOf(savedMode) }
    var text by rememberSaveable { mutableStateOf(savedCustom.joinToString(", ")) }
    var error by rememberSaveable { mutableStateOf<Int?>(null) }
    var saved by rememberSaveable { mutableStateOf(false) }
    val vpnBusy = c.vpn.state.collectAsStateWithLifecycle().value.isBusy

    SettingsPage(stringResource(R.string.dns_title), onBack) {
        Gap(NoverDimens.xs)
        BodyText(stringResource(R.string.dns_explain))
        Gap(NoverDimens.md)
        NoverCard {
            DnsOption(stringResource(R.string.dns_nover), stringResource(R.string.dns_nover_detail), mode == DnsMode.Nover) {
                mode = DnsMode.Nover
                saved = false
            }
            CardDivider()
            DnsOption(stringResource(R.string.dns_custom), stringResource(R.string.dns_custom_detail), mode == DnsMode.Custom) {
                mode = DnsMode.Custom
                saved = false
            }
        }
        if (mode == DnsMode.Custom) {
            Gap(NoverDimens.md)
            NoverTextField(
                value = text,
                onValueChange = {
                    text = it
                    error = null
                    saved = false
                },
                label = stringResource(R.string.dns_servers_field),
                supporting = stringResource(R.string.dns_servers_hint, Validation.MAX_CUSTOM_DNS),
                error = error?.let { stringResource(it) },
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Done,
            )
        }
        Gap(NoverDimens.md)
        if (saved) {
            MessageBanner(stringResource(if (vpnBusy) R.string.dns_saved_reconnect else R.string.dns_saved), tone = Tone.Success)
            Gap(NoverDimens.md)
        }
        PrimaryButton(stringResource(R.string.action_save), onClick = {
            if (mode == DnsMode.Nover) {
                c.prefs.setDns(DnsMode.Nover, savedCustom)
                saved = true
            } else {
                val list = Validation.parseDnsList(text)
                error = when (Validation.checkDnsList(list)) {
                    null -> null
                    Validation.DnsProblem.EMPTY -> R.string.dns_error_empty
                    Validation.DnsProblem.TOO_MANY -> R.string.dns_error_too_many
                    Validation.DnsProblem.INVALID_ADDRESS -> R.string.dns_error_invalid
                }
                if (error == null) {
                    c.prefs.setDns(DnsMode.Custom, list)
                    text = list.joinToString(", ")
                    saved = true
                }
            }
        })
    }
}

@Composable
private fun DnsOption(title: String, detail: String, selected: Boolean, onSelect: () -> Unit) {
    ListRow(
        title = title,
        subtitle = detail,
        modifier = Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
        role = null,
        leading = {
            RadioButton(
                selected = selected,
                onClick = null,
                colors = RadioButtonDefaults.colors(selectedColor = NoverColors.Accent, unselectedColor = NoverColors.TextSecondary),
            )
        },
    )
}

@Composable
fun DeveloperScreen(c: AppContainer, onBack: () -> Unit) {
    val endpoint by c.apiConfig.endpoint.collectAsStateWithLifecycle()
    val stored by c.prefs.developerApiUrl.collectAsStateWithLifecycle()
    var text by rememberSaveable { mutableStateOf(stored) }
    var error by rememberSaveable { mutableStateOf<Int?>(null) }

    SettingsPage(stringResource(R.string.developer_title), onBack) {
        Gap(NoverDimens.xs)
        BodyText(stringResource(R.string.developer_explain))
        Gap(NoverDimens.md)
        NoverCard {
            InfoRow(stringResource(R.string.developer_in_use), endpoint.root?.toString() ?: "—", mono = true)
            CardDivider()
            InfoRow(
                stringResource(R.string.developer_source),
                stringResource(
                    when (endpoint.source) {
                        ApiSource.Build -> R.string.developer_source_build
                        ApiSource.Developer -> R.string.developer_source_developer
                        ApiSource.None -> R.string.developer_source_none
                    },
                ),
            )
            CardDivider()
            InfoRow(stringResource(R.string.developer_build_url), BuildConfig.API_BASE_URL.ifEmpty { "—" }, mono = true)
        }
        Gap(NoverDimens.md)
        NoverTextField(
            value = text,
            onValueChange = {
                text = it
                error = null
            },
            label = stringResource(R.string.developer_url_field),
            supporting = stringResource(R.string.developer_url_hint),
            error = error?.let { stringResource(it) },
            keyboardType = KeyboardType.Uri,
            imeAction = ImeAction.Done,
        )
        Gap(NoverDimens.md)
        PrimaryButton(stringResource(R.string.action_save), onClick = {
            val result = c.apiConfig.setDeveloperUrl(text)
            error = when (result) {
                is ApiUrlPolicy.Result.Invalid -> when (result.problem) {
                    ApiUrlPolicy.Problem.NOT_HTTPS, ApiUrlPolicy.Problem.CLEARTEXT_HOST_NOT_ALLOWED -> R.string.developer_error_cleartext
                    else -> R.string.developer_error_invalid
                }
                else -> null
            }
            if (result is ApiUrlPolicy.Result.Valid) text = result.root.toString()
        })
        Gap(NoverDimens.xs)
        SecondaryButton(stringResource(R.string.developer_clear), onClick = {
            c.apiConfig.setDeveloperUrl("")
            text = ""
            error = null
        }, modifier = Modifier.fillMaxWidth())
    }
}
