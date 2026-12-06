using System.Collections.ObjectModel;
using System.ComponentModel;
using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using Nover.Core.Abstractions;
using Nover.Core.Localization;
using Nover.Core.Models;
using Nover.Core.Presentation;
using Nover.Core.Services;

namespace Nover.Core.ViewModels;

/// <summary>
/// The main screen: connection status, the big Connect/Disconnect button, the
/// server section and the connection details. Everything shown is derived from
/// noverd's state; "Protected" appears only when noverd reports protected=true.
/// </summary>
public sealed partial class DashboardViewModel : ObservableObject, IDisposable
{
    private readonly NoverSession _session;
    private readonly ConnectionController _connection;
    private readonly ILocalizer _loc;
    private readonly IUiDispatcher _dispatcher;
    private readonly TimeProvider _time;
    private readonly ThroughputMeter _meter = new();
    private ITimer? _timer;
    private bool _syncingCountry;
    private ConnectionPresentation _presentation;

    // Status block
    [ObservableProperty] private string _statusText = "";
    [ObservableProperty] private ColorToken _statusColor = ColorToken.TextSecondary;
    [ObservableProperty] private bool _isProtected;
    [ObservableProperty] private bool _isTransitioning;
    [ObservableProperty] private string _statusDetail = "";
    [ObservableProperty] private bool _hasStatusDetail;
    [ObservableProperty] private ColorToken _statusDetailColor = ColorToken.TextSecondary;
    [ObservableProperty] private string _primaryButtonText = "";
    [ObservableProperty] private bool _isPrimaryEnabled;
    [ObservableProperty] private bool _isPrimaryConnect;
    [ObservableProperty] private bool _showDisconnectLink;
    [ObservableProperty] private bool _showDuration;
    [ObservableProperty] private string _durationText = Formatters.Dash;
    [ObservableProperty] private string _serverCaption = "";
    [ObservableProperty] private string _serverTitle = Formatters.Dash;
    [ObservableProperty] private string _serverBadge = "··";

    // Server section
    [ObservableProperty] private bool _hasRecommended;
    [ObservableProperty] private string _recommendedTitle = Formatters.Dash;
    [ObservableProperty] private string _recommendedBadge = "··";
    [ObservableProperty] private string _recommendedLatency = Formatters.Dash;
    [ObservableProperty] private string _recommendedLoad = Formatters.Dash;
    [ObservableProperty] private bool _isRecommendedActive;
    [ObservableProperty] private string _recommendedMarkerText = "";
    [ObservableProperty] private ColorToken _recommendedMarkerColor = ColorToken.TextSecondary;
    [ObservableProperty] private string _locationCaption = "";
    [ObservableProperty] private string _locationTitle = Formatters.Dash;
    [ObservableProperty] private string _locationBadge = "··";
    [ObservableProperty] private string _locationLatency = Formatters.Dash;
    [ObservableProperty] private string _locationLoad = Formatters.Dash;
    [ObservableProperty] private CountryOption? _selectedCountry;
    [ObservableProperty] private bool _hasServers;
    [ObservableProperty] private string _noServersText = "";

    // Connection details
    [ObservableProperty] private string _protectionText = "";
    [ObservableProperty] private ColorToken _protectionColor = ColorToken.TextSecondary;
    [ObservableProperty] private string _killSwitchText = Formatters.Dash;
    [ObservableProperty] private string _splitText = Formatters.Dash;
    [ObservableProperty] private string _exitIpText = Formatters.Dash;
    [ObservableProperty] private string _tunnelIpText = Formatters.Dash;
    [ObservableProperty] private string _receivedText = Formatters.Dash;
    [ObservableProperty] private string _sentText = Formatters.Dash;
    [ObservableProperty] private string _lastHandshakeText = Formatters.Dash;
    [ObservableProperty] private string _endpointText = Formatters.Dash;

    // Live speed of the connection (only while protected)
    [ObservableProperty] private bool _showSpeed;
    [ObservableProperty] private string _speedDownText = Formatters.Dash;
    [ObservableProperty] private string _speedUpText = Formatters.Dash;

    // Errors from requests made on this screen
    [ObservableProperty] private string? _errorMessage;

    public DashboardViewModel(NoverSession session, ConnectionController connection, ILocalizer loc, IUiDispatcher dispatcher, TimeProvider? time = null)
    {
        _session = session;
        _connection = connection;
        _loc = loc;
        _dispatcher = dispatcher;
        _time = time ?? TimeProvider.System;
        _presentation = ConnectionPresenter.Present(null, false, false);
        Map = new WorldMapViewModel(session, connection, loc);

        _session.PropertyChanged += OnSessionChanged;
        _connection.PropertyChanged += OnConnectionChanged;
        Refresh();
        RebuildCountries();
    }

    public ObservableCollection<CountryOption> CountryOptions { get; } = new();

    /// <summary>The server map card.</summary>
    public WorldMapViewModel Map { get; }

    public bool HasError => !string.IsNullOrEmpty(ErrorMessage);

    public PrimaryAction PrimaryAction => _presentation.Action;

    /// <summary>The big button: connects, cancels or disconnects depending on the state.</summary>
    [RelayCommand(CanExecute = nameof(IsPrimaryEnabled))]
    private Task PrimaryAsync() => _presentation.Action switch
    {
        PrimaryAction.Connect => _connection.ConnectAsync(),
        PrimaryAction.Cancel or PrimaryAction.Disconnect => _connection.DisconnectAsync(),
        _ => Task.CompletedTask,
    };

    /// <summary>Connect action (tray menu): only while disconnected or after an error.</summary>
    [RelayCommand(CanExecute = nameof(CanConnect))]
    private Task ConnectAsync() => _connection.ConnectAsync();

    [RelayCommand(CanExecute = nameof(CanDisconnect))]
    private Task DisconnectAsync() => _connection.DisconnectAsync();

    [RelayCommand(CanExecute = nameof(CanConnectRecommended))]
    private Task ConnectRecommendedAsync() => _connection.ConnectToAsync(null);

    public bool CanConnect => _presentation.Action == PrimaryAction.Connect && _presentation.ActionEnabled;

    public bool CanDisconnect =>
        !_connection.IsBusy && _session.IsLoggedIn &&
        _session.State.Kind is ConnectionState.Connected or ConnectionState.Connecting
            or ConnectionState.Reconnecting or ConnectionState.Error;

    public bool CanConnectRecommended =>
        HasRecommended && !_connection.IsBusy && _session.IsLoggedIn && !IsRecommendedActive &&
        _session.State.Kind is not ConnectionState.Disconnecting;

    /// <summary>Starts the one-second timer for the duration and "last handshake" texts.</summary>
    public void Activate()
    {
        _timer ??= _time.CreateTimer(_ => _dispatcher.Post(UpdateClock), null, TimeSpan.FromSeconds(1), TimeSpan.FromSeconds(1));
        UpdateClock();
    }

    public void Deactivate()
    {
        _timer?.Dispose();
        _timer = null;
    }

    public void Dispose() => Deactivate();

    partial void OnErrorMessageChanged(string? value) => OnPropertyChanged(nameof(HasError));

    partial void OnIsPrimaryEnabledChanged(bool value) => PrimaryCommand.NotifyCanExecuteChanged();

    partial void OnSelectedCountryChanged(CountryOption? value)
    {
        // Ignore the null a ComboBox reports while its items are replaced, and our own updates.
        if (_syncingCountry || value is null)
        {
            return;
        }

        string? serverId = null;
        if (value.Code is not null)
        {
            var current = _connection.SelectedServer;
            if (current is not null && string.Equals(current.CountryCode, value.Code, StringComparison.OrdinalIgnoreCase))
            {
                return; // Already a server in that country.
            }

            serverId = ServerRanking.PickForCountry(_session.Servers, value.Code)?.Id;
            if (serverId is null)
            {
                return;
            }
        }

        _ = _connection.SelectAsync(serverId);
    }

    private void OnSessionChanged(object? sender, PropertyChangedEventArgs e)
    {
        switch (e.PropertyName)
        {
            case nameof(NoverSession.Servers):
                RebuildCountries();
                Refresh();
                break;
            case nameof(NoverSession.State):
            case nameof(NoverSession.ServiceStatus):
            case nameof(NoverSession.Settings):
            case nameof(NoverSession.IsLoggedIn):
                Refresh();
                break;
        }
    }

    private void OnConnectionChanged(object? sender, PropertyChangedEventArgs e)
    {
        switch (e.PropertyName)
        {
            case nameof(ConnectionController.IsBusy):
            case nameof(ConnectionController.SelectedServerId):
                Refresh();
                break;
            case nameof(ConnectionController.ErrorMessage):
                ErrorMessage = _connection.ErrorMessage;
                break;
        }
    }

    private void Refresh()
    {
        var state = _session.State;
        var ready = _session.IsReady;
        _presentation = ConnectionPresenter.Present(ready ? state : null, ready, _connection.IsBusy);
        OnPropertyChanged(nameof(PrimaryAction));

        // Status block
        StatusText = _loc.Get(_presentation.LabelKey);
        StatusColor = _presentation.Color;
        IsProtected = _presentation.IsProtected;
        IsTransitioning = _presentation.IsTransitioning || _connection.IsBusy;
        PrimaryButtonText = _loc.Get(_presentation.ActionKey);
        IsPrimaryEnabled = _presentation.ActionEnabled;
        IsPrimaryConnect = _presentation.Action == PrimaryAction.Connect;
        ShowDisconnectLink = _presentation.ShowDisconnectLink && !_connection.IsBusy;
        ShowDuration = _presentation.ShowDuration && state.Since is not null;

        var (detail, detailColor) = BuildDetail(state);
        StatusDetail = detail;
        StatusDetailColor = detailColor;
        HasStatusDetail = detail.Length > 0;

        // Which server the status refers to.
        var active = ready && state.Kind is ConnectionState.Connected or ConnectionState.Connecting
            or ConnectionState.Reconnecting or ConnectionState.Disconnecting;
        var shownServer = active && state.Server is not null ? state.Server : _connection.SelectedServer;
        var recommended = ServerRanking.PickRecommended(_session.Servers);
        if (active && state.Server is not null)
        {
            ServerCaption = _loc.Get(state.Kind == ConnectionState.Connected && state.IsProtected ? S.Dashboard_ConnectedTo : S.Dashboard_ConnectingTo);
            ServerTitle = Formatters.Location(state.Server);
            ServerBadge = Formatters.CountryBadge(state.Server.CountryCode);
        }
        else if (shownServer is not null)
        {
            ServerCaption = _loc.Get(S.Dashboard_SelectedServer);
            ServerTitle = Formatters.Location(shownServer);
            ServerBadge = Formatters.CountryBadge(shownServer.CountryCode);
        }
        else
        {
            ServerCaption = _loc.Get(S.Dashboard_SelectedServer);
            ServerTitle = _loc.Get(S.Dashboard_RecommendedServer);
            ServerBadge = recommended is null ? "··" : Formatters.CountryBadge(recommended.CountryCode);
        }

        // Server section: recommended card
        HasServers = _session.IsLoggedIn && _session.Servers.Count > 0;
        NoServersText = _loc.Get(_session.IsLoggedIn ? S.Servers_EmptyNone : S.Status_ServiceUnavailable);
        HasRecommended = recommended is not null;
        RecommendedTitle = recommended is null ? _loc.Get(S.Servers_NoneOnline) : Formatters.Location(recommended);
        RecommendedBadge = recommended is null ? "··" : Formatters.CountryBadge(recommended.CountryCode);
        RecommendedLatency = Formatters.Latency(recommended?.LatencyMs, _loc);
        RecommendedLoad = Formatters.Load(recommended?.Load, _loc);
        IsRecommendedActive = active && recommended is not null && string.Equals(state.Server?.Id, recommended.Id, StringComparison.Ordinal);
        var marker = IsRecommendedActive ? ConnectionPresenter.MarkerFor(state) : null;
        RecommendedMarkerText = marker is null ? "" : _loc.Get(marker.LabelKey);
        RecommendedMarkerColor = marker?.Color ?? ColorToken.TextSecondary;

        // Server section: current / selected location card
        var locationServer = active && state.Server is not null
            ? _session.FindServer(state.Server.Id) ?? state.Server
            : _connection.SelectedServer ?? recommended;
        LocationCaption = _loc.Get(active ? S.Dashboard_CurrentLocation : S.Dashboard_SelectedLocation);
        LocationTitle = Formatters.Location(locationServer);
        LocationBadge = locationServer is null ? "··" : Formatters.CountryBadge(locationServer.CountryCode);
        LocationLatency = Formatters.Latency(locationServer?.LatencyMs, _loc);
        LocationLoad = Formatters.Load(locationServer?.Load, _loc);
        SyncSelectedCountry();

        // Connection details
        ProtectionText = _loc.Get(_presentation.IsProtected ? S.Status_Protected : S.Status_NotProtected);
        ProtectionColor = _presentation.IsProtected ? ColorToken.Success : ColorToken.TextSecondary;
        KillSwitchText = !ready || _session.Settings is null
            ? Formatters.Dash
            : state.KillSwitchActive
                ? _loc.Get(S.Dashboard_KillSwitchBlocking)
                : _loc.Get(_session.Settings.KillSwitch ? S.Common_On : S.Common_Off);
        SplitText = SplitSummary(ready, active, state);
        var connected = ready && state.Kind == ConnectionState.Connected;
        ExitIpText = connected ? Formatters.Text(state.ExitIp) : Formatters.Dash;
        TunnelIpText = active ? Formatters.Text(state.TunnelIpv4) : Formatters.Dash;
        ReceivedText = active ? Formatters.Bytes(state.RxBytes, _loc.Culture) : Formatters.Dash;
        SentText = active ? Formatters.Bytes(state.TxBytes, _loc.Culture) : Formatters.Dash;
        EndpointText = active ? Formatters.Text(state.Server?.Endpoint) : Formatters.Dash;

        // Live speed: from noverd's byte counters, only while it reports protected.
        _meter.Update(ready ? state : DaemonState.Initial, _time.GetUtcNow());
        ShowSpeed = _presentation.IsProtected;

        UpdateClock();
        PrimaryCommand.NotifyCanExecuteChanged();
        ConnectCommand.NotifyCanExecuteChanged();
        DisconnectCommand.NotifyCanExecuteChanged();
        ConnectRecommendedCommand.NotifyCanExecuteChanged();
        OnPropertyChanged(nameof(CanConnect));
        OnPropertyChanged(nameof(CanDisconnect));
    }

    /// <summary>
    /// Split tunnelling: while a tunnel is up, what noverd reports for it;
    /// otherwise how many programs and folders are chosen for the next one.
    /// </summary>
    private string SplitSummary(bool ready, bool active, DaemonState state)
    {
        if (!ready || _session.Settings is null)
        {
            return Formatters.Dash;
        }

        var (count, one, many) = active
            ? (state.SplitApps, S.Dashboard_SplitActiveOne, S.Dashboard_SplitActiveMany)
            : (_session.Settings.SplitApps.Count, S.Dashboard_SplitChosenOne, S.Dashboard_SplitChosenMany);
        return count switch
        {
            <= 0 => _loc.Get(S.Common_Off),
            1 => _loc.Get(one),
            _ => _loc.Format(many, count),
        };
    }

    private (string Text, ColorToken Color) BuildDetail(DaemonState state)
    {
        if (!_session.IsReady)
        {
            return ("", ColorToken.TextSecondary);
        }

        if (state.Kind == ConnectionState.Error)
        {
            var message = ErrorMessages.For(state.Error, _loc);
            if (state.KillSwitchActive)
            {
                message += " " + _loc.Get(S.Dashboard_KillSwitchHoldsTraffic);
            }

            return (message, ColorToken.Danger);
        }

        if (state.KillSwitchActive && !state.IsProtected)
        {
            return (_loc.Get(S.Dashboard_KillSwitchHoldsTraffic), ColorToken.Warning);
        }

        if (state.Kind == ConnectionState.Connected && !state.IsProtected)
        {
            return (_loc.Get(S.Dashboard_VerifyingDetail), ColorToken.TextSecondary);
        }

        return ("", ColorToken.TextSecondary);
    }

    private void UpdateClock()
    {
        var state = _session.State;
        var now = _time.GetUtcNow();
        DurationText = ShowDuration ? Formatters.Duration(state.Since, now) : Formatters.Dash;
        var active = _session.IsReady && state.Kind is ConnectionState.Connected or ConnectionState.Reconnecting;
        LastHandshakeText = active ? Formatters.Ago(state.LastHandshake, now, _loc) : Formatters.Dash;

        var speed = ShowSpeed ? _meter.Current(now) : null;
        SpeedDownText = Formatters.BitRate(speed?.DownBitsPerSecond, _loc.Culture);
        SpeedUpText = Formatters.BitRate(speed?.UpBitsPerSecond, _loc.Culture);
    }

    private void RebuildCountries()
    {
        _syncingCountry = true;
        try
        {
            var countries = _session.Servers
                .Where(s => !string.IsNullOrWhiteSpace(s.CountryCode))
                .GroupBy(s => s.CountryCode.ToUpperInvariant())
                .Select(g => new CountryOption(g.Key, string.IsNullOrWhiteSpace(g.First().Country) ? g.Key : g.First().Country))
                .OrderBy(c => c.Name, StringComparer.CurrentCultureIgnoreCase)
                .ToList();

            var unchanged = CountryOptions.Count == countries.Count + 1 &&
                            CountryOptions.Skip(1).Select(c => c.Code).SequenceEqual(countries.Select(c => c.Code));
            if (!unchanged)
            {
                CountryOptions.Clear();
                CountryOptions.Add(new CountryOption(null, _loc.Get(S.Dashboard_RecommendedServer)));
                foreach (var country in countries)
                {
                    CountryOptions.Add(country);
                }
            }

            SyncSelectedCountryCore();
        }
        finally
        {
            _syncingCountry = false;
        }
    }

    private void SyncSelectedCountry()
    {
        _syncingCountry = true;
        try
        {
            SyncSelectedCountryCore();
        }
        finally
        {
            _syncingCountry = false;
        }
    }

    private void SyncSelectedCountryCore()
    {
        if (CountryOptions.Count == 0)
        {
            SelectedCountry = null;
            return;
        }

        var state = _session.State;
        var active = state.Kind is ConnectionState.Connected or ConnectionState.Connecting or ConnectionState.Reconnecting;
        var server = active && state.Server is not null ? state.Server : _connection.SelectedServer;
        var code = server?.CountryCode;
        SelectedCountry = code is null
            ? CountryOptions[0]
            : CountryOptions.FirstOrDefault(c => string.Equals(c.Code, code, StringComparison.OrdinalIgnoreCase)) ?? CountryOptions[0];
    }
}
