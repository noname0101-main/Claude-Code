using Nover.Core.Abstractions;
using Nover.Core.Localization;
using Nover.Core.Models;
using Nover.Core.Presentation;
using Nover.Core.Services;
using Nover.Core.Tests.Fakes;

namespace Nover.Core.Tests.Services;

public sealed class NotificationPolicyTests
{
    private static DaemonState S(string name, bool isProtected = false, bool loggedIn = true) =>
        new() { StateName = name, Protected = isProtected, LoggedIn = loggedIn };

    [Fact]
    public void Becoming_protected_notifies() =>
        Assert.Equal(StateNotificationKind.Protected, NotificationPolicy.Evaluate(S("connecting"), S("connected", true), false));

    [Fact]
    public void Connected_without_protection_does_not_notify_protected() =>
        Assert.Null(NotificationPolicy.Evaluate(S("connecting"), S("connected", false), false));

    [Fact]
    public void Losing_the_tunnel_notifies() =>
        Assert.Equal(StateNotificationKind.ConnectionLost, NotificationPolicy.Evaluate(S("connected", true), S("reconnecting"), false));

    [Fact]
    public void Failure_notifies_once()
    {
        Assert.Equal(StateNotificationKind.Failed, NotificationPolicy.Evaluate(S("connecting"), S("error"), false));
        Assert.Null(NotificationPolicy.Evaluate(S("error"), S("error"), false));
    }

    [Fact]
    public void Users_own_disconnect_is_silent_but_an_unexpected_one_is_not()
    {
        Assert.Null(NotificationPolicy.Evaluate(S("connected", true), S("disconnected"), userRequestedDisconnect: true));
        Assert.Equal(StateNotificationKind.Disconnected, NotificationPolicy.Evaluate(S("connected", true), S("disconnected"), false));
    }

    [Fact]
    public void Signed_out_states_never_notify() =>
        Assert.Null(NotificationPolicy.Evaluate(S("connected", true), S("disconnected", loggedIn: false), false));

    [Fact]
    public void Built_texts_name_the_server()
    {
        var loc = new ReswLocalizer(ReswLocalizer.English);
        var current = new DaemonState
        {
            StateName = "connected", Protected = true, LoggedIn = true,
            Server = new ServerView { City = "Copenhagen", Country = "Denmark" },
        };
        var n = NotificationPolicy.Build(S("connecting"), current, false, loc)!;
        Assert.Equal("Protected", n.Title);
        Assert.Equal("Connected to Copenhagen, Denmark.", n.Body);
    }

    [Fact]
    public async Task Coordinator_shows_toasts_only_when_enabled()
    {
        await using var host = await TestHost.StartAsync();
        var server = TestData.Server("dk-cph-1", "DK", "Denmark", "Copenhagen");
        await host.Daemon.PushStateAsync(TestData.State("connecting", server: server));
        await host.Daemon.PushStateAsync(TestData.State("connected", isProtected: true, server: server, since: "2026-12-04T11:00:00Z"));
        await host.WaitFor(() => host.Dashboard.IsProtected, "protected");
        await host.Ui.Drain();
        lock (host.Notifications.Shown)
        {
            Assert.Equal(("Protected", "Connected to Copenhagen, Denmark."), Assert.Single(host.Notifications.Shown));
        }

        await host.Ui.Run(() => host.Settings.Notifications = false);
        await host.Daemon.PushStateAsync(TestData.State("reconnecting", server: server));
        await host.WaitFor(() => host.Session.State.Kind == ConnectionState.Reconnecting, "reconnecting");
        await host.Ui.Drain();
        lock (host.Notifications.Shown)
        {
            Assert.Single(host.Notifications.Shown);
        }
    }

    [Fact]
    public async Task Disconnect_pressed_in_the_app_is_not_announced()
    {
        await using var host = await TestHost.StartAsync();
        var server = TestData.Server("dk-cph-1", "DK", "Denmark", "Copenhagen");
        await host.Daemon.PushStateAsync(TestData.State("connected", isProtected: true, server: server, since: "2026-12-04T11:00:00Z"));
        await host.WaitFor(() => host.Dashboard.IsProtected, "protected");
        await host.Ui.Run(() => host.Dashboard.DisconnectCommand.ExecuteAsync(null));
        await host.Daemon.PushStateAsync(TestData.State("disconnecting", server: server));
        await host.Daemon.PushStateAsync(TestData.State("disconnected"));
        await host.WaitFor(() => host.Session.State.Kind == ConnectionState.Disconnected, "disconnected");
        await host.Ui.Drain();
        lock (host.Notifications.Shown)
        {
            Assert.DoesNotContain(host.Notifications.Shown, n => n.Title == "Not protected");
        }
    }
}

public sealed class AppSettingsStoreTests : IDisposable
{
    private readonly string _dir = Path.Combine(Path.GetTempPath(), "nover-tests-" + Guid.NewGuid().ToString("N"));

    public void Dispose()
    {
        if (Directory.Exists(_dir))
        {
            Directory.Delete(_dir, true);
        }
    }

    [Fact]
    public void Defaults_when_no_file_exists()
    {
        var settings = new JsonFileAppSettingsStore(Path.Combine(_dir, "app-settings.json")).Load();
        Assert.True(settings.StartMinimized);
        Assert.True(settings.Notifications);
        Assert.Equal(LanguageCodes.System, settings.Language);
    }

    [Fact]
    public void Round_trip()
    {
        var path = Path.Combine(_dir, "app-settings.json");
        var store = new JsonFileAppSettingsStore(path);
        store.Save(new AppSettings { StartMinimized = false, Notifications = false, Language = LanguageCodes.Danish });
        var loaded = new JsonFileAppSettingsStore(path).Load();
        Assert.False(loaded.StartMinimized);
        Assert.False(loaded.Notifications);
        Assert.Equal(LanguageCodes.Danish, loaded.Language);
    }

    [Fact]
    public void Corrupt_or_unknown_values_fall_back_to_defaults()
    {
        Directory.CreateDirectory(_dir);
        var path = Path.Combine(_dir, "app-settings.json");
        File.WriteAllText(path, "{ not json");
        var log = new CaptureLog();
        Assert.Equal(LanguageCodes.System, new JsonFileAppSettingsStore(path, log).Load().Language);
        Assert.Contains("defaults", log.All);

        File.WriteAllText(path, "{\"language\":\"klingon\",\"notifications\":false}");
        var loaded = new JsonFileAppSettingsStore(path).Load();
        Assert.Equal(LanguageCodes.System, loaded.Language);
        Assert.False(loaded.Notifications);
    }
}
