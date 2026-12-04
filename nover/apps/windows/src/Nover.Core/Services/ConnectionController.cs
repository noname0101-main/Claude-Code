using CommunityToolkit.Mvvm.ComponentModel;
using Nover.Core.Abstractions;
using Nover.Core.Ipc;
using Nover.Core.Localization;
using Nover.Core.Models;
using Nover.Core.Presentation;

namespace Nover.Core.Services;

/// <summary>
/// Connect/disconnect requests shared by the dashboard, the server list and the
/// tray menu. It only sends requests; whether the computer is protected is
/// decided solely by the <c>state</c> events noverd sends back.
/// </summary>
public sealed partial class ConnectionController : ObservableObject
{
    private readonly NoverSession _session;
    private readonly ILocalizer _loc;
    private readonly IAppLog _log;
    private bool _selectionInitialized;

    /// <summary>A connect/disconnect request is waiting for noverd's answer.</summary>
    [ObservableProperty] private bool _isBusy;

    /// <summary>Last request error, localised; null when the last request succeeded.</summary>
    [ObservableProperty] private string? _errorMessage;

    /// <summary>Server the user chose; null means "recommended" (noverd picks).</summary>
    [ObservableProperty] private string? _selectedServerId;

    public ConnectionController(NoverSession session, ILocalizer loc, IAppLog? log = null)
    {
        _session = session;
        _loc = loc;
        _log = log ?? NullLog.Instance;
        _session.PropertyChanged += (_, e) =>
        {
            if (e.PropertyName == nameof(NoverSession.Settings))
            {
                InitializeSelection();
            }
            else if (e.PropertyName == nameof(NoverSession.IsLoggedIn))
            {
                if (_session.IsLoggedIn)
                {
                    InitializeSelection();
                }
                else
                {
                    _selectionInitialized = false;
                    SelectedServerId = null;
                    ErrorMessage = null;
                }
            }
        };
        InitializeSelection();
    }

    /// <summary>True right after the user pressed Disconnect in this app, until the next connect.</summary>
    public bool UserRequestedDisconnect { get; private set; }

    public NoverSession Session => _session;

    public ServerView? SelectedServer => _session.FindServer(SelectedServerId);

    /// <summary>Connects to <see cref="SelectedServerId"/> (or the recommended server).</summary>
    public Task ConnectAsync() => ConnectToAsync(SelectedServerId);

    /// <summary>Selects a server (null = recommended) and connects to it.</summary>
    public async Task ConnectToAsync(string? serverId)
    {
        if (IsBusy || !_session.IsLoggedIn)
        {
            return;
        }

        SelectedServerId = string.IsNullOrEmpty(serverId) ? null : serverId;
        UserRequestedDisconnect = false;
        await RunAsync(() => _session.Daemon.ConnectAsync(SelectedServerId), "connect");
    }

    public async Task DisconnectAsync()
    {
        if (IsBusy || !_session.IsReady)
        {
            return;
        }

        UserRequestedDisconnect = true;
        await RunAsync(() => _session.Daemon.DisconnectAsync(), "disconnect");
    }

    /// <summary>
    /// Changes the selected server. While a connection is active or being
    /// established, switches to the new server right away.
    /// </summary>
    public async Task SelectAsync(string? serverId)
    {
        var normalized = string.IsNullOrEmpty(serverId) ? null : serverId;
        var kind = _session.State.Kind;
        var active = kind is ConnectionState.Connected or ConnectionState.Connecting or ConnectionState.Reconnecting;
        var current = _session.State.Server?.Id;
        if (active && !string.Equals(current, normalized, StringComparison.Ordinal))
        {
            await ConnectToAsync(normalized);
        }
        else
        {
            SelectedServerId = normalized;
        }
    }

    public void ClearError() => ErrorMessage = null;

    partial void OnSelectedServerIdChanged(string? value) => OnPropertyChanged(nameof(SelectedServer));

    private async Task RunAsync(Func<Task> request, string what)
    {
        IsBusy = true;
        ErrorMessage = null;
        try
        {
            await request();
        }
        catch (IpcException ex)
        {
            _log.Info($"{what} failed: {ex.Code}");
            ErrorMessage = ErrorMessages.For(ex, _loc);
        }
        catch (Exception ex)
        {
            _log.Error($"{what} failed unexpectedly.", ex);
            ErrorMessage = _loc.Get(S.Error_Generic);
        }
        finally
        {
            IsBusy = false;
        }
    }

    private void InitializeSelection()
    {
        // Start from the server noverd used last time, once per sign-in.
        if (_selectionInitialized || _session.Settings is null || !_session.IsLoggedIn)
        {
            return;
        }

        _selectionInitialized = true;
        SelectedServerId = string.IsNullOrEmpty(_session.Settings.LastServerId) ? null : _session.Settings.LastServerId;
    }
}
