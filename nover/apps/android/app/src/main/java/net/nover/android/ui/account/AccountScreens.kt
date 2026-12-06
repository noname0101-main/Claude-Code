package net.nover.android.ui.account

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import net.nover.android.AppContainer
import net.nover.android.R
import net.nover.android.core.api.Device
import net.nover.android.core.api.SessionInfo
import net.nover.android.core.api.Subscription
import net.nover.android.core.text.Validation
import net.nover.android.ui.components.CardDivider
import net.nover.android.ui.components.ChevronRow
import net.nover.android.ui.components.ConfirmDialog
import net.nover.android.ui.components.Gap
import net.nover.android.ui.components.InfoRow
import net.nover.android.ui.components.ListRow
import net.nover.android.ui.components.LoadingBox
import net.nover.android.ui.components.MessageBanner
import net.nover.android.ui.components.NoverCard
import net.nover.android.ui.components.NoverIcon
import net.nover.android.ui.components.NoverTextField
import net.nover.android.ui.components.PrimaryButton
import net.nover.android.ui.components.SecondaryButton
import net.nover.android.ui.components.SectionLabel
import net.nover.android.ui.components.Tone
import net.nover.android.ui.settings.BodyText
import net.nover.android.ui.settings.SettingsPage
import net.nover.android.ui.settings.openSafely
import net.nover.android.ui.text.errorMessage
import net.nover.android.ui.text.formatDate
import net.nover.android.ui.text.formatTimestamp
import net.nover.android.ui.text.relativeTime
import net.nover.android.ui.theme.NoverColors
import net.nover.android.ui.theme.NoverDimens

@Composable
private fun LoadState(state: Loadable<*>, onRetry: () -> Unit, onDismissAction: () -> Unit) {
    val context = LocalContext.current
    state.actionError?.let {
        MessageBanner(errorMessage(context, it), tone = Tone.Error, actionLabel = stringResource(R.string.action_dismiss), onAction = onDismissAction)
        Gap(NoverDimens.md)
    }
    if (state.data == null) {
        when {
            state.loading -> LoadingBox()
            state.error != null -> MessageBanner(
                errorMessage(context, state.error),
                tone = Tone.Error,
                actionLabel = stringResource(R.string.action_retry),
                onAction = onRetry,
            )
        }
    } else if (state.error != null) {
        MessageBanner(errorMessage(context, state.error), tone = Tone.Error, actionLabel = stringResource(R.string.action_retry), onAction = onRetry)
        Gap(NoverDimens.md)
    }
}

@Composable
fun AccountScreen(
    c: AppContainer,
    onBack: () -> Unit,
    onDevices: () -> Unit,
    onSessions: () -> Unit,
    onChangePassword: () -> Unit,
    onDeleteAccount: () -> Unit,
    onVerifyEmail: () -> Unit,
) {
    val vm = viewModel { AccountViewModel(c) }
    val state by vm.state.collectAsStateWithLifecycle()
    var confirmSignOut by remember { mutableStateOf(false) }
    val context = LocalContext.current

    SettingsPage(stringResource(R.string.account_title), onBack) {
        LoadState(state, vm::load, vm::dismissError)
        val account = state.data
        if (account != null) {
            SectionLabel(stringResource(R.string.account_profile))
            NoverCard {
                InfoRow(stringResource(R.string.field_email), account.user.email)
                CardDivider()
                InfoRow(
                    stringResource(R.string.account_email_verified),
                    stringResource(if (account.user.emailVerified) R.string.value_yes else R.string.value_no),
                )
                if (!account.user.emailVerified) {
                    CardDivider()
                    ChevronRow(stringResource(R.string.verify_title), onClick = onVerifyEmail)
                }
            }
            Gap(NoverDimens.lg)
            SectionLabel(stringResource(R.string.account_subscription))
            val sub = account.subscription
            NoverCard {
                InfoRow(
                    stringResource(R.string.account_subscription_status),
                    stringResource(
                        when (sub.status) {
                            Subscription.STATUS_ACTIVE -> R.string.subscription_active
                            Subscription.STATUS_EXPIRED -> R.string.subscription_expired
                            Subscription.STATUS_CANCELED -> R.string.subscription_canceled
                            else -> R.string.subscription_none
                        },
                    ),
                    valueColor = if (sub.isActive) NoverColors.Success else NoverColors.TextPrimary,
                )
                CardDivider()
                InfoRow(stringResource(R.string.account_plan), sub.plan?.name ?: "—")
                CardDivider()
                InfoRow(stringResource(R.string.account_period_end), formatDate(sub.currentPeriodEnd))
                CardDivider()
                val used = account.devices
                val max = account.limits.maxDevices
                InfoRow(
                    stringResource(R.string.account_devices_used),
                    when {
                        used != null && max != null -> stringResource(R.string.account_devices_of, used, max)
                        used != null -> used.toString()
                        else -> "—"
                    },
                )
            }
            if (!sub.isActive) {
                Gap(NoverDimens.xs)
                BodyText(stringResource(R.string.account_subscription_needed))
            }
            // Buying, codes and card changes happen on the account page in
            // the browser (the customer panel on the API's own address).
            val panel = c.apiConfig.root()?.newBuilder()?.addPathSegment("konto")?.addPathSegment("")?.build()
            if (panel != null) {
                Gap(NoverDimens.sm)
                NoverCard {
                    ListRow(
                        title = stringResource(R.string.account_manage_billing),
                        subtitle = stringResource(R.string.account_manage_billing_detail),
                        onClick = { context.openSafely(Intent(Intent.ACTION_VIEW, panel.toString().toUri())) },
                        trailing = { NoverIcon(R.drawable.ic_open_in_new, null, tint = NoverColors.TextSecondary) },
                    )
                }
            }
        }
        Gap(NoverDimens.lg)
        SectionLabel(stringResource(R.string.account_security))
        NoverCard {
            ChevronRow(stringResource(R.string.devices_title), onClick = onDevices)
            CardDivider()
            ChevronRow(stringResource(R.string.sessions_title), onClick = onSessions)
            CardDivider()
            ChevronRow(stringResource(R.string.password_title), onClick = onChangePassword)
        }
        Gap(NoverDimens.lg)
        SecondaryButton(stringResource(R.string.action_sign_out), { confirmSignOut = true }, modifier = Modifier.fillMaxWidth(), enabled = !state.busy)
        Gap(NoverDimens.lg)
        NoverCard {
            ChevronRow(stringResource(R.string.delete_title), onClick = onDeleteAccount, titleColor = NoverColors.Danger)
        }
    }
    if (confirmSignOut) {
        ConfirmDialog(
            title = stringResource(R.string.sign_out_confirm_title),
            text = stringResource(R.string.sign_out_confirm_text),
            confirmLabel = stringResource(R.string.action_sign_out),
            onConfirm = {
                confirmSignOut = false
                vm.signOut()
            },
            onDismiss = { confirmSignOut = false },
        )
    }
}

@Composable
fun DevicesScreen(c: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { DevicesViewModel(c) }
    val state by vm.state.collectAsStateWithLifecycle()
    var pending by remember { mutableStateOf<Device?>(null) }
    SettingsPage(stringResource(R.string.devices_title), onBack) {
        LoadState(state, vm::load, vm::dismissError)
        val devices = state.data
        if (devices != null) {
            if (devices.isEmpty()) BodyText(stringResource(R.string.devices_empty))
            devices.forEach { d ->
                val isThis = d.id == vm.thisDeviceId
                NoverCard(Modifier.padding(bottom = NoverDimens.sm)) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = NoverDimens.md, end = NoverDimens.sm, top = NoverDimens.sm, bottom = NoverDimens.sm),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(NoverDimens.sm),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(d.name.ifEmpty { d.id }, style = MaterialTheme.typography.titleSmall)
                            if (isThis) Text(stringResource(R.string.devices_this), style = MaterialTheme.typography.bodySmall, color = NoverColors.Success)
                            Text(
                                listOf(d.platform, stringResource(R.string.devices_added, formatDate(d.createdAt))).filter(String::isNotBlank).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = NoverColors.TextSecondary,
                            )
                            listOfNotNull(d.ipv4, d.ipv6).takeIf { it.isNotEmpty() }?.let {
                                Text(it.joinToString("  "), style = MaterialTheme.typography.bodySmall, color = NoverColors.TextSecondary)
                            }
                        }
                        SecondaryButton(stringResource(R.string.action_remove), { pending = d }, enabled = !state.busy)
                    }
                }
            }
        }
    }
    pending?.let { d ->
        val isThis = d.id == vm.thisDeviceId
        ConfirmDialog(
            title = stringResource(R.string.devices_remove_title, d.name.ifEmpty { d.id }),
            text = stringResource(if (isThis) R.string.devices_remove_this_text else R.string.devices_remove_text),
            confirmLabel = stringResource(R.string.action_remove),
            destructive = true,
            onConfirm = {
                pending = null
                vm.remove(d)
            },
            onDismiss = { pending = null },
        )
    }
}

@Composable
fun SessionsScreen(c: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { SessionsViewModel(c) }
    val state by vm.state.collectAsStateWithLifecycle()
    var pending by remember { mutableStateOf<SessionInfo?>(null) }
    SettingsPage(stringResource(R.string.sessions_title), onBack) {
        LoadState(state, vm::load, vm::dismissError)
        state.data?.let { sessions ->
            if (sessions.isEmpty()) BodyText(stringResource(R.string.sessions_empty))
            sessions.forEach { s ->
                NoverCard(Modifier.padding(bottom = NoverDimens.sm)) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = NoverDimens.md, end = NoverDimens.sm, top = NoverDimens.sm, bottom = NoverDimens.sm),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(NoverDimens.sm),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(s.clientName.ifEmpty { stringResource(R.string.sessions_unnamed) }, style = MaterialTheme.typography.titleSmall)
                            if (s.current) Text(stringResource(R.string.sessions_this), style = MaterialTheme.typography.bodySmall, color = NoverColors.Success)
                            Text(stringResource(R.string.sessions_last_used, relativeTime(s.lastUsedAt)), style = MaterialTheme.typography.bodySmall, color = NoverColors.TextSecondary)
                            Text(stringResource(R.string.sessions_created, formatTimestamp(s.createdAt)), style = MaterialTheme.typography.bodySmall, color = NoverColors.TextSecondary)
                        }
                        SecondaryButton(stringResource(R.string.action_revoke), { pending = s }, enabled = !state.busy)
                    }
                }
            }
        }
    }
    pending?.let { s ->
        ConfirmDialog(
            title = stringResource(R.string.sessions_revoke_title),
            text = stringResource(
                if (s.current) R.string.sessions_revoke_current_text else R.string.sessions_revoke_text,
                s.clientName.ifEmpty { stringResource(R.string.sessions_unnamed) },
            ),
            confirmLabel = stringResource(R.string.action_revoke),
            destructive = true,
            onConfirm = {
                pending = null
                vm.revoke(s)
            },
            onDismiss = { pending = null },
        )
    }
}

@Composable
fun ChangePasswordScreen(c: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { ChangePasswordViewModel(c) }
    val f by vm.form.collectAsStateWithLifecycle()
    val context = LocalContext.current
    SettingsPage(stringResource(R.string.password_title), onBack) {
        Gap(NoverDimens.xs)
        if (f.done) {
            MessageBanner(stringResource(R.string.password_changed), tone = Tone.Success)
            Gap(NoverDimens.md)
        }
        NoverTextField(f.current, vm::onCurrent, stringResource(R.string.field_current_password), error = f.currentError?.let { stringResource(it) }, password = true)
        Gap(NoverDimens.sm)
        NoverTextField(
            f.new,
            vm::onNew,
            stringResource(R.string.field_new_password),
            error = f.newError?.let { stringResource(it) },
            supporting = pluralStringResource(R.plurals.field_password_rule, Validation.PASSWORD_MAX, Validation.PASSWORD_MIN, Validation.PASSWORD_MAX),
            password = true,
        )
        Gap(NoverDimens.sm)
        NoverTextField(
            f.confirm,
            vm::onConfirm,
            stringResource(R.string.field_password_confirm),
            error = f.confirmError?.let { stringResource(it) },
            password = true,
            imeAction = ImeAction.Done,
            onImeAction = vm::submit,
        )
        Gap(NoverDimens.md)
        f.error?.let {
            MessageBanner(errorMessage(context, it), tone = Tone.Error)
            Gap(NoverDimens.md)
        }
        BodyText(stringResource(R.string.password_others_signed_out))
        Gap(NoverDimens.md)
        PrimaryButton(stringResource(R.string.action_change_password), vm::submit, loading = f.busy)
    }
}

@Composable
fun DeleteAccountScreen(c: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { DeleteAccountViewModel(c) }
    val password by vm.password.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    var confirm by remember { mutableStateOf(false) }
    val context = LocalContext.current
    SettingsPage(stringResource(R.string.delete_title), onBack) {
        Gap(NoverDimens.xs)
        BodyText(stringResource(R.string.delete_explain))
        Gap(NoverDimens.md)
        NoverTextField(
            password,
            vm::onPassword,
            stringResource(R.string.field_password),
            password = true,
            imeAction = ImeAction.Done,
            onImeAction = { if (password.isNotEmpty()) confirm = true },
        )
        Gap(NoverDimens.md)
        error?.let {
            MessageBanner(errorMessage(context, it), tone = Tone.Error)
            Gap(NoverDimens.md)
        }
        SecondaryButton(
            stringResource(R.string.action_delete_account),
            { confirm = true },
            modifier = Modifier.fillMaxWidth(),
            enabled = password.isNotEmpty() && !busy,
            color = NoverColors.Danger,
        )
    }
    if (confirm) {
        ConfirmDialog(
            title = stringResource(R.string.delete_confirm_title),
            text = stringResource(R.string.delete_confirm_text),
            confirmLabel = stringResource(R.string.action_delete_account),
            destructive = true,
            onConfirm = {
                confirm = false
                vm.delete()
            },
            onDismiss = { confirm = false },
        )
    }
}

@Composable
fun VerifyEmailScreen(c: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { VerifyEmailViewModel(c) }
    val f by vm.form.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(f.done) { if (f.done) onBack() }
    SettingsPage(stringResource(R.string.verify_title), onBack) {
        Gap(NoverDimens.xs)
        BodyText(stringResource(R.string.verify_explain))
        Gap(NoverDimens.md)
        if (f.sent) {
            MessageBanner(stringResource(R.string.verify_sent), tone = Tone.Success)
            Gap(NoverDimens.md)
        }
        f.error?.let {
            MessageBanner(errorMessage(context, it), tone = Tone.Error)
            Gap(NoverDimens.md)
        }
        SecondaryButton(
            stringResource(if (f.sent) R.string.action_resend_code else R.string.action_send_code),
            vm::send,
            modifier = Modifier.fillMaxWidth(),
            enabled = !f.busy,
        )
        Gap(NoverDimens.md)
        NoverTextField(
            f.code,
            vm::onCode,
            stringResource(R.string.field_code),
            error = f.codeError?.let { stringResource(it) },
            supporting = stringResource(R.string.field_code_hint, Validation.CODE_LENGTH),
            keyboardType = KeyboardType.Ascii,
            imeAction = ImeAction.Done,
            onImeAction = vm::confirm,
        )
        Gap(NoverDimens.md)
        PrimaryButton(stringResource(R.string.action_verify), vm::confirm, loading = f.busy)
    }
}
