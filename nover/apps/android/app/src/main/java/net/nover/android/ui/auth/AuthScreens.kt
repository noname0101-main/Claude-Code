package net.nover.android.ui.auth

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import net.nover.android.AppContainer
import net.nover.android.R
import net.nover.android.core.text.Validation
import net.nover.android.data.SignOutReason
import net.nover.android.ui.components.Gap
import net.nover.android.ui.components.LinkButton
import net.nover.android.ui.components.MessageBanner
import net.nover.android.ui.components.NoverLogo
import net.nover.android.ui.components.NoverTextField
import net.nover.android.ui.components.NoverTopBar
import net.nover.android.ui.components.PrimaryButton
import net.nover.android.ui.components.Tone
import net.nover.android.ui.text.errorMessage
import net.nover.android.ui.theme.NoverColors
import net.nover.android.ui.theme.NoverDimens

@Composable
private fun AuthLayout(
    title: String,
    subtitle: String?,
    onBack: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxSize().imePadding()) {
        if (onBack != null) NoverTopBar(onBack = onBack)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = NoverDimens.lg),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 440.dp).fillMaxWidth()) {
                Gap(if (onBack == null) NoverDimens.xxl else NoverDimens.xs)
                if (onBack == null) {
                    NoverLogo(height = 24.dp)
                    Gap(NoverDimens.xl)
                }
                Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
                if (subtitle != null) {
                    Gap(NoverDimens.xs)
                    Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = NoverColors.TextSecondary)
                }
                Gap(NoverDimens.lg)
                content()
                Gap(NoverDimens.xl)
            }
        }
    }
}

@Composable
private fun FormError(error: Throwable?) {
    if (error == null) return
    MessageBanner(errorMessage(LocalContext.current, error), tone = Tone.Error)
    Gap(NoverDimens.md)
}

@Composable
fun LoginScreen(c: AppContainer, onRegister: () -> Unit, onForgot: () -> Unit, onDeveloper: (() -> Unit)?) {
    val vm = viewModel { LoginViewModel(c) }
    val f by vm.form.collectAsStateWithLifecycle()
    val reason by vm.signOutReason.collectAsStateWithLifecycle()
    val notice by vm.notice.collectAsStateWithLifecycle()
    val endpoint by c.apiConfig.endpoint.collectAsStateWithLifecycle()
    LoginContent(
        form = f,
        signOutReason = reason,
        notice = notice,
        developerApi = if (onDeveloper != null) endpoint.root?.toString() ?: "—" else null,
        actions = LoginActions(
            onEmail = vm::onEmail,
            onPassword = vm::onPassword,
            onSignIn = vm::login,
            onForgot = onForgot,
            onRegister = onRegister,
            onDeveloper = onDeveloper ?: {},
        ),
    )
}

data class LoginActions(
    val onEmail: (String) -> Unit = {},
    val onPassword: (String) -> Unit = {},
    val onSignIn: () -> Unit = {},
    val onForgot: () -> Unit = {},
    val onRegister: () -> Unit = {},
    val onDeveloper: () -> Unit = {},
)

/**
 * The sign-in form. [developerApi] is the API in use, shown with a link to
 * the developer settings, or null in builds without them.
 */
@Composable
fun LoginContent(
    form: FormState,
    signOutReason: SignOutReason?,
    @StringRes notice: Int?,
    developerApi: String?,
    actions: LoginActions,
) {
    AuthLayout(title = stringResource(R.string.login_title), subtitle = stringResource(R.string.login_subtitle)) {
        notice?.let {
            MessageBanner(stringResource(it), tone = Tone.Success)
            Gap(NoverDimens.md)
        }
        when (signOutReason) {
            SignOutReason.Expired -> stringResource(R.string.signed_out_expired)
            SignOutReason.AccountDeleted -> stringResource(R.string.signed_out_deleted)
            SignOutReason.ApiChanged -> stringResource(R.string.signed_out_api_changed)
            else -> null
        }?.let {
            MessageBanner(it)
            Gap(NoverDimens.md)
        }
        NoverTextField(
            value = form.email,
            onValueChange = actions.onEmail,
            label = stringResource(R.string.field_email),
            error = form.emailError?.let { stringResource(it) },
            keyboardType = KeyboardType.Email,
        )
        Gap(NoverDimens.sm)
        NoverTextField(
            value = form.password,
            onValueChange = actions.onPassword,
            label = stringResource(R.string.field_password),
            error = form.passwordError?.let { stringResource(it) },
            password = true,
            imeAction = ImeAction.Done,
            onImeAction = actions.onSignIn,
        )
        Gap(NoverDimens.md)
        FormError(form.error)
        PrimaryButton(stringResource(R.string.action_sign_in), actions.onSignIn, loading = form.submitting)
        Gap(NoverDimens.xs)
        LinkButton(stringResource(R.string.action_forgot_password), actions.onForgot, modifier = Modifier.align(Alignment.CenterHorizontally))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.login_no_account), style = MaterialTheme.typography.bodyMedium, color = NoverColors.TextSecondary)
            LinkButton(stringResource(R.string.action_create_account), actions.onRegister, color = NoverColors.TextPrimary)
        }
        if (developerApi != null) {
            Gap(NoverDimens.lg)
            Text(
                stringResource(R.string.developer_api_in_use, developerApi),
                style = MaterialTheme.typography.bodySmall,
                color = NoverColors.TextSecondary,
            )
            LinkButton(stringResource(R.string.developer_title), actions.onDeveloper)
        }
    }
}

@Composable
fun RegisterScreen(c: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { RegisterViewModel(c) }
    val f by vm.form.collectAsStateWithLifecycle()
    AuthLayout(stringResource(R.string.register_title), stringResource(R.string.register_subtitle), onBack = onBack) {
        NoverTextField(
            value = f.email,
            onValueChange = vm::onEmail,
            label = stringResource(R.string.field_email),
            error = f.emailError?.let { stringResource(it) },
            keyboardType = KeyboardType.Email,
        )
        Gap(NoverDimens.sm)
        NoverTextField(
            value = f.password,
            onValueChange = vm::onPassword,
            label = stringResource(R.string.field_password),
            error = f.passwordError?.let { stringResource(it) },
            supporting = pluralStringResource(R.plurals.field_password_rule, Validation.PASSWORD_MAX, Validation.PASSWORD_MIN, Validation.PASSWORD_MAX),
            password = true,
        )
        Gap(NoverDimens.sm)
        NoverTextField(
            value = f.confirm,
            onValueChange = vm::onConfirm,
            label = stringResource(R.string.field_password_confirm),
            error = f.confirmError?.let { stringResource(it) },
            password = true,
            imeAction = ImeAction.Done,
            onImeAction = vm::register,
        )
        Gap(NoverDimens.md)
        FormError(f.error)
        PrimaryButton(stringResource(R.string.action_create_account), vm::register, loading = f.submitting)
    }
}

@Composable
fun ResetRequestScreen(c: AppContainer, onBack: () -> Unit, onCodeSent: (String) -> Unit) {
    val vm = viewModel { ResetRequestViewModel(c) }
    val f by vm.form.collectAsStateWithLifecycle()
    LaunchedEffect(f.done) {
        if (f.done) {
            vm.consumeDone()
            onCodeSent(Validation.normalizeEmail(f.email))
        }
    }
    AuthLayout(stringResource(R.string.reset_title), stringResource(R.string.reset_subtitle), onBack = onBack) {
        NoverTextField(
            value = f.email,
            onValueChange = vm::onEmail,
            label = stringResource(R.string.field_email),
            error = f.emailError?.let { stringResource(it) },
            keyboardType = KeyboardType.Email,
            imeAction = ImeAction.Done,
            onImeAction = vm::request,
        )
        Gap(NoverDimens.md)
        FormError(f.error)
        PrimaryButton(stringResource(R.string.action_send_code), vm::request, loading = f.submitting)
    }
}

@Composable
fun ResetConfirmScreen(c: AppContainer, email: String, onBack: () -> Unit, onDone: () -> Unit) {
    val vm = viewModel { ResetConfirmViewModel(c, email) }
    val f by vm.form.collectAsStateWithLifecycle()
    val resent by vm.resent.collectAsStateWithLifecycle()
    LaunchedEffect(f.done) { if (f.done) onDone() }
    AuthLayout(stringResource(R.string.reset_confirm_title), stringResource(R.string.reset_confirm_subtitle, email), onBack = onBack) {
        if (resent) {
            MessageBanner(stringResource(R.string.reset_code_resent), tone = Tone.Success)
            Gap(NoverDimens.md)
        }
        NoverTextField(
            value = f.code,
            onValueChange = vm::onCode,
            label = stringResource(R.string.field_code),
            error = f.codeError?.let { stringResource(it) },
            supporting = stringResource(R.string.field_code_hint, Validation.CODE_LENGTH),
            keyboardType = KeyboardType.Ascii,
        )
        Gap(NoverDimens.sm)
        NoverTextField(
            value = f.password,
            onValueChange = vm::onPassword,
            label = stringResource(R.string.field_new_password),
            error = f.passwordError?.let { stringResource(it) },
            supporting = pluralStringResource(R.plurals.field_password_rule, Validation.PASSWORD_MAX, Validation.PASSWORD_MIN, Validation.PASSWORD_MAX),
            password = true,
        )
        Gap(NoverDimens.sm)
        NoverTextField(
            value = f.confirm,
            onValueChange = vm::onConfirm,
            label = stringResource(R.string.field_password_confirm),
            error = f.confirmError?.let { stringResource(it) },
            password = true,
            imeAction = ImeAction.Done,
            onImeAction = vm::confirm,
        )
        Gap(NoverDimens.md)
        FormError(f.error)
        PrimaryButton(stringResource(R.string.action_set_password), vm::confirm, loading = f.submitting)
        Gap(NoverDimens.xs)
        LinkButton(stringResource(R.string.action_resend_code), vm::resend, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
}
