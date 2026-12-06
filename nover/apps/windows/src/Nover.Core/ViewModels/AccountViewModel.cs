using System.Collections.ObjectModel;
using System.ComponentModel;
using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using Nover.Core.Abstractions;
using Nover.Core.Ipc;
using Nover.Core.Localization;
using Nover.Core.Models;
using Nover.Core.Presentation;
using Nover.Core.Services;

namespace Nover.Core.ViewModels;

public sealed partial class DeviceItemViewModel : ObservableObject
{
    private readonly Func<DeviceItemViewModel, Task> _remove;

    [ObservableProperty] private bool _isRemoving;

    public DeviceItemViewModel(Device device, bool isThisDevice, ILocalizer loc, Func<DeviceItemViewModel, Task> remove)
    {
        Device = device;
        IsThisDevice = isThisDevice;
        _remove = remove;
        Name = string.IsNullOrWhiteSpace(device.Name) ? loc.Get(S.Account_UnnamedDevice) : device.Name;
        PlatformText = device.Platform switch
        {
            "windows" => "Windows",
            "android" => "Android",
            "linux" => "Linux",
            "macos" => "macOS",
            "ios" => "iOS",
            _ => loc.Get(S.Account_PlatformOther),
        };
        AddedText = loc.Format(S.Account_DeviceAdded, Formatters.Date(device.CreatedAt, loc.Culture));
        RemoveLabel = loc.Format(S.Account_RemoveDeviceNamed, Name);
    }

    public Device Device { get; }

    public string Id => Device.Id;

    public string Name { get; }

    public string PlatformText { get; }

    public string AddedText { get; }

    public string RemoveLabel { get; }

    public bool IsThisDevice { get; }

    /// <summary>This computer cannot remove itself here (that is what Sign out does).</summary>
    public bool CanRemove => !IsThisDevice && !IsRemoving;

    partial void OnIsRemovingChanged(bool value)
    {
        OnPropertyChanged(nameof(CanRemove));
        RemoveCommand.NotifyCanExecuteChanged();
    }

    [RelayCommand(CanExecute = nameof(CanRemove))]
    private Task RemoveAsync() => _remove(this);
}

/// <summary>Account page: e-mail, subscription, devices (with remove), sign out.</summary>
public sealed partial class AccountViewModel : ObservableObject
{
    private readonly NoverSession _session;
    private readonly ILocalizer _loc;
    private readonly IDialogService _dialogs;
    private readonly IAppLog _log;

    [ObservableProperty] private string _email = Formatters.Dash;
    [ObservableProperty] private bool _isEmailVerified;
    [ObservableProperty] private string _emailStatusText = "";
    [ObservableProperty] private string _subscriptionText = Formatters.Dash;
    [ObservableProperty] private ColorToken _subscriptionColor = ColorToken.TextSecondary;
    [ObservableProperty] private string _planText = Formatters.Dash;
    [ObservableProperty] private string _periodEndCaption = "";
    [ObservableProperty] private string _periodEndText = Formatters.Dash;
    [ObservableProperty] private bool _hasPeriodEnd;
    [ObservableProperty] private string _devicesSummary = Formatters.Dash;
    [ObservableProperty] private string _thisDeviceText = Formatters.Dash;
    [ObservableProperty] private bool _isLoading;
    [ObservableProperty] private bool _devicesLoaded;
    [ObservableProperty] private string? _errorMessage;
    [ObservableProperty] private Uri? _accountPageUri;
    [ObservableProperty] private bool _hasAccountPage;

    public AccountViewModel(NoverSession session, ILocalizer loc, IDialogService dialogs, IAppLog? log = null)
    {
        _session = session;
        _loc = loc;
        _dialogs = dialogs;
        _log = log ?? NullLog.Instance;
        _session.PropertyChanged += OnSessionChanged;
        UpdateAccount();
    }

    public ObservableCollection<DeviceItemViewModel> Devices { get; } = new();

    public bool HasError => !string.IsNullOrEmpty(ErrorMessage);

    partial void OnErrorMessageChanged(string? value) => OnPropertyChanged(nameof(HasError));

    /// <summary>Reloads the account and the device list from the API (through noverd).</summary>
    [RelayCommand]
    private async Task LoadAsync()
    {
        if (!_session.IsLoggedIn)
        {
            return;
        }

        IsLoading = true;
        ErrorMessage = null;
        try
        {
            await _session.RefreshAccountAsync();
            var devices = await _session.Daemon.GetDevicesAsync();
            SetDevices(devices);
        }
        catch (IpcException ex)
        {
            ErrorMessage = ErrorMessages.For(ex, _loc);
        }
        finally
        {
            IsLoading = false;
        }
    }

    [RelayCommand]
    private async Task SignOutAsync()
    {
        var confirmed = await _dialogs.ConfirmAsync(
            _loc.Get(S.Account_SignOutTitle),
            _loc.Get(S.Account_SignOutMessage),
            _loc.Get(S.Account_SignOut),
            _loc.Get(S.Common_Cancel));
        if (!confirmed)
        {
            return;
        }

        ErrorMessage = null;
        try
        {
            await _session.Daemon.LogoutAsync();
            await _session.RefreshStateAsync();
        }
        catch (IpcException ex)
        {
            _log.Info($"logout failed: {ex.Code}");
            ErrorMessage = ErrorMessages.For(ex, _loc);
        }
    }

    private async Task RemoveDeviceAsync(DeviceItemViewModel device)
    {
        var confirmed = await _dialogs.ConfirmAsync(
            _loc.Get(S.Account_RemoveDeviceTitle),
            _loc.Format(S.Account_RemoveDeviceMessage, device.Name),
            _loc.Get(S.Account_RemoveDevice),
            _loc.Get(S.Common_Cancel));
        if (!confirmed)
        {
            return;
        }

        device.IsRemoving = true;
        ErrorMessage = null;
        try
        {
            await _session.Daemon.RemoveDeviceAsync(device.Id);
            Devices.Remove(device);
            try
            {
                await _session.RefreshAccountAsync();
            }
            catch (IpcException)
            {
                // The device is gone; a stale count is corrected on the next refresh.
            }
        }
        catch (IpcException ex)
        {
            _log.Info($"device_remove failed: {ex.Code}");
            ErrorMessage = ErrorMessages.For(ex, _loc);
            device.IsRemoving = false;
        }
    }

    private void OnSessionChanged(object? sender, PropertyChangedEventArgs e)
    {
        if (e.PropertyName is nameof(NoverSession.Account) or nameof(NoverSession.Hello))
        {
            UpdateAccount();
        }
        else if (e.PropertyName is nameof(NoverSession.IsLoggedIn) && !_session.IsLoggedIn)
        {
            Devices.Clear();
            DevicesLoaded = false;
            ErrorMessage = null;
            UpdateAccount();
        }
    }

    private void SetDevices(IReadOnlyList<Device> devices)
    {
        var thisId = _session.Account?.Device?.Id;
        Devices.Clear();
        foreach (var device in devices
                     .OrderByDescending(d => string.Equals(d.Id, thisId, StringComparison.Ordinal))
                     .ThenBy(d => d.CreatedAt ?? DateTimeOffset.MaxValue))
        {
            Devices.Add(new DeviceItemViewModel(device, string.Equals(device.Id, thisId, StringComparison.Ordinal), _loc, RemoveDeviceAsync));
        }

        DevicesLoaded = true;
    }

    /// <summary>
    /// The account page in the browser (the customer panel on the API's
    /// address), where subscriptions are bought, codes redeemed and cards
    /// changed; null without a usable API address.
    /// </summary>
    public static Uri? AccountPageFor(string? apiBase)
    {
        if (string.IsNullOrWhiteSpace(apiBase)
            || !Uri.TryCreate(apiBase.Trim().TrimEnd('/') + "/konto/", UriKind.Absolute, out var uri)
            || uri.Scheme != Uri.UriSchemeHttps
            || !string.IsNullOrEmpty(uri.Query)
            || !string.IsNullOrEmpty(uri.UserInfo))
        {
            return null;
        }
        return uri;
    }

    private void UpdateAccount()
    {
        AccountPageUri = AccountPageFor(_session.Hello?.ApiBase);
        HasAccountPage = AccountPageUri is not null;
        var account = _session.Account;
        if (account is null)
        {
            Email = Formatters.Dash;
            IsEmailVerified = false;
            EmailStatusText = "";
            SubscriptionText = Formatters.Dash;
            SubscriptionColor = ColorToken.TextSecondary;
            PlanText = Formatters.Dash;
            PeriodEndCaption = "";
            PeriodEndText = Formatters.Dash;
            HasPeriodEnd = false;
            DevicesSummary = Formatters.Dash;
            ThisDeviceText = Formatters.Dash;
            return;
        }

        Email = Formatters.Text(account.User.Email);
        IsEmailVerified = account.User.EmailVerified;
        EmailStatusText = _loc.Get(account.User.EmailVerified ? S.Account_EmailVerified : S.Account_EmailNotVerified);

        var subscription = account.Subscription;
        (SubscriptionText, SubscriptionColor) = subscription.Status switch
        {
            SubscriptionStatuses.Active => (_loc.Get(S.Account_SubscriptionActive), ColorToken.Success),
            SubscriptionStatuses.Expired => (_loc.Get(S.Account_SubscriptionExpired), ColorToken.Danger),
            SubscriptionStatuses.Canceled => (_loc.Get(S.Account_SubscriptionCanceled), ColorToken.Warning),
            _ => (_loc.Get(S.Account_SubscriptionNone), ColorToken.TextSecondary),
        };
        PlanText = Formatters.Text(subscription.Plan?.Name);
        HasPeriodEnd = subscription.CurrentPeriodEnd is not null;
        PeriodEndCaption = _loc.Get(subscription.Status switch
        {
            SubscriptionStatuses.Active => S.Account_Renews,
            SubscriptionStatuses.Canceled => S.Account_Ends,
            _ => S.Account_Ended,
        });
        PeriodEndText = Formatters.Date(subscription.CurrentPeriodEnd, _loc.Culture);

        DevicesSummary = account.Limits.MaxDevices > 0
            ? _loc.Format(S.Account_DevicesOfMax, account.Devices, account.Limits.MaxDevices)
            : _loc.Format(S.Account_DevicesCount, account.Devices);
        ThisDeviceText = account.Device is null ? Formatters.Dash : Formatters.Text(account.Device.Name);
    }
}
