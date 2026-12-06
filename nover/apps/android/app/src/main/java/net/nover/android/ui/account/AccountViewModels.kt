package net.nover.android.ui.account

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
import net.nover.android.core.api.Account
import net.nover.android.core.api.Device
import net.nover.android.core.api.SessionInfo
import net.nover.android.core.text.Validation

/** Data loaded from the API, plus the state of the last action. */
data class Loadable<T>(
    val data: T? = null,
    val loading: Boolean = false,
    val error: Throwable? = null,
    val busy: Boolean = false,
    val actionError: Throwable? = null,
)

abstract class LoadingViewModel<T> : ViewModel() {
    protected val _state = MutableStateFlow(Loadable<T>())
    val state: StateFlow<Loadable<T>> = _state.asStateFlow()

    protected abstract suspend fun fetch(): T

    fun load() {
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            try {
                val data = fetch()
                _state.update { it.copy(data = data, loading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = e) }
            }
        }
    }

    /** Runs an API action; reloads afterwards when [reload]. */
    protected fun act(reload: Boolean = true, action: suspend () -> Unit) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, actionError = null) }
        viewModelScope.launch {
            try {
                action()
                _state.update { it.copy(busy = false) }
                if (reload) load()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(busy = false, actionError = e) }
            }
        }
    }

    fun dismissError() = _state.update { it.copy(actionError = null) }
}

class AccountViewModel(private val c: AppContainer) : LoadingViewModel<Account>() {
    init {
        load()
    }

    override suspend fun fetch(): Account = c.account.account()

    fun signOut() = act(reload = false) { c.auth.signOut() }
}

class DevicesViewModel(private val c: AppContainer) : LoadingViewModel<List<Device>>() {
    val thisDeviceId: String? get() = c.session.device?.id

    init {
        load()
    }

    override suspend fun fetch(): List<Device> = c.account.devices()

    fun remove(device: Device) = act {
        val wasThis = device.id == c.session.device?.id
        if (wasThis) c.vpn.disconnect()
        c.account.removeDevice(device.id)
    }
}

class SessionsViewModel(private val c: AppContainer) : LoadingViewModel<List<SessionInfo>>() {
    init {
        load()
    }

    override suspend fun fetch(): List<SessionInfo> = c.account.sessions()

    fun revoke(session: SessionInfo) = act(reload = !session.current) { c.account.revokeSession(session) }
}

data class PasswordForm(
    val current: String = "",
    val new: String = "",
    val confirm: String = "",
    val currentError: Int? = null,
    val newError: Int? = null,
    val confirmError: Int? = null,
    val busy: Boolean = false,
    val error: Throwable? = null,
    val done: Boolean = false,
)

class ChangePasswordViewModel(private val c: AppContainer) : ViewModel() {
    private val _form = MutableStateFlow(PasswordForm())
    val form: StateFlow<PasswordForm> = _form.asStateFlow()

    fun onCurrent(v: String) = _form.update { it.copy(current = v, currentError = null, error = null, done = false) }
    fun onNew(v: String) = _form.update { it.copy(new = v, newError = null, error = null, done = false) }
    fun onConfirm(v: String) = _form.update { it.copy(confirm = v, confirmError = null, error = null, done = false) }

    fun submit() {
        val f = _form.value
        val currentErr = if (f.current.isEmpty()) R.string.field_password_required else null
        val newErr = when (Validation.checkPassword(f.new)) {
            null -> null
            Validation.PasswordProblem.EMPTY -> R.string.field_password_required
            Validation.PasswordProblem.TOO_SHORT -> R.string.field_password_too_short
            Validation.PasswordProblem.TOO_LONG -> R.string.field_password_too_long
        }
        val confirmErr = if (newErr == null && f.new != f.confirm) R.string.field_password_mismatch else null
        _form.update { it.copy(currentError = currentErr, newError = newErr, confirmError = confirmErr) }
        if (currentErr != null || newErr != null || confirmErr != null || f.busy) return
        _form.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                c.account.changePassword(f.current, f.new)
                _form.value = PasswordForm(done = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _form.update { it.copy(busy = false, error = e) }
            }
        }
    }
}

class DeleteAccountViewModel(private val c: AppContainer) : ViewModel() {
    private val _password = MutableStateFlow("")
    val password: StateFlow<String> = _password.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    private val _error = MutableStateFlow<Throwable?>(null)
    val error: StateFlow<Throwable?> = _error.asStateFlow()

    fun onPassword(v: String) {
        _password.value = v
        _error.value = null
    }

    fun delete() {
        if (_busy.value || _password.value.isEmpty()) return
        _busy.value = true
        _error.value = null
        viewModelScope.launch {
            try {
                c.vpn.disconnect()
                c.account.deleteAccount(_password.value)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _error.value = e
                _busy.value = false
            }
        }
    }
}

data class VerifyForm(
    val code: String = "",
    val codeError: Int? = null,
    val sent: Boolean = false,
    val busy: Boolean = false,
    val error: Throwable? = null,
    val done: Boolean = false,
)

class VerifyEmailViewModel(private val c: AppContainer) : ViewModel() {
    private val _form = MutableStateFlow(VerifyForm())
    val form: StateFlow<VerifyForm> = _form.asStateFlow()

    fun onCode(v: String) = _form.update { it.copy(code = v.take(Validation.CODE_LENGTH + 4), codeError = null, error = null) }

    fun send() = perform {
        c.account.requestEmailVerification()
        _form.update { it.copy(sent = true) }
    }

    fun confirm() {
        val err = when (Validation.checkCode(_form.value.code)) {
            null -> null
            Validation.CodeProblem.EMPTY -> R.string.field_code_required
            else -> R.string.field_code_invalid
        }
        _form.update { it.copy(codeError = err) }
        if (err != null) return
        val code = Validation.normalizeCode(_form.value.code)
        perform {
            c.account.confirmEmailVerification(code)
            _form.update { it.copy(done = true) }
        }
    }

    private fun perform(action: suspend () -> Unit) {
        if (_form.value.busy) return
        _form.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            try {
                action()
                _form.update { it.copy(busy = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _form.update { it.copy(busy = false, error = e) }
            }
        }
    }
}
