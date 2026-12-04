using System.Text.Json;
using Nover.Core.Abstractions;
using Nover.Core.Ipc;
using Nover.Core.Models;

namespace Nover.Core.Services;

public enum DaemonLinkStatus
{
    /// <summary>Trying to reach noverd (at start-up or after the user pressed Retry).</summary>
    Connecting,

    /// <summary>hello + subscribe succeeded; requests and events flow.</summary>
    Connected,

    /// <summary>noverd is not installed, not running, or the pipe could not be used. Retrying in the background.</summary>
    Unavailable,
}

public sealed class DaemonClientOptions
{
    public string ClientVersion { get; init; } = DefaultClientVersion();

    public TimeSpan ConnectTimeout { get; init; } = TimeSpan.FromSeconds(5);

    public TimeSpan HelloTimeout { get; init; } = TimeSpan.FromSeconds(5);

    /// <summary>Default for requests that only touch noverd.</summary>
    public TimeSpan RequestTimeout { get; init; } = TimeSpan.FromSeconds(15);

    /// <summary>Requests that make noverd call the NOVER API (login, account, servers, …).</summary>
    public TimeSpan ApiRequestTimeout { get; init; } = TimeSpan.FromSeconds(45);

    public TimeSpan InitialBackoff { get; init; } = TimeSpan.FromSeconds(1);

    public TimeSpan MaxBackoff { get; init; } = TimeSpan.FromSeconds(15);

    private static string DefaultClientVersion()
    {
        var version = typeof(DaemonClientOptions).Assembly.GetName().Version;
        return version is null ? "1.0.0" : $"{version.Major}.{version.Minor}.{version.Build}";
    }
}

/// <summary>
/// Typed client for noverd with automatic reconnect: connects through an
/// <see cref="IIpcTransport"/>, says <c>hello</c>, <c>subscribe</c>s, raises the
/// pushed events, and when the pipe breaks retries with exponential backoff.
/// Events are raised on a background thread.
/// </summary>
public sealed class NoverDaemonClient : IAsyncDisposable
{
    private readonly IIpcTransport _transport;
    private readonly DaemonClientOptions _options;
    private readonly IAppLog _log;
    private readonly TimeProvider _time;
    private readonly CancellationTokenSource _stop = new();
    private readonly object _gate = new();
    private CancellationTokenSource _retrySignal = new();
    private IpcClient? _client;
    private Task? _loop;
    private DaemonLinkStatus _status = DaemonLinkStatus.Connecting;
    private HelloResult? _hello;
    private int _consecutiveFailures;

    public NoverDaemonClient(IIpcTransport transport, DaemonClientOptions? options = null, IAppLog? log = null, TimeProvider? timeProvider = null)
    {
        _transport = transport;
        _options = options ?? new DaemonClientOptions();
        _log = log ?? NullLog.Instance;
        _time = timeProvider ?? TimeProvider.System;
    }

    public DaemonLinkStatus Status
    {
        get
        {
            lock (_gate)
            {
                return _status;
            }
        }
    }

    public HelloResult? Hello
    {
        get
        {
            lock (_gate)
            {
                return _hello;
            }
        }
    }

    /// <summary>Error code of the last failed connection attempt (e.g. service_unavailable, untrusted_service).</summary>
    public string? LastFailureCode { get; private set; }

    public event EventHandler<DaemonLinkStatus>? StatusChanged;

    public event EventHandler<DaemonState>? StateReceived;

    public event EventHandler<ServerList>? ServersReceived;

    /// <summary>Account pushed by noverd; null when signed out.</summary>
    public event EventHandler<Account?>? AccountReceived;

    public event EventHandler<DaemonSettings>? SettingsReceived;

    public void Start()
    {
        lock (_gate)
        {
            _loop ??= Task.Run(() => RunAsync(_stop.Token));
        }
    }

    /// <summary>Skips the current backoff delay and tries to connect now.</summary>
    public void RetryNow()
    {
        CancellationTokenSource signal;
        lock (_gate)
        {
            if (_status == DaemonLinkStatus.Connected)
            {
                return;
            }

            signal = _retrySignal;
        }

        SetStatus(DaemonLinkStatus.Connecting);
        try
        {
            signal.Cancel();
        }
        catch (ObjectDisposedException)
        {
        }
    }

    // ---- methods (IPC.md "Methods") ----

    public Task<DaemonState> GetStatusAsync(CancellationToken ct = default) =>
        Call("status", EmptyParams.Instance, Ctx.EmptyParams, Ctx.DaemonState, _options.RequestTimeout, ct);

    public Task<Account> RegisterAsync(string email, string password, CancellationToken ct = default) =>
        Call("register", new CredentialsParams { Email = email, Password = password }, Ctx.CredentialsParams, Ctx.Account, _options.ApiRequestTimeout, ct);

    public Task<Account> LoginAsync(string email, string password, CancellationToken ct = default) =>
        Call("login", new CredentialsParams { Email = email, Password = password }, Ctx.CredentialsParams, Ctx.Account, _options.ApiRequestTimeout, ct);

    public Task LogoutAsync(CancellationToken ct = default) =>
        Call("logout", EmptyParams.Instance, Ctx.EmptyParams, Ctx.EmptyResult, _options.ApiRequestTimeout, ct);

    public Task RequestPasswordResetAsync(string email, CancellationToken ct = default) =>
        Call("password_reset_request", new EmailParams { Email = email }, Ctx.EmailParams, Ctx.EmptyResult, _options.ApiRequestTimeout, ct);

    public Task ConfirmPasswordResetAsync(string email, string code, string newPassword, CancellationToken ct = default) =>
        Call("password_reset_confirm", new PasswordResetConfirmParams { Email = email, Code = code, NewPassword = newPassword },
            Ctx.PasswordResetConfirmParams, Ctx.EmptyResult, _options.ApiRequestTimeout, ct);

    public Task<Account> GetAccountAsync(CancellationToken ct = default) =>
        Call("account", EmptyParams.Instance, Ctx.EmptyParams, Ctx.Account, _options.ApiRequestTimeout, ct);

    public Task<ServerList> GetServersAsync(bool refresh, CancellationToken ct = default) =>
        Call("servers", new ServersParams { Refresh = refresh }, Ctx.ServersParams, Ctx.ServerList, _options.ApiRequestTimeout, ct);

    public Task SetFavoriteAsync(string serverId, bool favorite, CancellationToken ct = default) =>
        Call("favorite", new FavoriteParams { ServerId = serverId, Favorite = favorite }, Ctx.FavoriteParams, Ctx.EmptyResult, _options.ApiRequestTimeout, ct);

    /// <param name="serverId">null or empty: noverd picks the recommended server.</param>
    public Task ConnectAsync(string? serverId, CancellationToken ct = default) =>
        Call("connect", new ConnectParams { ServerId = serverId ?? "" }, Ctx.ConnectParams, Ctx.EmptyResult, _options.ApiRequestTimeout, ct);

    public Task DisconnectAsync(CancellationToken ct = default) =>
        Call("disconnect", EmptyParams.Instance, Ctx.EmptyParams, Ctx.EmptyResult, _options.RequestTimeout, ct);

    public Task<DaemonSettings> GetSettingsAsync(CancellationToken ct = default) =>
        Call("settings_get", EmptyParams.Instance, Ctx.EmptyParams, Ctx.DaemonSettings, _options.RequestTimeout, ct);

    public Task<DaemonSettings> UpdateSettingsAsync(SettingsPatch patch, CancellationToken ct = default) =>
        Call("settings_set", patch, Ctx.SettingsPatch, Ctx.DaemonSettings, _options.RequestTimeout, ct);

    public async Task<IReadOnlyList<Device>> GetDevicesAsync(CancellationToken ct = default) =>
        (await Call("devices", EmptyParams.Instance, Ctx.EmptyParams, Ctx.DeviceList, _options.ApiRequestTimeout, ct).ConfigureAwait(false)).Devices;

    public Task RemoveDeviceAsync(string id, CancellationToken ct = default) =>
        Call("device_remove", new IdParams { Id = id }, Ctx.IdParams, Ctx.EmptyResult, _options.ApiRequestTimeout, ct);

    public async ValueTask DisposeAsync()
    {
        _stop.Cancel();
        IpcClient? client;
        lock (_gate)
        {
            client = _client;
            _client = null;
        }

        if (client is not null)
        {
            await client.DisposeAsync().ConfigureAwait(false);
        }

        if (_loop is not null)
        {
            try
            {
                await _loop.ConfigureAwait(false);
            }
            catch (OperationCanceledException)
            {
            }
        }

        _stop.Dispose();
        _retrySignal.Dispose();
    }

    private static NoverJsonContext Ctx => NoverJsonContext.Default;

    private async Task<TResult> Call<TParams, TResult>(
        string method,
        TParams parameters,
        System.Text.Json.Serialization.Metadata.JsonTypeInfo<TParams> paramsInfo,
        System.Text.Json.Serialization.Metadata.JsonTypeInfo<TResult> resultInfo,
        TimeSpan timeout,
        CancellationToken ct)
    {
        IpcClient? client;
        lock (_gate)
        {
            client = _status == DaemonLinkStatus.Connected ? _client : null;
        }

        if (client is null)
        {
            throw IpcException.ServiceUnavailable();
        }

        try
        {
            return await client.CallAsync(method, parameters, paramsInfo, resultInfo, timeout, ct).ConfigureAwait(false);
        }
        catch (IpcException ex)
        {
            // Only codes and method names are logged, never parameters.
            _log.Info($"IPC '{method}' failed: {ex.Code}");
            throw;
        }
    }

    private async Task RunAsync(CancellationToken stop)
    {
        while (!stop.IsCancellationRequested)
        {
            IpcClient? client = null;
            try
            {
                using var connectCts = CancellationTokenSource.CreateLinkedTokenSource(stop);
                connectCts.CancelAfter(_options.ConnectTimeout);
                var stream = await _transport.ConnectAsync(connectCts.Token).ConfigureAwait(false);

                client = new IpcClient(stream, _log, _options.RequestTimeout, _time);
                client.EventReceived += OnEvent;
                client.Start();

                var hello = await client.CallAsync(
                    "hello",
                    new HelloParams { Client = "windows-app", Version = _options.ClientVersion },
                    Ctx.HelloParams, Ctx.HelloResult, _options.HelloTimeout, stop).ConfigureAwait(false);
                await client.CallAsync("subscribe", EmptyParams.Instance, Ctx.EmptyParams, Ctx.EmptyResult, _options.HelloTimeout, stop)
                    .ConfigureAwait(false);

                lock (_gate)
                {
                    _client = client;
                    _hello = hello;
                    _consecutiveFailures = 0;
                }

                LastFailureCode = null;
                _log.Info($"Connected to the NOVER service (version {hello.DaemonVersion ?? "?"}, {hello.Environment ?? "?"}).");
                SetStatus(DaemonLinkStatus.Connected);

                var reason = await client.Closed.WaitAsync(stop).ConfigureAwait(false);
                _log.Warn("Connection to the NOVER service ended.", reason);
            }
            catch (OperationCanceledException) when (stop.IsCancellationRequested)
            {
                break;
            }
            catch (Exception ex)
            {
                LastFailureCode = ex is IpcException ipc ? ipc.Code : ErrorCodes.ServiceUnavailable;
                if (_consecutiveFailures == 0)
                {
                    // The reason for an untrusted server is written by the transport (no user data).
                    var detail = ex is IpcException { Code: ErrorCodes.UntrustedService } untrusted ? " " + untrusted.Message : "";
                    _log.Warn($"The NOVER service is not reachable ({LastFailureCode}).{detail}", ex is IpcException ? null : ex);
                }
            }
            finally
            {
                lock (_gate)
                {
                    if (ReferenceEquals(_client, client))
                    {
                        _client = null;
                    }
                }

                if (client is not null)
                {
                    client.EventReceived -= OnEvent;
                    await client.DisposeAsync().ConfigureAwait(false);
                }
            }

            if (stop.IsCancellationRequested)
            {
                break;
            }

            SetStatus(DaemonLinkStatus.Unavailable);
            var delay = NextBackoff();
            await WaitForRetryAsync(delay, stop).ConfigureAwait(false);
        }
    }

    private TimeSpan NextBackoff()
    {
        int failures;
        lock (_gate)
        {
            failures = _consecutiveFailures++;
        }

        var ms = _options.InitialBackoff.TotalMilliseconds * Math.Pow(2, Math.Min(failures, 16));
        return TimeSpan.FromMilliseconds(Math.Min(ms, _options.MaxBackoff.TotalMilliseconds));
    }

    private async Task WaitForRetryAsync(TimeSpan delay, CancellationToken stop)
    {
        CancellationTokenSource signal;
        lock (_gate)
        {
            if (_retrySignal.IsCancellationRequested)
            {
                _retrySignal.Dispose();
                _retrySignal = new CancellationTokenSource();
                return; // RetryNow was pressed while connecting: go again immediately.
            }

            signal = _retrySignal;
        }

        using var linked = CancellationTokenSource.CreateLinkedTokenSource(stop, signal.Token);
        try
        {
            await Task.Delay(delay, _time, linked.Token).ConfigureAwait(false);
        }
        catch (OperationCanceledException)
        {
        }

        lock (_gate)
        {
            if (_retrySignal.IsCancellationRequested)
            {
                _retrySignal.Dispose();
                _retrySignal = new CancellationTokenSource();
            }
        }
    }

    private void SetStatus(DaemonLinkStatus status)
    {
        lock (_gate)
        {
            if (_status == status)
            {
                return;
            }

            _status = status;
        }

        StatusChanged?.Invoke(this, status);
    }

    private void OnEvent(string name, JsonElement data)
    {
        try
        {
            switch (name)
            {
                case "state":
                    var state = data.Deserialize(Ctx.DaemonState);
                    if (state is not null)
                    {
                        StateReceived?.Invoke(this, state);
                    }

                    break;

                case "servers":
                    // The event carries the same object as the "servers" method; a bare array is accepted too.
                    var list = data.ValueKind switch
                    {
                        JsonValueKind.Array => new ServerList { Servers = data.Deserialize(Ctx.ListServerView) ?? new() },
                        JsonValueKind.Object => data.Deserialize(Ctx.ServerList),
                        _ => null,
                    };
                    if (list is not null)
                    {
                        ServersReceived?.Invoke(this, list);
                    }

                    break;

                case "account":
                    var account = data.ValueKind == JsonValueKind.Object ? data.Deserialize(Ctx.Account) : null;
                    AccountReceived?.Invoke(this, account);
                    break;

                case "settings":
                    var settings = data.ValueKind == JsonValueKind.Object ? data.Deserialize(Ctx.DaemonSettings) : null;
                    if (settings is not null)
                    {
                        SettingsReceived?.Invoke(this, settings);
                    }

                    break;

                default:
                    // Unknown events from a newer noverd are ignored.
                    break;
            }
        }
        catch (JsonException ex)
        {
            _log.Warn($"Ignored an invalid '{name}' event.", ex);
        }
    }
}
