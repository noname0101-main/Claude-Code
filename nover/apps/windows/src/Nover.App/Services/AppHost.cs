using System.Globalization;
using Microsoft.UI.Dispatching;
using Nover.Core.Ipc;
using Nover.Core.Localization;
using Nover.Core.Services;
using Nover.Core.ViewModels;

namespace Nover.App.Services;

/// <summary>
/// Composition root: wires Nover.Core (IPC client, session, view models) to the
/// Windows implementations of its abstractions. Created once on the UI thread.
/// </summary>
internal sealed class AppHost
{
    /// <param name="transport">The connection to noverd; null for its named pipe (only the screenshot build passes another).</param>
    public AppHost(DispatcherQueue queue, FileLog log, Action quit, IIpcTransport? transport = null)
    {
        Log = log;
        Dispatcher = new WinUiDispatcher(queue, log);
        SettingsStore = new JsonFileAppSettingsStore(AppPaths.AppSettingsFile, log);

        // The language is fixed for the lifetime of the process (Settings → Language asks for a restart).
        var language = ReswLocalizer.ResolveLanguage(SettingsStore.Load().Language, CultureInfo.CurrentUICulture);
#if NOVER_SCREENSHOTS
        if (Program.Options.ScreenshotLanguage is { } forced)
        {
            language = ReswLocalizer.ResolveLanguage(forced, CultureInfo.InvariantCulture);
        }
#endif
        Localizer = new ReswLocalizer(language, log);

        Lifecycle = new AppLifecycle(quit, log);
        Startup = new RegistryStartupRegistration(log);
        Dialogs = new ContentDialogService();
        Picker = new PathPicker();
        Notifications = new AppNotificationService(log);

        transport ??= new NamedPipeTransport(expectedServerImagePath: AppPaths.InstalledServiceExecutable);
        Client = new NoverDaemonClient(transport, new DaemonClientOptions { ClientVersion = Lifecycle.AppVersion }, log);
        Session = new NoverSession(Client, Dispatcher, log);
        Connection = new ConnectionController(Session, Localizer, log);

        Dashboard = new DashboardViewModel(Session, Connection, Localizer, Dispatcher);
        Servers = new ServersViewModel(Session, Connection, Localizer, log: log);
        Account = new AccountViewModel(Session, Localizer, Dialogs, log);
        Settings = new SettingsViewModel(Session, Localizer, SettingsStore, Startup, Lifecycle, log, Picker);
        Login = new LoginViewModel(Session, Localizer, log);
        Register = new RegisterViewModel(Session, Localizer, log);
        PasswordReset = new PasswordResetViewModel(Session, Localizer, log);
        Shell = new ShellViewModel(Session, Connection, Localizer, Dashboard, Servers, Account, Settings, Login, Register, PasswordReset);
        Coordinator = new NotificationCoordinator(Session, Connection, Notifications, () => Settings.AppSettings.Notifications, Localizer, log);
    }

    public FileLog Log { get; }

    public WinUiDispatcher Dispatcher { get; }

    public JsonFileAppSettingsStore SettingsStore { get; }

    public ReswLocalizer Localizer { get; }

    public AppLifecycle Lifecycle { get; }

    public RegistryStartupRegistration Startup { get; }

    public ContentDialogService Dialogs { get; }

    public PathPicker Picker { get; }

    public AppNotificationService Notifications { get; }

    public NoverDaemonClient Client { get; }

    public NoverSession Session { get; }

    public ConnectionController Connection { get; }

    public DashboardViewModel Dashboard { get; }

    public ServersViewModel Servers { get; }

    public AccountViewModel Account { get; }

    public SettingsViewModel Settings { get; }

    public LoginViewModel Login { get; }

    public RegisterViewModel Register { get; }

    public PasswordResetViewModel PasswordReset { get; }

    public ShellViewModel Shell { get; }

    public NotificationCoordinator Coordinator { get; }

    /// <summary>Connects to noverd (and keeps reconnecting while the app runs).</summary>
    public void Start() => Session.Start();

    /// <summary>Stops timers and closes the pipe. The tunnel itself stays with noverd.</summary>
    public void Shutdown()
    {
        Dashboard.Dispose();
        _ = Client.DisposeAsync().AsTask();
    }
}
