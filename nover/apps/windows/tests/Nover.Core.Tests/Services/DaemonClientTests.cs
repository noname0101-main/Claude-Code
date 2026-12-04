using System.Text.Json.Nodes;
using Nover.Core.Ipc;
using Nover.Core.Models;
using Nover.Core.Services;
using Nover.Core.Tests.Fakes;

namespace Nover.Core.Tests.Services;

public sealed class DaemonClientTests
{
    private static NoverDaemonClient CreateClient(FakeDaemon daemon, CaptureLog? log = null) =>
        new(daemon, new DaemonClientOptions
        {
            ClientVersion = "1.0.0",
            InitialBackoff = TimeSpan.FromMilliseconds(20),
            MaxBackoff = TimeSpan.FromMilliseconds(80),
            RequestTimeout = TimeSpan.FromSeconds(5),
            HelloTimeout = TimeSpan.FromSeconds(5),
        }, log);

    private static async Task WaitFor(Func<bool> condition, string what) => await Eventually.True(condition, what);

    [Fact]
    public async Task Connects_with_hello_then_subscribe()
    {
        await using var daemon = new FakeDaemon();
        await using var client = CreateClient(daemon);
        client.Start();

        await WaitFor(() => client.Status == DaemonLinkStatus.Connected, "connected");
        var methods = daemon.Requests.Select(r => r.Method).ToList();
        Assert.Equal(new[] { "hello", "subscribe" }, methods.Take(2));
        var hello = daemon.Requests[0];
        Assert.Equal("windows-app", hello.Params!["client"]!.GetValue<string>());
        Assert.Equal("1.0.0", hello.Params!["version"]!.GetValue<string>());
        Assert.Equal("1.2.3", client.Hello!.DaemonVersion);
        Assert.Equal(1, daemon.SubscribedConnections);
    }

    [Fact]
    public async Task Service_not_running_reports_unavailable_and_keeps_retrying()
    {
        await using var daemon = new FakeDaemon { Running = false };
        await using var client = CreateClient(daemon);
        client.Start();

        await WaitFor(() => client.Status == DaemonLinkStatus.Unavailable, "unavailable");
        Assert.Equal(ErrorCodes.ServiceUnavailable, client.LastFailureCode);
        await WaitFor(() => daemon.ConnectAttempts >= 3, "background retries with backoff");

        // Requests fail fast instead of hanging while the service is down.
        var ex = await Assert.ThrowsAsync<IpcException>(() => client.GetStatusAsync());
        Assert.Equal(ErrorCodes.ServiceUnavailable, ex.Code);

        daemon.Running = true;
        await WaitFor(() => client.Status == DaemonLinkStatus.Connected, "connected once the service runs");
    }

    [Fact]
    public async Task Retry_now_skips_the_backoff_delay()
    {
        await using var daemon = new FakeDaemon { Running = false };
        await using var client = new NoverDaemonClient(daemon, new DaemonClientOptions
        {
            InitialBackoff = TimeSpan.FromMinutes(10),
            MaxBackoff = TimeSpan.FromMinutes(10),
        });
        client.Start();
        await WaitFor(() => client.Status == DaemonLinkStatus.Unavailable, "unavailable");
        var attempts = daemon.ConnectAttempts;

        daemon.Running = true;
        client.RetryNow();
        await WaitFor(() => client.Status == DaemonLinkStatus.Connected, "connected right after Retry");
        Assert.Equal(attempts + 1, daemon.ConnectAttempts);
    }

    [Fact]
    public async Task Reconnects_and_resubscribes_after_the_service_restarts()
    {
        await using var daemon = new FakeDaemon();
        await using var client = CreateClient(daemon);
        var statuses = new List<DaemonLinkStatus>();
        client.StatusChanged += (_, s) => { lock (statuses) { statuses.Add(s); } };
        client.Start();
        await WaitFor(() => client.Status == DaemonLinkStatus.Connected, "connected");

        daemon.DropConnections();
        await WaitFor(() => daemon.RequestsFor("subscribe").Count() == 2 && client.Status == DaemonLinkStatus.Connected, "re-subscribed");
        lock (statuses)
        {
            Assert.Contains(DaemonLinkStatus.Unavailable, statuses);
            Assert.Equal(DaemonLinkStatus.Connected, statuses[^1]);
        }

        Assert.Equal(2, daemon.RequestsFor("hello").Count());
        Assert.Equal(1, daemon.OpenConnections);
    }

    [Fact]
    public async Task Pushed_events_are_raised_as_typed_objects()
    {
        await using var daemon = new FakeDaemon();
        await using var client = CreateClient(daemon);
        DaemonState? state = null;
        ServerList? servers = null;
        DaemonSettings? settings = null;
        var accountEvents = 0;
        Account? account = null;
        client.StateReceived += (_, s) => state = s;
        client.ServersReceived += (_, l) => servers = l;
        client.SettingsReceived += (_, s) => settings = s;
        client.AccountReceived += (_, a) => { account = a; Interlocked.Increment(ref accountEvents); };
        client.Start();
        await WaitFor(() => client.Status == DaemonLinkStatus.Connected, "connected");

        await daemon.PushAsync("state", TestData.State("connecting", server: TestData.Server("dk-cph-1", "DK", "Denmark", "Copenhagen")));
        await daemon.PushAsync("servers", new JsonObject { ["servers"] = TestData.Servers(), ["updated_at"] = "2026-12-04T10:00:00Z" });
        await daemon.PushAsync("settings", TestData.Settings(killSwitch: true));
        await daemon.PushAsync("account", TestData.Account());
        await daemon.PushAsync("account", null);
        await daemon.PushAsync("something_new", new JsonObject { ["x"] = 1 });

        await WaitFor(() => Volatile.Read(ref accountEvents) == 2, "events");
        Assert.Equal(ConnectionState.Connecting, state!.Kind);
        Assert.Equal("dk-cph-1", state.Server!.Id);
        Assert.Equal(5, servers!.Servers.Count);
        Assert.True(settings!.KillSwitch);
        Assert.Null(account); // second account event: signed out
    }

    [Fact]
    public async Task Servers_event_with_a_bare_array_is_accepted()
    {
        await using var daemon = new FakeDaemon();
        await using var client = CreateClient(daemon);
        ServerList? servers = null;
        client.ServersReceived += (_, l) => servers = l;
        client.Start();
        await WaitFor(() => client.Status == DaemonLinkStatus.Connected, "connected");

        await daemon.PushAsync("servers", TestData.Servers());
        await WaitFor(() => servers is not null, "servers event");
        Assert.Equal(5, servers!.Servers.Count);
    }

    [Fact]
    public async Task Typed_methods_send_the_documented_parameters()
    {
        await using var daemon = new FakeDaemon();
        await using var client = CreateClient(daemon);
        client.Start();
        await WaitFor(() => client.Status == DaemonLinkStatus.Connected, "connected");

        await client.ConnectAsync("dk-cph-1");
        await client.ConnectAsync(null);
        await client.SetFavoriteAsync("de-fra-1", true);
        await client.GetServersAsync(refresh: true);
        await client.RemoveDeviceAsync("dev-phone");
        await client.RequestPasswordResetAsync("user@example.com");
        await client.ConfirmPasswordResetAsync("user@example.com", "ABCDE12345", "new-password-123");

        Assert.Equal(new[] { "{\"server_id\":\"dk-cph-1\"}", "{\"server_id\":\"\"}" },
            daemon.RequestsFor("connect").Select(r => r.Params!.ToJsonString()));
        Assert.Equal("{\"server_id\":\"de-fra-1\",\"favorite\":true}", daemon.RequestsFor("favorite").Single().Params!.ToJsonString());
        Assert.Equal("{\"refresh\":true}", daemon.RequestsFor("servers").Single().Params!.ToJsonString());
        Assert.Equal("{\"id\":\"dev-phone\"}", daemon.RequestsFor("device_remove").Single().Params!.ToJsonString());
        Assert.Equal("{\"email\":\"user@example.com\"}", daemon.RequestsFor("password_reset_request").Single().Params!.ToJsonString());
        Assert.Equal("{\"email\":\"user@example.com\",\"code\":\"ABCDE12345\",\"new_password\":\"new-password-123\"}",
            daemon.RequestsFor("password_reset_confirm").Single().Params!.ToJsonString());
    }

    [Fact]
    public async Task Passwords_never_reach_the_log()
    {
        await using var daemon = new FakeDaemon();
        var log = new CaptureLog();
        await using var client = CreateClient(daemon, log);
        client.Start();
        await WaitFor(() => client.Status == DaemonLinkStatus.Connected, "connected");

        await Assert.ThrowsAsync<IpcException>(() => client.LoginAsync("someone@example.com", "Sup3r-Secret-Password"));
        await client.LoginAsync(daemon.ValidEmail, daemon.ValidPassword);

        Assert.Contains("invalid_credentials", log.All);
        Assert.DoesNotContain("Sup3r-Secret-Password", log.All);
        Assert.DoesNotContain(daemon.ValidPassword, log.All);
        Assert.DoesNotContain("someone@example.com", log.All);
    }
}
