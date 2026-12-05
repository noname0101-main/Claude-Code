using System.Text.Json.Nodes;
using Nover.Core.Models;
using Nover.Core.Services;
using Nover.Core.Tests.Fakes;
using Nover.Core.ViewModels;

namespace Nover.Core.Tests.Services;

public sealed class SessionTests
{
    [Fact]
    public async Task Snapshot_is_loaded_after_connecting()
    {
        var daemon = new FakeDaemon { Settings = TestData.Settings(killSwitch: true, lastServerId: "de-fra-1") };
        await using var host = await TestHost.StartAsync(daemon);

        Assert.True(await host.Ui.Get(() => host.Session.IsLoggedIn));
        Assert.Equal(5, await host.Ui.Get(() => host.Session.Servers.Count));
        Assert.True(await host.Ui.Get(() => host.Session.Settings!.KillSwitch));
        Assert.Equal("user@example.com", await host.Ui.Get(() => host.Session.Account!.User.Email));
        Assert.Equal(AppMode.SignedIn, await host.Ui.Get(() => host.Shell.Mode));
        // The selection starts from the server noverd used last.
        Assert.Equal("de-fra-1", await host.Ui.Get(() => host.Connection.SelectedServerId));
    }

    [Fact]
    public async Task Signed_out_snapshot_shows_the_sign_in_form_and_no_data()
    {
        var daemon = new FakeDaemon { State = TestData.State("disconnected", loggedIn: false) };
        await using var host = await TestHost.StartAsync(daemon);

        Assert.Equal(AppMode.SignedOut, await host.Ui.Get(() => host.Shell.Mode));
        Assert.True(await host.Ui.Get(() => host.Shell.IsLoginVisible));
        Assert.Empty(await host.Ui.Get(() => host.Session.Servers));
        Assert.Empty(daemon.RequestsFor("servers"));
    }

    [Fact]
    public async Task Service_not_running_shows_the_service_state_and_no_data()
    {
        var daemon = new FakeDaemon { Running = false };
        await using var host = await TestHost.StartAsync(daemon, waitReady: false);

        await host.WaitFor(() => host.Shell.Mode == AppMode.ServiceUnavailable, "service unavailable");
        Assert.Equal("NOVER service is not running", await host.Ui.Get(() => host.Shell.ServiceProblemTitle));
        Assert.Equal("Service not running", await host.Ui.Get(() => host.Dashboard.StatusText));
        Assert.False(await host.Ui.Get(() => host.Dashboard.IsPrimaryEnabled));
        Assert.Equal("—", await host.Ui.Get(() => host.Dashboard.ExitIpText));

        daemon.Running = true;
        await host.Ui.Run(() => host.Shell.RetryCommand.Execute(null));
        await host.WaitFor(() => host.Shell.Mode == AppMode.SignedIn, "signed in after retry");
    }

    [Fact]
    public async Task Losing_the_service_clears_everything_it_reported()
    {
        var daemon = new FakeDaemon
        {
            State = TestData.State("connected", isProtected: true, server: TestData.Server("dk-cph-1", "DK", "Denmark", "Copenhagen"),
                since: "2026-12-04T11:00:00Z", exitIp: "203.0.113.9"),
        };
        await using var host = await TestHost.StartAsync(daemon);
        await host.WaitFor(() => host.Dashboard.IsProtected, "protected");

        daemon.Running = false;
        daemon.DropConnections();

        await host.WaitFor(() => host.Shell.Mode == AppMode.ServiceUnavailable, "unavailable");
        Assert.False(await host.Ui.Get(() => host.Dashboard.IsProtected));
        Assert.NotEqual("Protected", await host.Ui.Get(() => host.Dashboard.StatusText));
        Assert.Equal("—", await host.Ui.Get(() => host.Dashboard.ExitIpText));
        Assert.Empty(await host.Ui.Get(() => host.Session.Servers));
        Assert.Null(await host.Ui.Get(() => host.Session.Account));
    }

    [Fact]
    public async Task Stale_status_answer_does_not_override_a_newer_state_event()
    {
        var daemon = new FakeDaemon();
        var gate = new TaskCompletionSource();
        await using var host = await TestHost.StartAsync(daemon);

        // The status answer is computed now (disconnected) but delivered late...
        daemon.OnAsync("status", async _ =>
        {
            var snapshot = daemon.State.DeepClone();
            await gate.Task;
            return FakeReply.Ok(snapshot);
        });
        var refresh = host.Ui.Run(() => host.Session.RefreshStateAsync());
        await daemon.WaitForRequestAsync("status");
        await Task.Delay(50);

        // ...after noverd pushed a newer state.
        await daemon.PushStateAsync(TestData.State("connecting", server: TestData.Server("dk-cph-1", "DK", "Denmark", "Copenhagen")));
        await host.WaitFor(() => host.Session.State.Kind == ConnectionState.Connecting, "event applied");
        gate.SetResult();
        await refresh;
        await host.Ui.Drain();

        Assert.Equal(ConnectionState.Connecting, await host.Ui.Get(() => host.Session.State.Kind));
    }

    [Fact]
    public async Task Development_environment_shows_the_badge()
    {
        var daemon = new FakeDaemon { Environment = "development" };
        await using var host = await TestHost.StartAsync(daemon);

        Assert.True(await host.Ui.Get(() => host.Shell.IsDevelopment));
        Assert.True(await host.Ui.Get(() => host.Settings.IsDevelopment));
        Assert.Equal("Development", await host.Ui.Get(() => host.Settings.EnvironmentText));
    }

    [Fact]
    public async Task Production_environment_has_no_badge()
    {
        await using var host = await TestHost.StartAsync();
        Assert.False(await host.Ui.Get(() => host.Shell.IsDevelopment));
        Assert.Equal("Production", await host.Ui.Get(() => host.Settings.EnvironmentText));
        Assert.Equal("1.2.3", await host.Ui.Get(() => host.Settings.ServiceVersion));
    }

    [Fact]
    public async Task Signing_out_by_event_clears_account_and_servers()
    {
        await using var host = await TestHost.StartAsync();
        await host.Daemon.PushStateAsync(TestData.State("disconnected", loggedIn: false));

        await host.WaitFor(() => host.Shell.Mode == AppMode.SignedOut, "signed out");
        Assert.Null(await host.Ui.Get(() => host.Session.Account));
        Assert.Empty(await host.Ui.Get(() => host.Session.Servers));
        Assert.True(await host.Ui.Get(() => host.Servers.IsEmpty));
    }

    [Fact]
    public async Task Servers_and_account_events_update_the_session()
    {
        await using var host = await TestHost.StartAsync();
        var servers = new JsonArray { TestData.Server("fi-hel-1", "FI", "Finland", "Helsinki", recommended: true, latency: 5) };
        await host.Daemon.PushAsync("servers", new JsonObject { ["servers"] = servers, ["updated_at"] = "2026-12-04T11:59:00Z" });
        await host.WaitFor(() => host.Session.Servers.Count == 1, "servers event");
        Assert.Equal("Helsinki, Finland", await host.Ui.Get(() => host.Dashboard.RecommendedTitle));

        await host.Daemon.PushAsync("account", TestData.Account(status: "expired"));
        await host.WaitFor(() => host.Session.Account!.Subscription.Status == "expired", "account event");
        Assert.Equal("Expired", await host.Ui.Get(() => host.Account.SubscriptionText));
    }
}
