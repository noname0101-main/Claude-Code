using System.ComponentModel;
using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using Nover.Core.Abstractions;
using Nover.Core.Ipc;
using Nover.Core.Localization;
using Nover.Core.Models;
using Nover.Core.Presentation;
using Nover.Core.Services;
using Nover.Core.Validation;

namespace Nover.Core.ViewModels;

public sealed class LanguageOption
{
    public LanguageOption(string code, string name)
    {
        Code = code;
        Name = name;
    }

    public string Code { get; }

    public string Name { get; }

    public override string ToString() => Name;
}

/// <summary>
/// Settings that really exist: noverd's settings (IPC.md "Settings") and the
/// app's own (start with Windows, start minimised, notifications, language).
/// </summary>
public sealed partial class SettingsViewModel : ObservableObject
{
    private readonly NoverSession _session;
    private readonly ILocalizer _loc;
    private readonly IAppSettingsStore _appSettingsStore;
    private readonly IStartupRegistration _startup;
    private readonly IAppLifecycle _lifecycle;
    private readonly IAppLog _log;
    private readonly string _activeLanguage;
    private AppSettings _appSettings;
    private bool _syncing;
    private bool _apiBaseDirty;

    // noverd settings
    [ObservableProperty] private bool _hasDaemonSettings;
    [ObservableProperty] private bool _autoConnect;
    [ObservableProperty] private bool _killSwitch;
    [ObservableProperty] private bool _allowLan;
    [ObservableProperty] private bool _useNoverDns = true;
    [ObservableProperty] private bool _useCustomDns;
    [ObservableProperty] private string _customDnsText = "";
    [ObservableProperty] private string? _dnsError;
    [ObservableProperty] private bool _isDnsSaved = true;
    [ObservableProperty] private string _apiBaseText = "";
    [ObservableProperty] private string? _apiBaseError;
    [ObservableProperty] private bool _isSaving;
    [ObservableProperty] private string? _errorMessage;

    // App settings
    [ObservableProperty] private bool _startWithWindows;
    [ObservableProperty] private bool _startMinimized;
    [ObservableProperty] private bool _notifications;
    [ObservableProperty] private LanguageOption _selectedLanguage;
    [ObservableProperty] private bool _isRestartRequired;

    // About
    [ObservableProperty] private string _serviceVersion = Formatters.Dash;
    [ObservableProperty] private string _environmentText = Formatters.Dash;
    [ObservableProperty] private bool _isDevelopment;

    public SettingsViewModel(
        NoverSession session,
        ILocalizer loc,
        IAppSettingsStore appSettingsStore,
        IStartupRegistration startup,
        IAppLifecycle lifecycle,
        IAppLog? log = null)
    {
        _session = session;
        _loc = loc;
        _appSettingsStore = appSettingsStore;
        _startup = startup;
        _lifecycle = lifecycle;
        _log = log ?? NullLog.Instance;
        _activeLanguage = loc.Language;

        LanguageOptions = new[]
        {
            new LanguageOption(LanguageCodes.System, loc.Get(S.Settings_LanguageSystem)),
            new LanguageOption(LanguageCodes.English, "English"),
            new LanguageOption(LanguageCodes.Danish, "Dansk"),
        };

        _appSettings = appSettingsStore.Load();
        _syncing = true;
        _startWithWindows = SafeStartupState();
        _startMinimized = _appSettings.StartMinimized;
        _notifications = _appSettings.Notifications;
        _selectedLanguage = LanguageOptions.FirstOrDefault(o => o.Code == _appSettings.Language) ?? LanguageOptions[0];
        _syncing = false;

        AppVersion = lifecycle.AppVersion;
        _session.PropertyChanged += OnSessionChanged;
        SyncFromSession();
    }

    public IReadOnlyList<LanguageOption> LanguageOptions { get; }

    public string AppVersion { get; }

    public bool HasError => !string.IsNullOrEmpty(ErrorMessage);

    /// <summary>The current app settings (read by the notification coordinator and start-up logic).</summary>
    public AppSettings AppSettings => _appSettings.Clone();

    partial void OnErrorMessageChanged(string? value) => OnPropertyChanged(nameof(HasError));

    // ---- noverd settings: each change is sent on its own ----

    partial void OnAutoConnectChanged(bool value)
    {
        if (!_syncing)
        {
            _ = SaveAsync(new SettingsPatch { AutoConnect = value });
        }
    }

    partial void OnKillSwitchChanged(bool value)
    {
        if (!_syncing)
        {
            _ = SaveAsync(new SettingsPatch { KillSwitch = value });
        }
    }

    partial void OnAllowLanChanged(bool value)
    {
        if (!_syncing)
        {
            _ = SaveAsync(new SettingsPatch { AllowLan = value });
        }
    }

    partial void OnUseNoverDnsChanged(bool value)
    {
        if (_syncing)
        {
            return;
        }

        _syncing = true;
        UseCustomDns = !value;
        _syncing = false;
        DnsError = null;
        if (value)
        {
            _ = SaveAsync(new SettingsPatch { Dns = DnsModes.Nover });
        }
        else
        {
            IsDnsSaved = false; // Custom DNS is applied with "Save".
        }
    }

    partial void OnUseCustomDnsChanged(bool value)
    {
        if (_syncing)
        {
            return;
        }

        UseNoverDns = !value;
    }

    partial void OnCustomDnsTextChanged(string value)
    {
        if (!_syncing)
        {
            IsDnsSaved = false;
            DnsError = null;
        }
    }

    [RelayCommand]
    private async Task SaveDnsAsync()
    {
        var (servers, error) = InputValidation.DnsServers(CustomDnsText);
        if (error is not null)
        {
            DnsError = _loc.Get(error);
            return;
        }

        DnsError = null;
        if (await SaveAsync(new SettingsPatch { Dns = DnsModes.Custom, CustomDns = servers.ToList() }))
        {
            IsDnsSaved = true;
            SyncFromSession();
        }
    }

    partial void OnApiBaseTextChanged(string value)
    {
        if (!_syncing)
        {
            _apiBaseDirty = true;
            ApiBaseError = null;
        }
    }

    [RelayCommand]
    private async Task SaveApiBaseAsync()
    {
        if (!IsDevelopment)
        {
            return;
        }

        var error = InputValidation.ApiBase(ApiBaseText);
        if (error is not null)
        {
            ApiBaseError = _loc.Get(error);
            return;
        }

        ApiBaseError = null;
        if (await SaveAsync(new SettingsPatch { ApiBase = ApiBaseText.Trim() }))
        {
            _apiBaseDirty = false;
            SyncFromSession();
        }
    }

    private async Task<bool> SaveAsync(SettingsPatch patch)
    {
        IsSaving = true;
        ErrorMessage = null;
        try
        {
            var updated = await _session.Daemon.UpdateSettingsAsync(patch);
            _session.ApplySettings(updated);
            return true;
        }
        catch (IpcException ex)
        {
            _log.Info($"settings_set failed: {ex.Code}");
            ErrorMessage = ErrorMessages.For(ex, _loc);
            SyncFromSession(); // Show what noverd really has.
            return false;
        }
        finally
        {
            IsSaving = false;
        }
    }

    // ---- app settings ----

    partial void OnStartWithWindowsChanged(bool value)
    {
        if (_syncing)
        {
            return;
        }

        try
        {
            _startup.SetEnabled(value);
        }
        catch (Exception ex)
        {
            _log.Warn("Changing 'start with Windows' failed.", ex);
            ErrorMessage = _loc.Get(S.Settings_StartupFailed);
            _syncing = true;
            StartWithWindows = SafeStartupState();
            _syncing = false;
        }
    }

    partial void OnStartMinimizedChanged(bool value) => SaveApp(s => s.StartMinimized = value);

    partial void OnNotificationsChanged(bool value) => SaveApp(s => s.Notifications = value);

    partial void OnSelectedLanguageChanged(LanguageOption value)
    {
        if (_syncing)
        {
            return;
        }

        if (value is null)
        {
            _syncing = true;
            SelectedLanguage = LanguageOptions.FirstOrDefault(o => o.Code == _appSettings.Language) ?? LanguageOptions[0];
            _syncing = false;
            return;
        }

        SaveApp(s => s.Language = value.Code);
        var wanted = ReswLocalizer.ResolveLanguage(value.Code, System.Globalization.CultureInfo.CurrentUICulture);
        IsRestartRequired = wanted != _activeLanguage;
    }

    [RelayCommand]
    private void Restart()
    {
        if (!_lifecycle.TryRestart())
        {
            ErrorMessage = _loc.Get(S.Settings_RestartFailed);
        }
    }

    private void SaveApp(Action<AppSettings> change)
    {
        if (_syncing)
        {
            return;
        }

        var updated = _appSettings.Clone();
        change(updated);
        try
        {
            _appSettingsStore.Save(updated);
            _appSettings = updated;
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            _log.Warn("Saving app settings failed.", ex);
            ErrorMessage = _loc.Get(S.Settings_SaveFailed);
        }
    }

    private bool SafeStartupState()
    {
        try
        {
            return _startup.IsEnabled;
        }
        catch (Exception ex)
        {
            _log.Warn("Reading 'start with Windows' failed.", ex);
            return false;
        }
    }

    private void OnSessionChanged(object? sender, PropertyChangedEventArgs e)
    {
        if (e.PropertyName is nameof(NoverSession.Settings) or nameof(NoverSession.Hello) or nameof(NoverSession.IsDevelopment)
            or nameof(NoverSession.ServiceStatus))
        {
            SyncFromSession();
        }
    }

    private void SyncFromSession()
    {
        _syncing = true;
        try
        {
            var settings = _session.IsReady ? _session.Settings : null;
            HasDaemonSettings = settings is not null;
            if (settings is not null)
            {
                AutoConnect = settings.AutoConnect;
                KillSwitch = settings.KillSwitch;
                AllowLan = settings.AllowLan;
                // Do not overwrite a DNS list or API address the user is still editing.
                if (IsDnsSaved)
                {
                    var custom = string.Equals(settings.Dns, DnsModes.Custom, StringComparison.Ordinal);
                    UseCustomDns = custom;
                    UseNoverDns = !custom;
                    CustomDnsText = string.Join(", ", settings.CustomDns);
                }

                if (!_apiBaseDirty)
                {
                    ApiBaseText = settings.ApiBase ?? _session.Hello?.ApiBase ?? "";
                }
            }

            var hello = _session.IsReady ? _session.Hello : null;
            ServiceVersion = Formatters.Text(hello?.DaemonVersion);
            IsDevelopment = _session.IsDevelopment;
            EnvironmentText = hello is null
                ? Formatters.Dash
                : _loc.Get(IsDevelopment ? S.Settings_EnvironmentDevelopment : S.Settings_EnvironmentProduction);
        }
        finally
        {
            _syncing = false;
        }
    }
}
