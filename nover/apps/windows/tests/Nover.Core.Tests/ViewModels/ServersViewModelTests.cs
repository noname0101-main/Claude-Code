using System.Text.Json.Nodes;
using Nover.Core.Presentation;
using Nover.Core.Tests.Fakes;
using Nover.Core.ViewModels;

namespace Nover.Core.Tests.ViewModels;

public sealed class ServersViewModelTests
{
    private static async Task<List<(string Key, List<string> Ids)>> Groups(TestHost host) =>
        await host.Ui.Get(() => host.Servers.Groups.Select(g => (g.Key, g.Items.Select(i => i.Id).ToList())).ToList());

    [Fact]
    public async Task Groups_by_country_ordered_by_best_server_and_sorted_inside()
    {
        await using var host = await TestHost.StartAsync();
        var groups = await Groups(host);

        // DK holds the best server (recommended, 12 ms), then DE (recommended, 25 ms),
        // then SE (online, latency unknown), then NL (maintenance).
        Assert.Equal(new[] { "DK", "DE", "SE", "NL" }, groups.Select(g => g.Key));
        // Inside DK: recommended first, even though dk-cph-2 has lower latency.
        Assert.Equal(new[] { "dk-cph-1", "dk-cph-2" }, groups[0].Ids);
    }

    [Fact]
    public async Task Name_sort_orders_countries_alphabetically()
    {
        await using var host = await TestHost.StartAsync();
        await host.Ui.Run(() => host.Servers.SelectedSort = host.Servers.SortOptions.First(o => o.Mode == ServerSortMode.Name));
        Assert.Equal(new[] { "DK", "DE", "NL", "SE" }, (await Groups(host)).Select(g => g.Key));
        var titles = await host.Ui.Get(() => host.Servers.Groups.Select(g => g.Title).ToList());
        Assert.Equal(new[] { "Denmark", "Germany", "Netherlands", "Sweden" }, titles);
    }

    [Fact]
    public async Task Latency_sorts_ascending_with_unknown_last()
    {
        var daemon = new FakeDaemon
        {
            Servers = new JsonArray
            {
                TestData.Server("a", "DK", "Denmark", "A", latency: null),
                TestData.Server("b", "DK", "Denmark", "B", latency: 40),
                TestData.Server("c", "DK", "Denmark", "C", latency: 8),
                TestData.Server("d", "DK", "Denmark", "D", status: "offline", latency: 1),
            },
        };
        await using var host = await TestHost.StartAsync(daemon);
        Assert.Equal(new[] { "c", "b", "a", "d" }, (await Groups(host)).Single().Ids);
    }

    [Fact]
    public async Task Favourites_are_listed_first_and_also_in_their_country()
    {
        var daemon = new FakeDaemon();
        daemon.Servers[2]!["favorite"] = true; // de-fra-1
        await using var host = await TestHost.StartAsync(daemon);
        var groups = await Groups(host);
        Assert.Equal("favorites", groups[0].Key);
        Assert.Equal(new[] { "de-fra-1" }, groups[0].Ids);
        Assert.Contains(groups, g => g.Key == "DE" && g.Ids.Contains("de-fra-1"));
    }

    [Theory]
    [InlineData("denmark", "DK")]
    [InlineData("  FRANKFURT ", "DE")]
    [InlineData("se", "SE")]
    [InlineData("dk-cph-2", "DK")]
    [InlineData("copenhagen dk", "DK")]
    public async Task Search_filters_by_country_city_code_and_id(string query, string expectedKey)
    {
        await using var host = await TestHost.StartAsync();
        await host.Ui.Run(() => host.Servers.SearchText = query);
        Assert.Equal(new[] { expectedKey }, (await Groups(host)).Select(g => g.Key));
    }

    [Fact]
    public async Task Search_ignores_accents_and_reports_no_matches()
    {
        var daemon = new FakeDaemon
        {
            Servers = new JsonArray
            {
                TestData.Server("ch-zrh-1", "CH", "Switzerland", "Zürich", latency: 20),
                TestData.Server("is-rey-1", "IS", "Iceland", "Reykjavík", latency: 50),
            },
        };
        await using var host = await TestHost.StartAsync(daemon);

        await host.Ui.Run(() => host.Servers.SearchText = "zurich");
        Assert.Equal(new[] { "CH" }, (await Groups(host)).Select(g => g.Key));

        await host.Ui.Run(() => host.Servers.SearchText = "Atlantis");
        Assert.True(await host.Ui.Get(() => host.Servers.IsEmpty));
        Assert.Equal("No servers match “Atlantis”", await host.Ui.Get(() => host.Servers.EmptyText));

        await host.Ui.Run(() => host.Servers.ClearSearchCommand.Execute(null));
        Assert.Equal(2, (await Groups(host)).Count);
    }

    [Fact]
    public async Task No_servers_shows_an_empty_state_not_invented_servers()
    {
        var daemon = new FakeDaemon { Servers = new JsonArray() };
        await using var host = await TestHost.StartAsync(daemon, waitReady: false);
        await host.WaitFor(() => host.Shell.Mode == AppMode.SignedIn, "signed in");
        await host.Ui.Drain();

        Assert.True(await host.Ui.Get(() => host.Servers.IsEmpty));
        Assert.Equal("No servers available yet", await host.Ui.Get(() => host.Servers.EmptyText));
        Assert.False(await host.Ui.Get(() => host.Servers.HasRecommended));
        Assert.False(await host.Ui.Get(() => host.Dashboard.HasRecommended));
        Assert.Equal("No server online", await host.Ui.Get(() => host.Dashboard.RecommendedTitle));
    }

    [Fact]
    public async Task Clicking_a_server_connects_to_it_and_offline_servers_cannot_be_chosen()
    {
        await using var host = await TestHost.StartAsync();
        var fra = await host.Ui.Get(() => host.Servers.AllItems.First(i => i.Id == "de-fra-1"));
        await host.Ui.Run(() => fra.ConnectCommand.ExecuteAsync(null));
        Assert.Equal("{\"server_id\":\"de-fra-1\"}", host.Daemon.RequestsFor("connect").Single().Params!.ToJsonString());
        Assert.True(await host.Ui.Get(() => fra.IsSelected));

        var ams = await host.Ui.Get(() => host.Servers.AllItems.First(i => i.Id == "nl-ams-1"));
        Assert.False(await host.Ui.Get(() => ams.ConnectCommand.CanExecute(null)));
        Assert.Equal("Maintenance", ams.StatusText);
        Assert.Equal("30 ms", ams.LatencyText);
    }

    [Fact]
    public async Task Current_server_is_marked_from_noverd_state()
    {
        await using var host = await TestHost.StartAsync();
        await host.Daemon.PushStateAsync(TestData.State("connected", isProtected: true,
            server: TestData.Server("dk-cph-2", "DK", "Denmark", "Copenhagen"), since: "2026-12-04T11:00:00Z"));
        await host.WaitFor(() => host.Servers.AllItems.Any(i => i.IsCurrent), "current marker");
        var current = await host.Ui.Get(() => host.Servers.AllItems.Where(i => i.IsCurrent).Select(i => i.Id).ToList());
        Assert.Equal(new[] { "dk-cph-2" }, current);
    }

    [Fact]
    public async Task Current_marker_says_connected_only_when_noverd_reports_protected()
    {
        await using var host = await TestHost.StartAsync();
        var server = TestData.Server("dk-cph-2", "DK", "Denmark", "Copenhagen");
        var item = await host.Ui.Get(() => host.Servers.AllItems.First(i => i.Id == "dk-cph-2"));

        await host.Daemon.PushStateAsync(TestData.State("connecting", server: server));
        await host.WaitFor(() => item.IsCurrent, "current marker");
        Assert.Equal("Connecting", await host.Ui.Get(() => item.CurrentText));
        Assert.Equal(ColorToken.Warning, await host.Ui.Get(() => item.CurrentColor));

        await host.Daemon.PushStateAsync(TestData.State("connected", isProtected: false, server: server));
        await host.WaitFor(() => item.CurrentText == "Verifying connection", "verifying marker");

        await host.Daemon.PushStateAsync(TestData.State("connected", isProtected: true, server: server, since: "2026-12-04T11:00:00Z"));
        await host.WaitFor(() => item.CurrentText == "Connected", "connected marker");
        Assert.Equal(ColorToken.Success, await host.Ui.Get(() => item.CurrentColor));

        await host.Daemon.PushStateAsync(TestData.State("disconnected", loggedIn: true));
        await host.WaitFor(() => !item.IsCurrent, "marker cleared");
        Assert.Equal("", await host.Ui.Get(() => item.CurrentText));
    }

    [Fact]
    public async Task Favourite_toggle_is_sent_and_shown_at_once()
    {
        await using var host = await TestHost.StartAsync();
        var item = await host.Ui.Get(() => host.Servers.AllItems.First(i => i.Id == "se-sto-1"));
        await host.Ui.Run(() => item.ToggleFavoriteCommand.ExecuteAsync(null));

        Assert.Equal("{\"server_id\":\"se-sto-1\",\"favorite\":true}", host.Daemon.RequestsFor("favorite").Single().Params!.ToJsonString());
        await host.WaitFor(() => host.Servers.Groups.Count > 0 && host.Servers.Groups[0].IsFavorites, "favourites group");
        Assert.Equal("se-sto-1", await host.Ui.Get(() => host.Servers.Groups[0].Items.Single().Id));
    }

    [Fact]
    public async Task Failed_favourite_toggle_is_undone_and_explained()
    {
        await using var host = await TestHost.StartAsync();
        host.Daemon.Fail("favorite", "unavailable", "API unreachable");
        var item = await host.Ui.Get(() => host.Servers.AllItems.First(i => i.Id == "se-sto-1"));
        await host.Ui.Run(() => item.ToggleFavoriteCommand.ExecuteAsync(null));

        Assert.False(await host.Ui.Get(() => item.IsFavorite));
        Assert.Equal("The NOVER servers cannot be reached. Check your internet connection.", await host.Ui.Get(() => host.Servers.ErrorMessage));
        Assert.DoesNotContain(await Groups(host), g => g.Key == "favorites");
    }

    [Fact]
    public async Task Refresh_asks_noverd_to_fetch_from_the_api()
    {
        await using var host = await TestHost.StartAsync();
        await host.Ui.Run(() => host.Servers.RefreshCommand.ExecuteAsync(null));
        Assert.Contains(host.Daemon.RequestsFor("servers"), r => r.Params!["refresh"]!.GetValue<bool>());
        Assert.False(await host.Ui.Get(() => host.Servers.IsRefreshing));
    }

    [Fact]
    public async Task Map_view_shows_placed_servers_and_a_click_connects_to_the_best_one_there()
    {
        var daemon = new FakeDaemon
        {
            Servers = new System.Text.Json.Nodes.JsonArray
            {
                TestData.Server("dk-cph-1", "DK", "Denmark", "Copenhagen", latency: 30, latitude: 55.68, longitude: 12.57),
                TestData.Server("dk-cph-2", "DK", "Denmark", "Copenhagen", latency: 9, latitude: 55.68, longitude: 12.57),
                TestData.Server("de-fra-1", "DE", "Germany", "Frankfurt", status: "maintenance", latitude: 50.11, longitude: 8.68),
            },
        };
        await using var host = await TestHost.StartAsync(daemon);
        Assert.True(await host.Ui.Get(() => host.Servers.ShowList));
        await host.Ui.Run(() => host.Servers.ShowMapViewCommand.Execute(null));
        Assert.True(await host.Ui.Get(() => host.Servers.ShowMap));
        Assert.False(await host.Ui.Get(() => host.Servers.ShowList));

        await host.WaitFor(() => host.Servers.Map.Markers.Count == 2, "two places");
        Assert.False(await host.Ui.Get(() => host.Servers.Map.HasNote));
        var cph = await host.Ui.Get(() => host.Servers.Map.Markers.Single(m => m.Title == "Copenhagen, Denmark"));
        var fra = await host.Ui.Get(() => host.Servers.Map.Markers.Single(m => m.Title == "Frankfurt, Germany"));
        Assert.Equal("dk-cph-2", cph.ConnectServerId);
        Assert.Null(fra.ConnectServerId);

        await host.Ui.Run(() => host.Servers.Map.ConnectCommand.ExecuteAsync(cph.ConnectServerId));
        Assert.Equal("{\"server_id\":\"dk-cph-2\"}", host.Daemon.RequestsFor("connect").Single().Params!.ToJsonString());
    }

    [Fact]
    public async Task Map_says_so_when_no_location_was_entered()
    {
        await using var host = await TestHost.StartAsync();
        await host.WaitFor(() => host.Servers.Map.HasNote, "note");
        Assert.Empty(await host.Ui.Get(() => host.Servers.Map.Markers));
        Assert.Equal("No server locations have been entered yet, so no server is shown on the map.", await host.Ui.Get(() => host.Servers.Map.NoteText));
    }
}
