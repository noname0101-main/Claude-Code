using CommunityToolkit.Mvvm.ComponentModel;
using Nover.Core.Abstractions;
using Nover.Core.Ipc;
using Nover.Core.Models;

namespace Nover.Core.Services;

/// <summary>Where the app stands with respect to noverd.</summary>
public enum ServiceStatus
{
    /// <summary>Connecting to noverd or loading the first snapshot.</summary>
    Starting,

    /// <summary>Connected, snapshot loaded; the UI may show noverd's data.</summary>
    Ready,

    /// <summary>noverd cannot be reached. The UI shows "NOVER service is not running" and no data.</summary>
    Unavailable,
}

public sealed class StateTransitionEventArgs : EventArgs
{
    public StateTransitionEventArgs(DaemonState previous, DaemonState current)
    {
        Previous = previous;
        Current = current;
    }

    public DaemonState Previous { get; }

    public DaemonState Current { get; }
}

/// <summary>
/// Single source of truth for everything the UI shows. It only ever holds what
/// noverd reported: when the service is unreachable the data is cleared, never
/// kept or invented. All properties change on the UI thread.
/// </summary>
public sealed partial class NoverSession : ObservableObject
{
    private readonly NoverDaemonClient _daemon;
    private readonly IUiDispatcher _dispatcher;
    private readonly IAppLog _log;
    private long _stateVersion;
    private long _settingsVersion;
    private long _serversVersion;
    private long _accountVersion;
    private int _snapshotGeneration;

    [ObservableProperty] private ServiceStatus _serviceStatus = ServiceStatus.Starting;
    [ObservableProperty] private HelloResult? _hello;
    [ObservableProperty] private DaemonState _state = DaemonState.Initial;
    [ObservableProperty] private IReadOnlyList<ServerView> _servers = Array.Empty<ServerView>();
    [ObservableProperty] private DateTimeOffset? _serversUpdatedAt;
    [ObservableProperty] private Account? _account;
    [ObservableProperty] private DaemonSettings? _settings;
    [ObservableProperty] private string? _lastFailureCode;

    public NoverSession(NoverDaemonClient daemon, IUiDispatcher dispatcher, IAppLog? log = null)
    {
        _daemon = daemon;
        _dispatcher = dispatcher;
        _log = log ?? NullLog.Instance;

        _daemon.StatusChanged += OnLinkStatusChanged;
        _daemon.StateReceived += (_, s) => { Interlocked.Increment(ref _stateVersion); _dispatcher.Post(() => ApplyState(s)); };
        _daemon.SettingsReceived += (_, s) => { Interlocked.Increment(ref _settingsVersion); _dispatcher.Post(() => Settings = s); };
        _daemon.ServersReceived += (_, l) => { Interlocked.Increment(ref _serversVersion); _dispatcher.Post(() => ApplyServers(l)); };
        _daemon.AccountReceived += (_, a) => { Interlocked.Increment(ref _accountVersion); _dispatcher.Post(() => Account = a); };
    }

    public NoverDaemonClient Daemon => _daemon;

    /// <summary>Raised on the UI thread after <see cref="State"/> changed.</summary>
    public event EventHandler<StateTransitionEventArgs>? StateTransition;

    public bool IsReady => ServiceStatus == ServiceStatus.Ready;

    public bool IsLoggedIn { get; private set; }

    /// <summary>noverd runs against a development API (hello or state says "development").</summary>
    public bool IsDevelopment { get; private set; }

    public ServerView? FindServer(string? id) =>
        string.IsNullOrEmpty(id) ? null : Servers.FirstOrDefault(s => string.Equals(s.Id, id, StringComparison.Ordinal));

    /// <summary>Starts the connection to noverd (idempotent).</summary>
    public void Start() => _daemon.Start();

    public void Retry() => _daemon.RetryNow();

    /// <summary>Reloads servers from noverd (refresh=true asks noverd to fetch them from the API).</summary>
    public async Task RefreshServersAsync(bool refresh, CancellationToken ct = default)
    {
        var version = Interlocked.Read(ref _serversVersion);
        var list = await _daemon.GetServersAsync(refresh, ct);
        if (refresh || Interlocked.Read(ref _serversVersion) == version)
        {
            Post(() => ApplyServers(list));
        }
    }

    public async Task RefreshAccountAsync(CancellationToken ct = default)
    {
        var account = await _daemon.GetAccountAsync(ct);
        Post(() => Account = account);
    }

    public async Task RefreshStateAsync(CancellationToken ct = default)
    {
        var version = Interlocked.Read(ref _stateVersion);
        var state = await _daemon.GetStatusAsync(ct);
        if (Interlocked.Read(ref _stateVersion) == version)
        {
            Post(() => ApplyState(state));
        }
    }

    /// <summary>Applies a settings object returned by <c>settings_set</c>.</summary>
    public void ApplySettings(DaemonSettings settings) => Post(() => Settings = settings);

    /// <summary>Updates one server locally (optimistic favourite toggle).</summary>
    public void ReplaceServer(ServerView server)
    {
        Post(() =>
        {
            var list = Servers.Select(s => string.Equals(s.Id, server.Id, StringComparison.Ordinal) ? server : s).ToList();
            Servers = list;
        });
    }

    partial void OnServiceStatusChanged(ServiceStatus value)
    {
        OnPropertyChanged(nameof(IsReady));
        UpdateDerived();
    }

    partial void OnHelloChanged(HelloResult? value) => UpdateDerived();

    partial void OnStateChanged(DaemonState value) => UpdateDerived();

    /// <summary>Raises IsLoggedIn/IsDevelopment only when their value really changes.</summary>
    private void UpdateDerived()
    {
        var loggedIn = IsReady && State.LoggedIn;
        var development = IsReady && (Hello?.IsDevelopment == true || Environments.IsDevelopment(State.Environment));
        if (loggedIn != IsLoggedIn)
        {
            IsLoggedIn = loggedIn;
            OnPropertyChanged(nameof(IsLoggedIn));
        }

        if (development != IsDevelopment)
        {
            IsDevelopment = development;
            OnPropertyChanged(nameof(IsDevelopment));
        }
    }

    private void Post(Action action)
    {
        if (_dispatcher.HasThreadAccess)
        {
            action();
        }
        else
        {
            _dispatcher.Post(action);
        }
    }

    private void OnLinkStatusChanged(object? sender, DaemonLinkStatus status)
    {
        switch (status)
        {
            case DaemonLinkStatus.Connected:
                var generation = Interlocked.Increment(ref _snapshotGeneration);
                _ = LoadSnapshotAsync(generation);
                break;

            case DaemonLinkStatus.Unavailable:
                Interlocked.Increment(ref _snapshotGeneration);
                var code = _daemon.LastFailureCode;
                _dispatcher.Post(() =>
                {
                    LastFailureCode = code;
                    ServiceStatus = ServiceStatus.Unavailable;
                    ClearData();
                });
                break;

            case DaemonLinkStatus.Connecting:
                _dispatcher.Post(() =>
                {
                    if (ServiceStatus != ServiceStatus.Ready)
                    {
                        ServiceStatus = ServiceStatus.Starting;
                    }
                });
                break;
        }
    }

    private async Task LoadSnapshotAsync(int generation)
    {
        try
        {
            var stateVersion = Interlocked.Read(ref _stateVersion);
            var settingsVersion = Interlocked.Read(ref _settingsVersion);
            var hello = _daemon.Hello;
            var state = await _daemon.GetStatusAsync().ConfigureAwait(false);
            var settings = await _daemon.GetSettingsAsync().ConfigureAwait(false);

            ServerList? servers = null;
            Account? account = null;
            var serversVersion = Interlocked.Read(ref _serversVersion);
            var accountVersion = Interlocked.Read(ref _accountVersion);
            if (state.LoggedIn)
            {
                servers = await TryAsync(() => _daemon.GetServersAsync(false)).ConfigureAwait(false);
                account = await TryAsync(() => _daemon.GetAccountAsync()).ConfigureAwait(false);
            }

            _dispatcher.Post(() =>
            {
                if (generation != Volatile.Read(ref _snapshotGeneration))
                {
                    return;
                }

                Hello = hello;
                // A state/settings event that arrived while the request was in flight is newer: keep it.
                if (Interlocked.Read(ref _stateVersion) == stateVersion)
                {
                    ApplyState(state);
                }

                if (Interlocked.Read(ref _settingsVersion) == settingsVersion)
                {
                    Settings = settings;
                }

                if (servers is not null && Interlocked.Read(ref _serversVersion) == serversVersion)
                {
                    ApplyServers(servers);
                }

                if (account is not null && Interlocked.Read(ref _accountVersion) == accountVersion)
                {
                    Account = account;
                }

                LastFailureCode = null;
                ServiceStatus = ServiceStatus.Ready;
            });
        }
        catch (Exception ex)
        {
            // The connection broke while loading; the daemon client reports Unavailable and retries.
            _log.Warn("Loading the initial state from the NOVER service failed.", ex is IpcException ? null : ex);
        }
    }

    private async Task<T?> TryAsync<T>(Func<Task<T>> call) where T : class
    {
        try
        {
            return await call().ConfigureAwait(false);
        }
        catch (IpcException ex) when (ex.Code != ErrorCodes.ServiceUnavailable)
        {
            // e.g. the API is unreachable: noverd answers "unavailable". The rest of the UI still works.
            return null;
        }
    }

    private void ApplyState(DaemonState state)
    {
        var previous = State;
        var wasLoggedIn = previous.LoggedIn;
        State = state;

        if (wasLoggedIn && !state.LoggedIn)
        {
            Account = null;
            Servers = Array.Empty<ServerView>();
            ServersUpdatedAt = null;
        }
        else if (!wasLoggedIn && state.LoggedIn && ServiceStatus == ServiceStatus.Ready)
        {
            _ = LoadSignedInDataAsync();
        }

        StateTransition?.Invoke(this, new StateTransitionEventArgs(previous, state));
    }

    private async Task LoadSignedInDataAsync()
    {
        try
        {
            await RefreshServersAsync(false).ConfigureAwait(false);
        }
        catch (IpcException)
        {
        }

        try
        {
            await RefreshAccountAsync().ConfigureAwait(false);
        }
        catch (IpcException)
        {
        }
    }

    private void ApplyServers(ServerList list)
    {
        Servers = list.Servers.Where(s => !string.IsNullOrEmpty(s.Id)).ToList();
        ServersUpdatedAt = list.UpdatedAt;
    }

    private void ClearData()
    {
        var previous = State;
        Hello = null;
        State = DaemonState.Initial;
        Settings = null;
        Account = null;
        Servers = Array.Empty<ServerView>();
        ServersUpdatedAt = null;
        if (previous != DaemonState.Initial)
        {
            StateTransition?.Invoke(this, new StateTransitionEventArgs(previous, State));
        }
    }
}
