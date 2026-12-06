using Microsoft.Extensions.Time.Testing;
using Nover.Core.Localization;
using Nover.Core.Services;
using Nover.Core.ViewModels;

namespace Nover.Core.Tests.Fakes;

/// <summary>
/// The whole Core stack (daemon client, session, controller, view models) wired
/// to a <see cref="FakeDaemon"/>, with an inline dispatcher and English strings.
/// </summary>
public sealed class TestHost : IAsyncDisposable
{
    private TestHost(FakeDaemon daemon, FakeTimeProvider? clock, TestUiThread ui)
    {
        Ui = ui;
        Daemon = daemon;
        Clock = clock ?? new FakeTimeProvider(new DateTimeOffset(2026, 12, 4, 12, 0, 0, TimeSpan.Zero));
        Log = new CaptureLog();
        Loc = new ReswLocalizer(ReswLocalizer.English, Log);
        Client = new NoverDaemonClient(daemon, new DaemonClientOptions
        {
            ClientVersion = "1.0.0",
            InitialBackoff = TimeSpan.FromMilliseconds(20),
            MaxBackoff = TimeSpan.FromMilliseconds(100),
            RequestTimeout = TimeSpan.FromSeconds(5),
            ApiRequestTimeout = TimeSpan.FromSeconds(5),
            HelloTimeout = TimeSpan.FromSeconds(5),
        }, Log);
        Session = new NoverSession(Client, Ui, Log);
        Connection = new ConnectionController(Session, Loc, Log);
        Dialogs = new FakeDialogs();
        Startup = new FakeStartup();
        AppSettings = new MemoryAppSettingsStore();
        Lifecycle = new FakeLifecycle();
        Notifications = new FakeNotifications();
        Dashboard = new DashboardViewModel(Session, Connection, Loc, Ui, Clock);
        Servers = new ServersViewModel(Session, Connection, Loc, Clock, Log);
        Account = new AccountViewModel(Session, Loc, Dialogs, Log);
        Picker = new FakePathPicker();
        Settings = new SettingsViewModel(Session, Loc, AppSettings, Startup, Lifecycle, Log, Picker);
        Login = new LoginViewModel(Session, Loc, Log);
        Register = new RegisterViewModel(Session, Loc, Log);
        PasswordReset = new PasswordResetViewModel(Session, Loc, Log);
        Shell = new ShellViewModel(Session, Connection, Loc, Dashboard, Servers, Account, Settings, Login, Register, PasswordReset);
        Coordinator = new NotificationCoordinator(Session, Connection, Notifications, () => AppSettings.Stored.Notifications, Loc, Log);
    }

    /// <summary>The single thread all view models live on.</summary>
    public TestUiThread Ui { get; }

    public FakeDaemon Daemon { get; }

    public FakeTimeProvider Clock { get; }

    public CaptureLog Log { get; }

    public ReswLocalizer Loc { get; }

    public NoverDaemonClient Client { get; }

    public NoverSession Session { get; }

    public ConnectionController Connection { get; }

    public FakeDialogs Dialogs { get; }

    public FakeStartup Startup { get; }

    public MemoryAppSettingsStore AppSettings { get; }

    public FakeLifecycle Lifecycle { get; }

    public FakePathPicker Picker { get; }

    public FakeNotifications Notifications { get; }

    public DashboardViewModel Dashboard { get; }

    public ServersViewModel Servers { get; }

    public AccountViewModel Account { get; }

    public SettingsViewModel Settings { get; }

    public LoginViewModel Login { get; }

    public RegisterViewModel Register { get; }

    public PasswordResetViewModel PasswordReset { get; }

    public ShellViewModel Shell { get; }

    public NotificationCoordinator Coordinator { get; }

    /// <summary>Creates the stack and waits until the session is Ready (unless the daemon is not running).</summary>
    public static async Task<TestHost> StartAsync(FakeDaemon? daemon = null, bool waitReady = true, FakeTimeProvider? clock = null)
    {
        var ui = new TestUiThread();
        var fake = daemon ?? new FakeDaemon();
        var host = await ui.Get(() => new TestHost(fake, clock, ui));
        host.Session.Start();
        if (waitReady)
        {
            await host.WaitFor(() => host.Session.ServiceStatus == ServiceStatus.Ready, "session ready");
            if (await ui.Get(() => host.Session.State.LoggedIn))
            {
                await host.WaitFor(() => host.Session.Servers.Count > 0 && host.Session.Account is not null, "signed-in data loaded");
            }
        }

        return host;
    }

    /// <summary>Polls a condition on the UI thread until it holds.</summary>
    public async Task WaitFor(Func<bool> condition, string what, TimeSpan? timeout = null)
    {
        var deadline = DateTime.UtcNow + (timeout ?? TimeSpan.FromSeconds(5));
        while (!await Ui.Get(condition))
        {
            if (DateTime.UtcNow > deadline)
            {
                throw new TimeoutException($"Timed out waiting for: {what}");
            }

            await Task.Delay(10);
        }
    }

    public async ValueTask DisposeAsync()
    {
        await Ui.Run(() => Dashboard.Dispose());
        await Client.DisposeAsync();
        await Daemon.DisposeAsync();
        Assert.Empty(Ui.Errors);
        Ui.Dispose();
    }
}

public static class Eventually
{
    public static async Task True(Func<bool> condition, string what, TimeSpan? timeout = null)
    {
        var deadline = DateTime.UtcNow + (timeout ?? TimeSpan.FromSeconds(5));
        while (!condition())
        {
            if (DateTime.UtcNow > deadline)
            {
                throw new TimeoutException($"Timed out waiting for: {what}");
            }

            await Task.Delay(10);
        }
    }
}
