using System.ComponentModel;
using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using Nover.Core.Ipc;
using Nover.Core.Localization;
using Nover.Core.Presentation;
using Nover.Core.Services;

namespace Nover.Core.ViewModels;

/// <summary>What the main window shows as a whole.</summary>
public enum AppMode
{
    /// <summary>Connecting to noverd.</summary>
    Starting,

    /// <summary>noverd is not running / unreachable: no data, only the explanation and Retry.</summary>
    ServiceUnavailable,

    SignedOut,
    SignedIn,
}

public enum AppSection
{
    Dashboard,
    Servers,
    Account,
    Settings,
}

/// <summary>Top level of the window: mode, navigation, title-bar status, tray state.</summary>
public sealed partial class ShellViewModel : ObservableObject
{
    private readonly NoverSession _session;
    private readonly ConnectionController _connection;
    private readonly ILocalizer _loc;

    [ObservableProperty] private AppMode _mode = AppMode.Starting;
    [ObservableProperty] private AppSection _section = AppSection.Dashboard;
    [ObservableProperty] private AuthView _authView = AuthView.Login;
    [ObservableProperty] private bool _isDevelopment;
    [ObservableProperty] private string _statusChipText = "";
    [ObservableProperty] private ColorToken _statusChipColor = ColorToken.TextSecondary;
    [ObservableProperty] private string _accountEmail = "";
    [ObservableProperty] private string _accountInitial = "";
    [ObservableProperty] private string _serviceProblemTitle = "";
    [ObservableProperty] private string _serviceProblemDetail = "";
    [ObservableProperty] private bool _isRetrying;
    [ObservableProperty] private string _trayToolTip = "NOVER";
    [ObservableProperty] private string _trayStatusText = "";

    public ShellViewModel(
        NoverSession session,
        ConnectionController connection,
        ILocalizer loc,
        DashboardViewModel dashboard,
        ServersViewModel servers,
        AccountViewModel account,
        SettingsViewModel settings,
        LoginViewModel login,
        RegisterViewModel register,
        PasswordResetViewModel passwordReset)
    {
        _session = session;
        _connection = connection;
        _loc = loc;
        Dashboard = dashboard;
        Servers = servers;
        Account = account;
        Settings = settings;
        Login = login;
        Register = register;
        PasswordReset = passwordReset;

        Login.NavigateRequested += NavigateAuth;
        Register.NavigateRequested += NavigateAuth;
        PasswordReset.NavigateRequested += NavigateAuth;
        PasswordReset.Completed += email =>
        {
            Login.Email = email;
            Login.InfoMessage = _loc.Get(S.Reset_Done);
            AuthView = AuthView.Login;
        };

        _session.PropertyChanged += OnSessionChanged;
        _connection.PropertyChanged += (_, e) =>
        {
            if (e.PropertyName == nameof(ConnectionController.IsBusy))
            {
                Update();
            }
        };
        Update();
    }

    public DashboardViewModel Dashboard { get; }

    public ServersViewModel Servers { get; }

    public AccountViewModel Account { get; }

    public SettingsViewModel Settings { get; }

    public LoginViewModel Login { get; }

    public RegisterViewModel Register { get; }

    public PasswordResetViewModel PasswordReset { get; }

    public bool IsStarting => Mode == AppMode.Starting;

    public bool IsServiceUnavailable => Mode == AppMode.ServiceUnavailable;

    public bool IsSignedOut => Mode == AppMode.SignedOut;

    public bool IsSignedIn => Mode == AppMode.SignedIn;

    public bool IsDashboardSelected => Section == AppSection.Dashboard;

    public bool IsServersSelected => Section == AppSection.Servers;

    public bool IsAccountSelected => Section == AppSection.Account;

    public bool IsSettingsSelected => Section == AppSection.Settings;

    /// <summary>The sign-in forms are shown (signed out, and not looking at Settings).</summary>
    public bool IsAuthVisible => IsSignedOut && Section != AppSection.Settings;

    public bool IsLoginVisible => IsAuthVisible && AuthView == AuthView.Login;

    public bool IsRegisterVisible => IsAuthVisible && AuthView == AuthView.Register;

    public bool IsPasswordResetVisible => IsAuthVisible && AuthView == AuthView.PasswordReset;

    /// <summary>The page area (navigation when signed in, or Settings opened from the sign-in screen).</summary>
    public bool IsWorkspaceVisible => IsSignedIn || IsSignedOutSettings;

    /// <summary>
    /// Settings opened before signing in (language, and the API address in
    /// development mode, which has to be set before an account can be used).
    /// </summary>
    public bool IsSignedOutSettings => IsSignedOut && Section == AppSection.Settings;

    /// <summary>Tray "Connect" item enabled.</summary>
    public bool CanTrayConnect => IsSignedIn && Dashboard.CanConnect;

    /// <summary>Tray "Disconnect" item enabled.</summary>
    public bool CanTrayDisconnect => IsSignedIn && Dashboard.CanDisconnect;

    /// <summary>Raised when the window should be brought to the front (e.g. tray "Open").</summary>
    public event EventHandler? ShowWindowRequested;

    [RelayCommand]
    private void ShowDashboard() => Section = AppSection.Dashboard;

    [RelayCommand]
    private void ShowServers()
    {
        if (IsSignedIn)
        {
            Section = AppSection.Servers;
        }
    }

    [RelayCommand]
    private void ShowAccount()
    {
        if (IsSignedIn)
        {
            Section = AppSection.Account;
        }
    }

    /// <summary>Settings are reachable signed in and from the sign-in screen, not while the service is missing.</summary>
    [RelayCommand]
    private void ShowSettings()
    {
        if (IsSignedIn || IsSignedOut)
        {
            Section = AppSection.Settings;
        }
    }

    /// <summary>Leaves Settings opened from the sign-in screen.</summary>
    [RelayCommand]
    private void BackToSignIn() => Section = AppSection.Dashboard;

    [RelayCommand]
    private void Retry()
    {
        IsRetrying = true;
        _session.Retry();
    }

    [RelayCommand]
    private Task TrayConnectAsync() => CanTrayConnect ? _connection.ConnectAsync() : Task.CompletedTask;

    [RelayCommand]
    private Task TrayDisconnectAsync() => CanTrayDisconnect ? _connection.DisconnectAsync() : Task.CompletedTask;

    [RelayCommand]
    private void Open() => ShowWindowRequested?.Invoke(this, EventArgs.Empty);

    partial void OnModeChanged(AppMode value)
    {
        OnPropertyChanged(nameof(IsStarting));
        OnPropertyChanged(nameof(IsServiceUnavailable));
        OnPropertyChanged(nameof(IsSignedOut));
        OnPropertyChanged(nameof(IsSignedIn));
        // Every change of mode starts on the main screen of that mode.
        Section = AppSection.Dashboard;
        RaiseLayoutChanged();

        if (value == AppMode.SignedOut)
        {
            AuthView = AuthView.Login;
        }
    }

    partial void OnSectionChanged(AppSection value)
    {
        OnPropertyChanged(nameof(IsDashboardSelected));
        OnPropertyChanged(nameof(IsServersSelected));
        OnPropertyChanged(nameof(IsAccountSelected));
        OnPropertyChanged(nameof(IsSettingsSelected));
        RaiseLayoutChanged();

        if (value == AppSection.Account)
        {
            Account.LoadCommand.Execute(null);
        }
        else if (value == AppSection.Servers)
        {
            Servers.Tick();
        }

        if (value == AppSection.Dashboard)
        {
            Dashboard.Activate();
        }
    }

    partial void OnAuthViewChanged(AuthView value) => RaiseLayoutChanged();

    private void RaiseLayoutChanged()
    {
        OnPropertyChanged(nameof(IsAuthVisible));
        OnPropertyChanged(nameof(IsLoginVisible));
        OnPropertyChanged(nameof(IsRegisterVisible));
        OnPropertyChanged(nameof(IsPasswordResetVisible));
        OnPropertyChanged(nameof(IsWorkspaceVisible));
        OnPropertyChanged(nameof(IsSignedOutSettings));
    }

    private void NavigateAuth(AuthView target)
    {
        var email = AuthView switch
        {
            AuthView.Register => Register.Email,
            AuthView.PasswordReset => PasswordReset.Email,
            _ => Login.Email,
        };

        Login.Reset();
        Register.Reset();
        PasswordReset.Reset();

        if (!string.IsNullOrWhiteSpace(email))
        {
            Login.Email = email;
            Register.Email = email;
            PasswordReset.Email = email;
        }

        AuthView = target;
    }

    private void OnSessionChanged(object? sender, PropertyChangedEventArgs e)
    {
        if (e.PropertyName is nameof(NoverSession.ServiceStatus) or nameof(NoverSession.IsLoggedIn) or nameof(NoverSession.State)
            or nameof(NoverSession.Account) or nameof(NoverSession.IsDevelopment) or nameof(NoverSession.LastFailureCode))
        {
            Update();
        }
    }

    private void Update()
    {
        Mode = _session.ServiceStatus switch
        {
            ServiceStatus.Starting => AppMode.Starting,
            ServiceStatus.Unavailable => AppMode.ServiceUnavailable,
            _ => _session.IsLoggedIn ? AppMode.SignedIn : AppMode.SignedOut,
        };

        if (_session.ServiceStatus != ServiceStatus.Starting)
        {
            IsRetrying = false;
        }

        IsDevelopment = _session.IsDevelopment;

        var untrusted = _session.LastFailureCode == ErrorCodes.UntrustedService;
        ServiceProblemTitle = _loc.Get(untrusted ? S.Service_UntrustedTitle : S.Service_NotRunningTitle);
        ServiceProblemDetail = _loc.Get(untrusted ? S.Service_UntrustedDetail : S.Service_NotRunningDetail);

        var presentation = ConnectionPresenter.Present(_session.IsReady ? _session.State : null, _session.IsReady, _connection.IsBusy);
        StatusChipText = Mode switch
        {
            AppMode.ServiceUnavailable => _loc.Get(S.Status_ServiceUnavailable),
            AppMode.Starting => _loc.Get(S.Status_Starting),
            _ => _loc.Get(presentation.LabelKey),
        };
        StatusChipColor = Mode == AppMode.ServiceUnavailable ? ColorToken.Danger : presentation.Color;

        var email = _session.Account?.User.Email ?? "";
        AccountEmail = email;
        AccountInitial = email.Length > 0 ? email[..1].ToUpperInvariant() : "";

        TrayStatusText = StatusChipText;
        TrayToolTip = $"NOVER – {StatusChipText}";
        OnPropertyChanged(nameof(CanTrayConnect));
        OnPropertyChanged(nameof(CanTrayDisconnect));
    }
}
