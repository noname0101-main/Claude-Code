using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using Nover.Core.Abstractions;
using Nover.Core.Ipc;
using Nover.Core.Localization;
using Nover.Core.Presentation;
using Nover.Core.Services;
using Nover.Core.Validation;

namespace Nover.Core.ViewModels;

public enum AuthView
{
    Login,
    Register,
    PasswordReset,
}

/// <summary>Shared plumbing for the sign-in, registration and reset forms.</summary>
public abstract partial class AuthFormViewModel : ObservableObject
{
    protected AuthFormViewModel(NoverSession session, ILocalizer loc, IAppLog? log)
    {
        Session = session;
        Loc = loc;
        Log = log ?? NullLog.Instance;
    }

    /// <summary>Asks the shell to show another auth form.</summary>
    public event Action<AuthView>? NavigateRequested;

    protected NoverSession Session { get; }

    protected ILocalizer Loc { get; }

    protected IAppLog Log { get; }

    [ObservableProperty] private string _email = "";
    [ObservableProperty] private string? _emailError;
    [ObservableProperty] private bool _isBusy;
    [ObservableProperty] private string? _errorMessage;
    [ObservableProperty] private string? _infoMessage;

    /// <summary>Validation messages appear only after the first submit attempt (or once a field was left).</summary>
    [ObservableProperty] private bool _showValidation;

    public bool HasError => !string.IsNullOrEmpty(ErrorMessage);

    public bool HasInfo => !string.IsNullOrEmpty(InfoMessage);

    public bool HasEmailError => ShowValidation && !string.IsNullOrEmpty(EmailError);

    partial void OnErrorMessageChanged(string? value) => OnPropertyChanged(nameof(HasError));

    partial void OnInfoMessageChanged(string? value) => OnPropertyChanged(nameof(HasInfo));

    partial void OnEmailErrorChanged(string? value) => OnPropertyChanged(nameof(HasEmailError));

    partial void OnShowValidationChanged(bool value)
    {
        OnPropertyChanged(nameof(HasEmailError));
        OnValidationVisibilityChanged();
    }

    partial void OnEmailChanged(string value) => Validate();

    partial void OnIsBusyChanged(bool value) => OnBusyChanged();

    [RelayCommand]
    private void ShowLogin() => NavigateRequested?.Invoke(AuthView.Login);

    [RelayCommand]
    private void ShowRegister() => NavigateRequested?.Invoke(AuthView.Register);

    [RelayCommand]
    private void ShowPasswordReset() => NavigateRequested?.Invoke(AuthView.PasswordReset);

    /// <summary>Clears passwords, codes and messages (called when the form is left).</summary>
    public virtual void Reset()
    {
        ErrorMessage = null;
        InfoMessage = null;
        ShowValidation = false;
    }

    protected string NormalizedEmail => Email.Trim();

    protected string? Text(string? key) => key is null ? null : Loc.Get(key);

    protected abstract void Validate();

    protected virtual void OnValidationVisibilityChanged()
    {
    }

    protected virtual void OnBusyChanged()
    {
    }

    protected async Task<bool> RunAsync(Func<Task> request, string method)
    {
        IsBusy = true;
        ErrorMessage = null;
        InfoMessage = null;
        try
        {
            await request();
            return true;
        }
        catch (IpcException ex)
        {
            Log.Info($"{method} failed: {ex.Code}");
            ErrorMessage = ErrorMessages.For(ex, Loc);
            return false;
        }
        finally
        {
            IsBusy = false;
        }
    }
}

/// <summary>Sign in. noverd also registers this computer as a device when needed.</summary>
public sealed partial class LoginViewModel : AuthFormViewModel
{
    [ObservableProperty] private string _password = "";
    [ObservableProperty] private string? _passwordError;

    public LoginViewModel(NoverSession session, ILocalizer loc, IAppLog? log = null)
        : base(session, loc, log)
    {
        Validate();
    }

    public bool HasPasswordError => ShowValidation && !string.IsNullOrEmpty(PasswordError);

    public bool CanSubmit => !IsBusy;

    partial void OnPasswordChanged(string value) => Validate();

    partial void OnPasswordErrorChanged(string? value) => OnPropertyChanged(nameof(HasPasswordError));

    protected override void OnValidationVisibilityChanged() => OnPropertyChanged(nameof(HasPasswordError));

    protected override void OnBusyChanged()
    {
        OnPropertyChanged(nameof(CanSubmit));
        SubmitCommand.NotifyCanExecuteChanged();
    }

    protected override void Validate()
    {
        EmailError = Text(InputValidation.Email(Email));
        PasswordError = Text(InputValidation.Password(Password));
    }

    public bool IsValid => EmailError is null && PasswordError is null;

    [RelayCommand(CanExecute = nameof(CanSubmit))]
    private async Task SubmitAsync()
    {
        Validate();
        ShowValidation = true;
        if (!IsValid)
        {
            return;
        }

        var ok = await RunAsync(() => Session.Daemon.LoginAsync(NormalizedEmail, Password), "login");
        if (ok)
        {
            Password = "";
            ShowValidation = false;
            try
            {
                await Session.RefreshStateAsync();
            }
            catch (IpcException)
            {
                // The state event from noverd will follow.
            }
        }
    }

    public override void Reset()
    {
        base.Reset();
        Password = "";
    }
}

/// <summary>Create an account (password 10–128 characters).</summary>
public sealed partial class RegisterViewModel : AuthFormViewModel
{
    [ObservableProperty] private string _password = "";
    [ObservableProperty] private string _confirmPassword = "";
    [ObservableProperty] private string? _passwordError;
    [ObservableProperty] private string? _confirmError;

    public RegisterViewModel(NoverSession session, ILocalizer loc, IAppLog? log = null)
        : base(session, loc, log)
    {
        Validate();
    }

    public bool HasPasswordError => ShowValidation && !string.IsNullOrEmpty(PasswordError);

    public bool HasConfirmError => ShowValidation && !string.IsNullOrEmpty(ConfirmError);

    public bool CanSubmit => !IsBusy;

    public bool IsValid => EmailError is null && PasswordError is null && ConfirmError is null;

    public string PasswordHint => Loc.Format(S.Validation_PasswordHint, InputValidation.PasswordMinLength, InputValidation.PasswordMaxLength);

    partial void OnPasswordChanged(string value) => Validate();

    partial void OnConfirmPasswordChanged(string value) => Validate();

    partial void OnPasswordErrorChanged(string? value) => OnPropertyChanged(nameof(HasPasswordError));

    partial void OnConfirmErrorChanged(string? value) => OnPropertyChanged(nameof(HasConfirmError));

    protected override void OnValidationVisibilityChanged()
    {
        OnPropertyChanged(nameof(HasPasswordError));
        OnPropertyChanged(nameof(HasConfirmError));
    }

    protected override void OnBusyChanged()
    {
        OnPropertyChanged(nameof(CanSubmit));
        SubmitCommand.NotifyCanExecuteChanged();
    }

    protected override void Validate()
    {
        EmailError = Text(InputValidation.Email(Email));
        PasswordError = Text(InputValidation.Password(Password));
        ConfirmError = Text(InputValidation.PasswordConfirmation(Password, ConfirmPassword));
    }

    [RelayCommand(CanExecute = nameof(CanSubmit))]
    private async Task SubmitAsync()
    {
        Validate();
        ShowValidation = true;
        if (!IsValid)
        {
            return;
        }

        var ok = await RunAsync(() => Session.Daemon.RegisterAsync(NormalizedEmail, Password), "register");
        if (ok)
        {
            Password = "";
            ConfirmPassword = "";
            ShowValidation = false;
            try
            {
                await Session.RefreshStateAsync();
            }
            catch (IpcException)
            {
            }
        }
    }

    public override void Reset()
    {
        base.Reset();
        Password = "";
        ConfirmPassword = "";
    }
}

/// <summary>
/// Password reset in two steps: request a code by e-mail, then enter the code
/// and a new password. The request step always succeeds (no account enumeration).
/// </summary>
public sealed partial class PasswordResetViewModel : AuthFormViewModel
{
    [ObservableProperty] private bool _isCodeStep;
    [ObservableProperty] private string _code = "";
    [ObservableProperty] private string _newPassword = "";
    [ObservableProperty] private string _confirmPassword = "";
    [ObservableProperty] private string? _codeError;
    [ObservableProperty] private string? _passwordError;
    [ObservableProperty] private string? _confirmError;

    public PasswordResetViewModel(NoverSession session, ILocalizer loc, IAppLog? log = null)
        : base(session, loc, log)
    {
        Validate();
    }

    /// <summary>Raised after the password was changed; the shell shows sign-in with this e-mail.</summary>
    public event Action<string>? Completed;

    public bool IsEmailStep => !IsCodeStep;

    public bool HasCodeError => ShowValidation && IsCodeStep && !string.IsNullOrEmpty(CodeError);

    public bool HasPasswordError => ShowValidation && IsCodeStep && !string.IsNullOrEmpty(PasswordError);

    public bool HasConfirmError => ShowValidation && IsCodeStep && !string.IsNullOrEmpty(ConfirmError);

    public bool CanSubmit => !IsBusy;

    public string PasswordHint => Loc.Format(S.Validation_PasswordHint, InputValidation.PasswordMinLength, InputValidation.PasswordMaxLength);

    public bool IsValid => IsCodeStep
        ? EmailError is null && CodeError is null && PasswordError is null && ConfirmError is null
        : EmailError is null;

    partial void OnIsCodeStepChanged(bool value)
    {
        OnPropertyChanged(nameof(IsEmailStep));
        OnValidationVisibilityChanged();
    }

    partial void OnCodeChanged(string value) => Validate();

    partial void OnNewPasswordChanged(string value) => Validate();

    partial void OnConfirmPasswordChanged(string value) => Validate();

    partial void OnCodeErrorChanged(string? value) => OnPropertyChanged(nameof(HasCodeError));

    partial void OnPasswordErrorChanged(string? value) => OnPropertyChanged(nameof(HasPasswordError));

    partial void OnConfirmErrorChanged(string? value) => OnPropertyChanged(nameof(HasConfirmError));

    protected override void OnValidationVisibilityChanged()
    {
        OnPropertyChanged(nameof(HasCodeError));
        OnPropertyChanged(nameof(HasPasswordError));
        OnPropertyChanged(nameof(HasConfirmError));
    }

    protected override void OnBusyChanged()
    {
        OnPropertyChanged(nameof(CanSubmit));
        SubmitCommand.NotifyCanExecuteChanged();
        ResendCodeCommand.NotifyCanExecuteChanged();
    }

    protected override void Validate()
    {
        EmailError = Text(InputValidation.Email(Email));
        CodeError = Text(InputValidation.ResetCode(Code));
        PasswordError = Text(InputValidation.Password(NewPassword));
        ConfirmError = Text(InputValidation.PasswordConfirmation(NewPassword, ConfirmPassword));
    }

    [RelayCommand(CanExecute = nameof(CanSubmit))]
    private async Task SubmitAsync()
    {
        Validate();
        ShowValidation = true;
        if (!IsValid)
        {
            return;
        }

        if (!IsCodeStep)
        {
            if (await RunAsync(() => Session.Daemon.RequestPasswordResetAsync(NormalizedEmail), "password_reset_request"))
            {
                IsCodeStep = true;
                ShowValidation = false;
                InfoMessage = Loc.Format(S.Reset_CodeSent, NormalizedEmail);
            }

            return;
        }

        var email = NormalizedEmail;
        if (await RunAsync(() => Session.Daemon.ConfirmPasswordResetAsync(email, InputValidation.NormalizeCode(Code), NewPassword), "password_reset_confirm"))
        {
            Reset();
            Completed?.Invoke(email);
        }
    }

    [RelayCommand(CanExecute = nameof(CanSubmit))]
    private async Task ResendCodeAsync()
    {
        if (InputValidation.Email(Email) is not null)
        {
            return;
        }

        if (await RunAsync(() => Session.Daemon.RequestPasswordResetAsync(NormalizedEmail), "password_reset_request"))
        {
            InfoMessage = Loc.Format(S.Reset_CodeSent, NormalizedEmail);
        }
    }

    [RelayCommand]
    private void ChangeEmail()
    {
        IsCodeStep = false;
        Code = "";
        NewPassword = "";
        ConfirmPassword = "";
        ShowValidation = false;
        ErrorMessage = null;
        InfoMessage = null;
    }

    public override void Reset()
    {
        base.Reset();
        IsCodeStep = false;
        Code = "";
        NewPassword = "";
        ConfirmPassword = "";
    }
}
