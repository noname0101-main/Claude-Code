using System.Collections.Concurrent;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Nover.Core.Ipc;

namespace Nover.Core.Tests.Fakes;

public sealed record ReceivedRequest(long Id, string Method, JsonNode? Params, string RawLine);

/// <summary>What a fake handler answers.</summary>
public sealed class FakeReply
{
    private FakeReply(JsonNode? result, string? code, string? message, bool silent, string? raw)
    {
        Result = result;
        Code = code;
        Message = message;
        Silent = silent;
        Raw = raw;
    }

    public JsonNode? Result { get; }

    public string? Code { get; }

    public string? Message { get; }

    public bool Silent { get; }

    public string? Raw { get; }

    public static FakeReply Ok(JsonNode? result = null) => new(result ?? new JsonObject(), null, null, false, null);

    public static FakeReply Error(string code, string message = "error from fake daemon") => new(null, code, message, false, null);

    /// <summary>Never answer (to test timeouts).</summary>
    public static FakeReply NoReply() => new(null, null, null, true, null);

    /// <summary>Send this exact line instead of a generated response.</summary>
    public static FakeReply RawLine(string line) => new(null, null, null, false, line);
}

/// <summary>
/// An in-memory noverd that speaks the IPC protocol of docs/IPC.md over
/// <see cref="DuplexPipeStream"/>s. It doubles as the <see cref="IIpcTransport"/>
/// the client connects through. Tests script answers per method and push events.
/// </summary>
public sealed class FakeDaemon : IIpcTransport, IAsyncDisposable
{
    private readonly ConcurrentDictionary<string, Func<JsonNode?, Task<FakeReply>>> _handlers = new();
    private readonly List<Connection> _connections = new();
    private readonly object _gate = new();
    private readonly ConcurrentQueue<ReceivedRequest> _requests = new();
    private readonly SemaphoreSlim _requestSignal = new(0);

    public FakeDaemon()
    {
        State = TestData.State("disconnected", loggedIn: true);
        Settings = TestData.Settings();
        Servers = TestData.Servers();
        Devices = TestData.Devices();
        Account = TestData.Account();
        InstallDefaults();
    }

    /// <summary>When false, connecting fails like a missing pipe.</summary>
    public volatile bool Running = true;

    /// <summary>Simulates a pipe served by an impostor: the transport refuses it before any request.</summary>
    public volatile bool Untrusted;

    public string Environment { get; set; } = "production";

    public JsonObject State { get; set; }

    public JsonObject Settings { get; set; }

    public JsonArray Servers { get; set; }

    public JsonArray Devices { get; set; }

    public JsonObject Account { get; set; }

    public string ValidEmail { get; set; } = "user@example.com";

    public string ValidPassword { get; set; } = "correct-horse-battery";

    public string ValidResetCode { get; set; } = "ABCDE12345";

    public int ConnectAttempts;

    public int ConnectionsAccepted;

    public IReadOnlyList<ReceivedRequest> Requests => _requests.ToList();

    public IEnumerable<ReceivedRequest> RequestsFor(string method) => _requests.Where(r => r.Method == method);

    public Task<Stream> ConnectAsync(CancellationToken cancellationToken)
    {
        Interlocked.Increment(ref ConnectAttempts);
        if (!Running)
        {
            throw IpcException.ServiceUnavailable("The NOVER service is not running.");
        }

        if (Untrusted)
        {
            // What NamedPipeTransport does when PipeServerPolicy rejects the server.
            throw new IpcException(ErrorCodes.UntrustedService, "The NOVER pipe is served by a process that does not run as LocalSystem.");
        }

        var (client, server) = DuplexPipeStream.CreatePair();
        var connection = new Connection(this, server);
        lock (_gate)
        {
            _connections.Add(connection);
        }

        Interlocked.Increment(ref ConnectionsAccepted);
        connection.Start();
        return Task.FromResult<Stream>(client);
    }

    public void On(string method, Func<JsonNode?, FakeReply> handler) =>
        _handlers[method] = p => Task.FromResult(handler(p));

    public void OnAsync(string method, Func<JsonNode?, Task<FakeReply>> handler) => _handlers[method] = handler;

    public void Fail(string method, string code, string message = "error from fake daemon") =>
        On(method, _ => FakeReply.Error(code, message));

    /// <summary>Sends an event to every connection that called subscribe.</summary>
    public async Task PushAsync(string eventName, JsonNode? data)
    {
        var line = new JsonObject { ["event"] = eventName, ["data"] = data?.DeepClone() }.ToJsonString();
        await PushRawAsync(line);
    }

    public async Task PushRawAsync(string line)
    {
        List<Connection> targets;
        lock (_gate)
        {
            targets = _connections.Where(c => c.Subscribed && !c.Closed).ToList();
        }

        foreach (var connection in targets)
        {
            await connection.WriteLineAsync(line);
        }
    }

    /// <summary>Updates <see cref="State"/> and pushes it as a state event.</summary>
    public Task PushStateAsync(JsonObject state)
    {
        State = state;
        return PushAsync("state", state);
    }

    /// <summary>Closes every open connection (like noverd stopping).</summary>
    public void DropConnections()
    {
        List<Connection> all;
        lock (_gate)
        {
            all = _connections.ToList();
            _connections.Clear();
        }

        foreach (var connection in all)
        {
            connection.Close();
        }
    }

    public int OpenConnections
    {
        get
        {
            lock (_gate)
            {
                return _connections.Count(c => !c.Closed);
            }
        }
    }

    public int SubscribedConnections
    {
        get
        {
            lock (_gate)
            {
                return _connections.Count(c => c.Subscribed && !c.Closed);
            }
        }
    }

    public async Task<ReceivedRequest> WaitForRequestAsync(string method, TimeSpan? timeout = null)
    {
        var deadline = DateTime.UtcNow + (timeout ?? TimeSpan.FromSeconds(5));
        while (DateTime.UtcNow < deadline)
        {
            var found = _requests.FirstOrDefault(r => r.Method == method);
            if (found is not null)
            {
                return found;
            }

            await _requestSignal.WaitAsync(TimeSpan.FromMilliseconds(50));
        }

        throw new TimeoutException($"No '{method}' request arrived.");
    }

    public ValueTask DisposeAsync()
    {
        Running = false;
        DropConnections();
        return ValueTask.CompletedTask;
    }

    private void InstallDefaults()
    {
        On("hello", _ => FakeReply.Ok(new JsonObject
        {
            ["daemon_version"] = "1.2.3",
            ["api_base"] = "https://api.nover.test/v1",
            ["environment"] = Environment,
        }));
        On("subscribe", _ => FakeReply.Ok());
        On("status", _ => FakeReply.Ok(State.DeepClone()));
        On("settings_get", _ => FakeReply.Ok(Settings.DeepClone()));
        On("settings_set", p =>
        {
            foreach (var (key, value) in p!.AsObject())
            {
                Settings[key] = value?.DeepClone();
            }

            return FakeReply.Ok(Settings.DeepClone());
        });
        On("servers", _ => FakeReply.Ok(new JsonObject { ["servers"] = Servers.DeepClone(), ["updated_at"] = "2026-12-04T10:00:00.123456789Z" }));
        On("account", _ => State["logged_in"]!.GetValue<bool>() ? FakeReply.Ok(Account.DeepClone()) : FakeReply.Error("not_logged_in"));
        On("devices", _ => FakeReply.Ok(new JsonObject { ["devices"] = Devices.DeepClone() }));
        On("device_remove", p =>
        {
            var id = p!["id"]!.GetValue<string>();
            var match = Devices.FirstOrDefault(d => d!["id"]!.GetValue<string>() == id);
            if (match is null)
            {
                return FakeReply.Error("not_found");
            }

            Devices.Remove(match);
            return FakeReply.Ok();
        });
        On("favorite", p =>
        {
            var id = p!["server_id"]!.GetValue<string>();
            var server = Servers.FirstOrDefault(s => s!["id"]!.GetValue<string>() == id);
            if (server is null)
            {
                return FakeReply.Error("not_found");
            }

            server["favorite"] = p["favorite"]!.GetValue<bool>();
            return FakeReply.Ok();
        });
        On("login", p => Authenticate(p));
        On("register", p => Authenticate(p, register: true));
        On("logout", p =>
        {
            State = TestData.State("disconnected", loggedIn: false);
            _ = PushAsync("state", State);
            return FakeReply.Ok();
        });
        On("password_reset_request", _ => FakeReply.Ok());
        On("password_reset_confirm", p =>
            p!["code"]!.GetValue<string>() == ValidResetCode ? FakeReply.Ok() : FakeReply.Error("invalid_code", "Invalid code."));
        On("connect", _ => FakeReply.Ok());
        On("disconnect", _ => FakeReply.Ok());
    }

    private FakeReply Authenticate(JsonNode? p, bool register = false)
    {
        var email = p!["email"]!.GetValue<string>();
        var password = p["password"]!.GetValue<string>();
        if (!register && (email != ValidEmail || password != ValidPassword))
        {
            return FakeReply.Error("invalid_credentials", "Invalid e-mail or password.");
        }

        State = TestData.State("disconnected", loggedIn: true);
        _ = PushAsync("state", State);
        return FakeReply.Ok(Account.DeepClone());
    }

    private void Record(ReceivedRequest request)
    {
        _requests.Enqueue(request);
        _requestSignal.Release();
    }

    private sealed class Connection
    {
        private readonly FakeDaemon _daemon;
        private readonly DuplexPipeStream _stream;
        private readonly SemaphoreSlim _writeLock = new(1, 1);

        public Connection(FakeDaemon daemon, DuplexPipeStream stream)
        {
            _daemon = daemon;
            _stream = stream;
        }

        public volatile bool Subscribed;

        public volatile bool Closed;

        public void Start() => _ = Task.Run(ReadLoopAsync);

        public void Close()
        {
            Closed = true;
            _stream.Dispose();
        }

        public async Task WriteLineAsync(string line)
        {
            if (Closed)
            {
                return;
            }

            await _writeLock.WaitAsync();
            try
            {
                await _stream.WriteAsync(Encoding.UTF8.GetBytes(line + "\n"));
            }
            catch (Exception) when (Closed || _stream.IsDisposed)
            {
            }
            catch (IOException)
            {
            }
            finally
            {
                _writeLock.Release();
            }
        }

        private async Task ReadLoopAsync()
        {
            try
            {
                using var reader = new StreamReader(_stream, Encoding.UTF8, false, 4096, leaveOpen: true);
                while (!Closed)
                {
                    var line = await reader.ReadLineAsync();
                    if (line is null)
                    {
                        break;
                    }

                    _ = HandleAsync(line);
                }
            }
            catch (Exception) when (Closed)
            {
            }
            catch (ObjectDisposedException)
            {
            }
            finally
            {
                Closed = true;
            }
        }

        private async Task HandleAsync(string line)
        {
            var request = JsonNode.Parse(line)!.AsObject();
            var id = request["id"]!.GetValue<long>();
            var method = request["method"]!.GetValue<string>();
            var parameters = request.TryGetPropertyValue("params", out var p) ? p : null;
            _daemon.Record(new ReceivedRequest(id, method, parameters?.DeepClone(), line));

            FakeReply reply;
            if (_daemon._handlers.TryGetValue(method, out var handler))
            {
                reply = await handler(parameters);
            }
            else
            {
                reply = FakeReply.Error("bad_request", $"unknown method {method}");
            }

            if (method == "subscribe" && reply.Code is null)
            {
                Subscribed = true;
            }

            if (reply.Silent)
            {
                return;
            }

            string response;
            if (reply.Raw is not null)
            {
                response = reply.Raw.Replace("$ID", id.ToString(System.Globalization.CultureInfo.InvariantCulture));
            }
            else if (reply.Code is not null)
            {
                response = new JsonObject
                {
                    ["id"] = id,
                    ["error"] = new JsonObject { ["code"] = reply.Code, ["message"] = reply.Message },
                }.ToJsonString();
            }
            else
            {
                response = new JsonObject { ["id"] = id, ["result"] = reply.Result }.ToJsonString();
            }

            await WriteLineAsync(response);
        }
    }
}
