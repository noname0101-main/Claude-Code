package net.nover.android.ui.auth

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import net.nover.android.AppContainer
import net.nover.android.R
import net.nover.android.core.text.Validation

/** Field errors are string resources; [error] is a failure from the API. */
data class FormState(
    val email: String = "",
    val password: String = "",
    val confirm: String = "",
    val code: String = "",
    @param:StringRes val emailError: Int? = null,
    @param:StringRes val passwordError: Int? = null,
    @param:StringRes val confirmError: Int? = null,
    @param:StringRes val codeError: Int? = null,
    val submitting: Boolean = false,
    val error: Throwable? = null,
    /** Set once the action succeeded (screens react by navigating). */
    val done: Boolean = false,
)

abstract class FormViewModel : ViewModel() {
    protected val _form = MutableStateFlow(FormState())
    val form: StateFlow<FormState> = _form.asStateFlow()

    fun onEmail(v: String) = _form.update { it.copy(email = v, emailError = null, error = null) }
    fun onPassword(v: String) = _form.update { it.copy(password = v, passwordError = null, error = null) }
    fun onConfirm(v: String) = _form.update { it.copy(confirm = v, confirmError = null, error = null) }
    fun onCode(v: String) = _form.update { it.copy(code = v.take(Validation.CODE_LENGTH + 4), codeError = null, error = null) }

    protected fun submit(action: suspend () -> Unit) {
        if (_form.value.submitting) return
        _form.update { it.copy(submitting = true, error = null) }
        viewModelScope.launch {
            try {
                action()
                _form.update { it.copy(submitting = false, done = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _form.update { it.copy(submitting = false, error = e) }
            }
        }
    }

    protected fun emailError(): Int? = when (Validation.checkEmail(_form.value.email)) {
        null -> null
        Validation.EmailProblem.EMPTY -> R.string.field_email_required
        else -> R.string.field_email_invalid
    }

    protected fun newPasswordError(): Int? = when (Validation.checkPassword(_form.value.password)) {
        null -> null
        Validation.PasswordProblem.EMPTY -> R.string.field_password_required
        Validation.PasswordProblem.TOO_SHORT -> R.string.field_password_too_short
        Validation.PasswordProblem.TOO_LONG -> R.string.field_password_too_long
    }

    protected fun confirmError(): Int? =
        if (Validation.passwordsMatch(_form.value.password, _form.value.confirm)) null else R.string.field_password_mismatch
}

class LoginViewModel(private val c: AppContainer) : FormViewModel() {
    val signOutReason = c.session.lastSignOut
    val notice = c.authNotice

    fun login() {
        val f = _form.value
        // Sign-in only needs a non-empty password; the length rule applies when one is chosen.
        val emailErr = emailError()
        val pwErr = if (f.password.isEmpty()) R.string.field_password_required else null
        _form.update { it.copy(emailError = emailErr, passwordError = pwErr) }
        if (emailErr != null || pwErr != null) return
        submit {
            c.auth.login(Validation.normalizeEmail(f.email), f.password)
            c.session.consumeSignOutReason()
            c.authNotice.value = null
        }
    }
}

class RegisterViewModel(private val c: AppContainer) : FormViewModel() {
    fun register() {
        val f = _form.value
        val e = emailError()
        val p = newPasswordError()
        val m = if (p == null) confirmError() else null
        _form.update { it.copy(emailError = e, passwordError = p, confirmError = m) }
        if (e != null || p != null || m != null) return
        submit { c.auth.register(Validation.normalizeEmail(f.email), f.password) }
    }
}

class ResetRequestViewModel(private val c: AppContainer) : FormViewModel() {
    fun request() {
        val e = emailError()
        _form.update { it.copy(emailError = e) }
        if (e != null) return
        val email = Validation.normalizeEmail(_form.value.email)
        submit { c.auth.requestPasswordReset(email) }
    }

    fun consumeDone() = _form.update { it.copy(done = false) }
}

class ResetConfirmViewModel(private val c: AppContainer, email: String) : FormViewModel() {
    init {
        _form.update { it.copy(email = email) }
    }

    fun confirm() {
        val codeErr = when (Validation.checkCode(_form.value.code)) {
            null -> null
            Validation.CodeProblem.EMPTY -> R.string.field_code_required
            else -> R.string.field_code_invalid
        }
        val p = newPasswordError()
        val m = if (p == null) confirmError() else null
        _form.update { it.copy(codeError = codeErr, passwordError = p, confirmError = m) }
        if (codeErr != null || p != null || m != null) return
        val f = _form.value
        submit {
            c.auth.confirmPasswordReset(f.email, Validation.normalizeCode(f.code), f.password)
            c.authNotice.value = R.string.reset_done
        }
    }

    private val _resent = MutableStateFlow(false)
    val resent: StateFlow<Boolean> = _resent.asStateFlow()

    fun resend() {
        if (_form.value.submitting) return
        val email = _form.value.email
        _form.update { it.copy(submitting = true, error = null) }
        viewModelScope.launch {
            try {
                c.auth.requestPasswordReset(email)
                _resent.value = true
                _form.update { it.copy(submitting = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _form.update { it.copy(submitting = false, error = e) }
            }
        }
    }
}
