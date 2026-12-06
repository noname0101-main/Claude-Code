using Nover.Core.Models;
using Nover.Core.Presentation;
using Nover.Core.Tests.Fakes;

namespace Nover.Core.Tests.ViewModels;

public sealed class DashboardViewModelTests
{
    private static System.Text.Json.Nodes.JsonObject Copenhagen() =>
        TestData.Server("dk-cph-1", "DK", "Denmark", "Copenhagen", load: 40, recommended: true, latency: 12);

    [Fact]
    public async Task Disconnected_shows_not_protected_and_an_enabled_connect_button()
    {
        await using var host = await TestHost.StartAsync();

        Assert.Equal("Not protected", await host.Ui.Get(() => host.Dashboard.StatusText));
        Assert.Equal(ColorToken.TextSecondary, await host.Ui.Get(() => host.Dashboard.StatusColor));
        Assert.Equal("Connect", await host.Ui.Get(() => host.Dashboard.PrimaryButtonText));
        Assert.True(await host.Ui.Get(() => host.Dashboard.IsPrimaryEnabled));
        Assert.True(await host.Ui.Get(() => host.Dashboard.ConnectCommand.CanExecute(null)));
        Assert.False(await host.Ui.Get(() => host.Dashboard.IsProtected));
        Assert.Equal("—", await host.Ui.Get(() => host.Dashboard.ExitIpText));
        Assert.Equal("—", await host.Ui.Get(() => host.Dashboard.DurationText));
    }

    [Fact]
    public async Task Connect_sends_the_selected_server_or_empty_for_recommended()
    {
        await using var host = await TestHost.StartAsync();

        await host.Ui.Run(() => host.Dashboard.PrimaryCommand.ExecuteAsync(null));
        Assert.Equal("{\"server_id\":\"\"}", host.Daemon.RequestsFor("connect").Last().Params!.ToJsonString());

        await host.Ui.Run(() => host.Connection.SelectAsync("de-fra-1"));
        await host.Ui.Run(() => host.Dashboard.PrimaryCommand.ExecuteAsync(null));
        Assert.Equal("{\"server_id\":\"de-fra-1\"}", host.Daemon.RequestsFor("connect").Last().Params!.ToJsonString());
    }

    [Fact]
    public async Task Button_is_disabled_while_the_connect_request_is_in_flight()
    {
        await using var host = await TestHost.StartAsync();
        var release = new TaskCompletionSource();
        host.Daemon.OnAsync("connect", async _ =>
        {
            await release.Task;
            return FakeReply.Ok();
        });

        var connect = host.Ui.Run(() => host.Dashboard.PrimaryCommand.ExecuteAsync(null));
        await host.Daemon.WaitForRequestAsync("connect");

        Assert.False(await host.Ui.Get(() => host.Dashboard.IsPrimaryEnabled));
        Assert.False(await host.Ui.Get(() => host.Dashboard.PrimaryCommand.CanExecute(null)));
        Assert.False(await host.Ui.Get(() => host.Dashboard.ConnectCommand.CanExecute(null)));
        Assert.False(await host.Ui.Get(() => host.Shell.CanTrayConnect));
        // Still not protected: only noverd's state can say so.
        Assert.Equal("Not protected", await host.Ui.Get(() => host.Dashboard.StatusText));

        // A second click does not send a second request.
        await host.Ui.Run(() => host.Dashboard.ConnectCommand.ExecuteAsync(null));
        Assert.Single(host.Daemon.RequestsFor("connect"));

        release.SetResult();
        await connect;
        Assert.True(await host.Ui.Get(() => host.Dashboard.IsPrimaryEnabled));
    }

    [Fact]
    public async Task Connecting_state_disables_connect_and_offers_cancel()
    {
        await using var host = await TestHost.StartAsync();
        await host.Daemon.PushStateAsync(TestData.State("connecting", server: Copenhagen()));
        await host.WaitFor(() => host.Dashboard.StatusText == "Connecting", "connecting");

        Assert.False(await host.Ui.Get(() => host.Dashboard.ConnectCommand.CanExecute(null)));
        Assert.False(await host.Ui.Get(() => host.Dashboard.IsPrimaryConnect));
        Assert.Equal("Cancel", await host.Ui.Get(() => host.Dashboard.PrimaryButtonText));
        Assert.Equal(PrimaryAction.Cancel, await host.Ui.Get(() => host.Dashboard.PrimaryAction));
        Assert.True(await host.Ui.Get(() => host.Dashboard.IsTransitioning));
        Assert.Equal(ColorToken.Warning, await host.Ui.Get(() => host.Dashboard.StatusColor));
        Assert.Equal("Copenhagen, Denmark", await host.Ui.Get(() => host.Dashboard.ServerTitle));
        Assert.Equal("Connecting to", await host.Ui.Get(() => host.Dashboard.ServerCaption));

        // The recommended card is the server being connected to: it must not say "Connected" yet.
        Assert.True(await host.Ui.Get(() => host.Dashboard.IsRecommendedActive));
        Assert.Equal("Connecting", await host.Ui.Get(() => host.Dashboard.RecommendedMarkerText));
        Assert.Equal(ColorToken.Warning, await host.Ui.Get(() => host.Dashboard.RecommendedMarkerColor));

        // Cancel sends disconnect.
        await host.Ui.Run(() => host.Dashboard.PrimaryCommand.ExecuteAsync(null));
        Assert.Single(host.Daemon.RequestsFor("disconnect"));
        Assert.Empty(host.Daemon.RequestsFor("connect"));
    }

    [Fact]
    public async Task Protected_only_when_noverd_reports_protected_true()
    {
        await using var host = await TestHost.StartAsync();

        // Handshake done, check not passed yet: connected but protected=false.
        await host.Daemon.PushStateAsync(TestData.State("connected", isProtected: false, server: Copenhagen(), since: "2026-12-04T11:59:00Z"));
        await host.WaitFor(() => host.Session.State.Kind == ConnectionState.Connected, "connected");
        Assert.False(await host.Ui.Get(() => host.Dashboard.IsProtected));
        Assert.Equal("Verifying connection", await host.Ui.Get(() => host.Dashboard.StatusText));
        Assert.NotEqual("Protected", await host.Ui.Get(() => host.Dashboard.ProtectionText));
        Assert.NotEqual("Protected", await host.Ui.Get(() => host.Shell.StatusChipText));
        Assert.Equal("Verifying connection", await host.Ui.Get(() => host.Dashboard.RecommendedMarkerText));

        await host.Daemon.PushStateAsync(TestData.State("connected", isProtected: true, server: Copenhagen(),
            since: "2026-12-04T11:59:00Z", exitIp: "203.0.113.9", tunnelIpv4: "10.64.0.2", rx: 2048, tx: 1536));
        await host.WaitFor(() => host.Dashboard.IsProtected, "protected");
        Assert.Equal("Protected", await host.Ui.Get(() => host.Dashboard.StatusText));
        Assert.Equal(ColorToken.Success, await host.Ui.Get(() => host.Dashboard.StatusColor));
        Assert.Equal("Protected", await host.Ui.Get(() => host.Shell.StatusChipText));
        Assert.Equal("Disconnect", await host.Ui.Get(() => host.Dashboard.PrimaryButtonText));
        Assert.Equal("203.0.113.9", await host.Ui.Get(() => host.Dashboard.ExitIpText));
        Assert.Equal("10.64.0.2", await host.Ui.Get(() => host.Dashboard.TunnelIpText));
        Assert.Equal("2.00 KB", await host.Ui.Get(() => host.Dashboard.ReceivedText));
        Assert.Equal("1.50 KB", await host.Ui.Get(() => host.Dashboard.SentText));
        Assert.Equal("Connected to", await host.Ui.Get(() => host.Dashboard.ServerCaption));
        Assert.Equal("Connected", await host.Ui.Get(() => host.Dashboard.RecommendedMarkerText));
        Assert.Equal(ColorToken.Success, await host.Ui.Get(() => host.Dashboard.RecommendedMarkerColor));
        Assert.True(await host.Ui.Get(() => host.Shell.CanTrayDisconnect));
        Assert.False(await host.Ui.Get(() => host.Shell.CanTrayConnect));
    }

    [Fact]
    public async Task Duration_counts_from_since_and_ticks_every_second()
    {
        await using var host = await TestHost.StartAsync();
        await host.Ui.Run(() => host.Dashboard.Activate());
        await host.Daemon.PushStateAsync(TestData.State("connected", isProtected: true, server: Copenhagen(), since: "2026-12-04T10:34:10Z"));
        await host.WaitFor(() => host.Dashboard.IsProtected, "protected");

        // The fake clock says 12:00:00.
        Assert.Equal("01:25:50", await host.Ui.Get(() => host.Dashboard.DurationText));
        host.Clock.Advance(TimeSpan.FromSeconds(3));
        await host.Ui.Drain();
        Assert.Equal("01:25:53", await host.Ui.Get(() => host.Dashboard.DurationText));
    }

    [Fact]
    public async Task Live_speed_comes_from_the_byte_counters_and_only_while_protected()
    {
        await using var host = await TestHost.StartAsync();
        await host.Daemon.PushStateAsync(TestData.State("connected", isProtected: false, server: Copenhagen(), rx: 0, tx: 0));
        await host.WaitFor(() => host.Dashboard.StatusText == "Verifying connection", "verifying");
        Assert.False(await host.Ui.Get(() => host.Dashboard.ShowSpeed));

        await host.Daemon.PushStateAsync(TestData.State("connected", isProtected: true, server: Copenhagen(), rx: 1_000_000, tx: 100_000));
        await host.WaitFor(() => host.Dashboard.IsProtected, "protected");
        Assert.True(await host.Ui.Get(() => host.Dashboard.ShowSpeed));
        Assert.Equal("—", await host.Ui.Get(() => host.Dashboard.SpeedDownText)); // one sample is not a speed

        host.Clock.Advance(TimeSpan.FromSeconds(2));
        await host.Daemon.PushStateAsync(TestData.State("connected", isProtected: true, server: Copenhagen(), rx: 3_500_000, tx: 350_000));
        await host.WaitFor(() => host.Dashboard.SpeedDownText == "10.0 Mbit/s", "speed");
        Assert.Equal("1.0 Mbit/s", await host.Ui.Get(() => host.Dashboard.SpeedUpText));

        await host.Daemon.PushStateAsync(TestData.State("reconnecting", server: Copenhagen(), rx: 3_600_000, tx: 360_000));
        await host.WaitFor(() => host.Dashboard.StatusText == "Reconnecting", "reconnecting");
        Assert.False(await host.Ui.Get(() => host.Dashboard.ShowSpeed));
        Assert.Equal("—", await host.Ui.Get(() => host.Dashboard.SpeedDownText));
    }

    [Fact]
    public async Task Map_card_places_servers_with_a_location_and_counts_the_rest()
    {
        var daemon = new FakeDaemon
        {
            Servers = new System.Text.Json.Nodes.JsonArray
            {
                TestData.Server("dk-cph-1", "DK", "Denmark", "Copenhagen", load: 40, recommended: true, latency: 12, latitude: 55.68, longitude: 12.57),
                TestData.Server("se-sto-1", "SE", "Sweden", "Stockholm", latency: 20),
            },
        };
        await using var host = await TestHost.StartAsync(daemon);
        await host.WaitFor(() => host.Dashboard.Map.Markers.Count == 1, "marker");
        Assert.Equal("1 server has no location entered and is not shown on the map.", await host.Ui.Get(() => host.Dashboard.Map.NoteText));

        await host.Daemon.PushStateAsync(TestData.State("connected", isProtected: true, server: Copenhagen()));
        await host.WaitFor(() => host.Dashboard.Map.Markers[0].Kind == MapMarkerKind.InUse, "in use");
        Assert.Equal(ColorToken.Success, await host.Ui.Get(() => host.Dashboard.Map.Markers[0].Color));
    }

    [Fact]
    public async Task Missing_since_shows_a_dash_not_a_made_up_duration()
    {
        await using var host = await TestHost.StartAsync();
        await host.Daemon.PushStateAsync(TestData.State("connected", isProtected: true, server: Copenhagen(), since: null));
        await host.WaitFor(() => host.Dashboard.IsProtected, "protected");
        Assert.False(await host.Ui.Get(() => host.Dashboard.ShowDuration));
        Assert.Equal("—", await host.Ui.Get(() => host.Dashboard.DurationText));
        Assert.Equal("—", await host.Ui.Get(() => host.Dashboard.ExitIpText));
    }

    [Fact]
    public async Task Error_state_shows_the_mapped_message_try_again_and_disconnect_link()
    {
        await using var host = await TestHost.StartAsync();
        await host.Daemon.PushStateAsync(TestData.State("error", server: Copenhagen(), killSwitchActive: true,
            error: TestData.Error("verification_failed", "Tunnel established but traffic could not be verified")));
        await host.WaitFor(() => host.Dashboard.StatusText == "Connection failed", "error");

        Assert.Equal(ColorToken.Danger, await host.Ui.Get(() => host.Dashboard.StatusColor));
        Assert.Equal("Try again", await host.Ui.Get(() => host.Dashboard.PrimaryButtonText));
        Assert.True(await host.Ui.Get(() => host.Dashboard.ShowDisconnectLink));
        var detail = await host.Ui.Get(() => host.Dashboard.StatusDetail);
        Assert.StartsWith("Tunnel established but traffic could not be verified.", detail);
        Assert.Contains("kill switch", detail);
        Assert.Equal("Blocking traffic outside the tunnel", await host.Ui.Get(() => host.Dashboard.KillSwitchText));

        await host.Ui.Run(() => host.Dashboard.DisconnectCommand.ExecuteAsync(null));
        Assert.Single(host.Daemon.RequestsFor("disconnect"));
    }

    [Fact]
    public async Task Connect_error_from_noverd_is_shown_in_the_users_language()
    {
        await using var host = await TestHost.StartAsync();
        host.Daemon.Fail("connect", "no_subscription", "Your account has no active subscription.");

        await host.Ui.Run(() => host.Dashboard.PrimaryCommand.ExecuteAsync(null));
        Assert.True(await host.Ui.Get(() => host.Dashboard.HasError));
        Assert.Equal("Your account has no active subscription.", await host.Ui.Get(() => host.Dashboard.ErrorMessage));
        Assert.Equal("Not protected", await host.Ui.Get(() => host.Dashboard.StatusText));
    }

    [Fact]
    public async Task Recommended_card_uses_recommended_servers_and_lowest_latency()
    {
        await using var host = await TestHost.StartAsync();

        // dk-cph-1 (recommended, 12 ms) beats de-fra-1 (recommended, 25 ms); dk-cph-2 (9 ms) is not recommended.
        Assert.Equal("Copenhagen, Denmark", await host.Ui.Get(() => host.Dashboard.RecommendedTitle));
        Assert.Equal("12 ms", await host.Ui.Get(() => host.Dashboard.RecommendedLatency));
        Assert.Equal("40%", await host.Ui.Get(() => host.Dashboard.RecommendedLoad));

        await host.Ui.Run(() => host.Dashboard.ConnectRecommendedCommand.ExecuteAsync(null));
        Assert.Equal("{\"server_id\":\"\"}", host.Daemon.RequestsFor("connect").Single().Params!.ToJsonString());
    }

    [Fact]
    public async Task Unknown_latency_and_load_show_dashes()
    {
        await using var host = await TestHost.StartAsync();
        await host.Ui.Run(() => host.Connection.SelectAsync("se-sto-1"));
        Assert.Equal("Stockholm, Sweden", await host.Ui.Get(() => host.Dashboard.LocationTitle));
        Assert.Equal("—", await host.Ui.Get(() => host.Dashboard.LocationLatency));
        Assert.Equal("—", await host.Ui.Get(() => host.Dashboard.LocationLoad));
    }

    [Fact]
    public async Task Country_picker_selects_the_best_server_of_that_country()
    {
        await using var host = await TestHost.StartAsync();
        var options = await host.Ui.Get(() => host.Dashboard.CountryOptions.Select(o => o.Code).ToList());
        Assert.Equal(new string?[] { null, "DK", "DE", "NL", "SE" }, options);

        await host.Ui.Run(() => host.Dashboard.SelectedCountry = host.Dashboard.CountryOptions.First(o => o.Code == "DE"));
        Assert.Equal("de-fra-1", await host.Ui.Get(() => host.Connection.SelectedServerId));
        Assert.Equal("Frankfurt, Germany", await host.Ui.Get(() => host.Dashboard.LocationTitle));
        Assert.Empty(host.Daemon.RequestsFor("connect")); // selecting while disconnected does not connect

        // Netherlands has no online server: nothing changes.
        await host.Ui.Run(() => host.Dashboard.SelectedCountry = host.Dashboard.CountryOptions.First(o => o.Code == "NL"));
        Assert.Equal("de-fra-1", await host.Ui.Get(() => host.Connection.SelectedServerId));
    }

    [Fact]
    public async Task Changing_country_while_connected_switches_server()
    {
        await using var host = await TestHost.StartAsync();
        await host.Daemon.PushStateAsync(TestData.State("connected", isProtected: true, server: Copenhagen(), since: "2026-12-04T11:00:00Z"));
        await host.WaitFor(() => host.Dashboard.IsProtected, "protected");
        Assert.Equal("DK", await host.Ui.Get(() => host.Dashboard.SelectedCountry!.Code));

        await host.Ui.Run(() => host.Dashboard.SelectedCountry = host.Dashboard.CountryOptions.First(o => o.Code == "DE"));
        await host.Daemon.WaitForRequestAsync("connect");
        Assert.Equal("{\"server_id\":\"de-fra-1\"}", host.Daemon.RequestsFor("connect").Single().Params!.ToJsonString());
    }

    [Fact]
    public async Task Kill_switch_holding_traffic_while_reconnecting_is_explained()
    {
        await using var host = await TestHost.StartAsync();
        await host.Daemon.PushStateAsync(TestData.State("reconnecting", server: Copenhagen(), killSwitchActive: true));
        await host.WaitFor(() => host.Dashboard.StatusText == "Reconnecting", "reconnecting");

        Assert.True(await host.Ui.Get(() => host.Dashboard.HasStatusDetail));
        Assert.Contains("kill switch", await host.Ui.Get(() => host.Dashboard.StatusDetail));
        Assert.Equal("Disconnect", await host.Ui.Get(() => host.Dashboard.PrimaryButtonText));
        Assert.Equal("—", await host.Ui.Get(() => host.Dashboard.ExitIpText));
    }

    [Fact]
    public async Task Disconnecting_state_disables_the_button()
    {
        await using var host = await TestHost.StartAsync();
        await host.Daemon.PushStateAsync(TestData.State("disconnecting", server: Copenhagen()));
        await host.WaitFor(() => host.Dashboard.StatusText == "Disconnecting", "disconnecting");
        Assert.False(await host.Ui.Get(() => host.Dashboard.IsPrimaryEnabled));
        Assert.Equal("Disconnecting…", await host.Ui.Get(() => host.Dashboard.PrimaryButtonText));
        Assert.False(await host.Ui.Get(() => host.Dashboard.PrimaryCommand.CanExecute(null)));
    }
}
