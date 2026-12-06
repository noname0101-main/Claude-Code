using System.ComponentModel;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Nover.App.Helpers;
using Nover.App.Interop;
using Nover.App.Services;
using Nover.Core.Localization;
using Nover.Core.ViewModels;

namespace Nover.App;

/// <summary>
/// Application lifetime: window, tray icon, close-to-tray, notifications.
/// All NOVER logic lives in Nover.Core; this class only connects the pieces.
/// </summary>
public partial class App : Application
{
    private const int MinWindowWidth = 820;
    private const int MinWindowHeight = 600;

    private static App? _current;
    private readonly FileLog _log;
    private DispatcherQueue? _queue;
    private AppHost? _host;
    private MainWindow? _window;
    private WindowMessageHook? _hook;
    private TrayIcon? _tray;
    private bool _quitting;
    private bool _trayHintShown;

    public App()
    {
        _current = this;
        _log = new FileLog(AppPaths.LogDirectory);
        InitializeComponent();
        UnhandledException += OnUnhandledException;
        AppDomain.CurrentDomain.UnhandledException += (_, e) =>
        {
            if (e.ExceptionObject is Exception ex)
            {
                _log.Error("Unhandled exception.", ex);
            }
        };
        TaskScheduler.UnobservedTaskException += (_, e) =>
        {
            _log.Warn("Unobserved task exception.", e.Exception);
            e.SetObserved();
        };
    }

    /// <summary>Another launch (Start menu, shortcut, notification click) was redirected here.</summary>
    internal static void OnActivatedFromAnotherLaunch()
    {
        var app = _current;
        app?._queue?.TryEnqueue(app.ShowWindow);
    }

    protected override void OnLaunched(LaunchActivatedEventArgs args)
    {
        var queue = DispatcherQueue.GetForCurrentThread();
        _queue = queue;
        _log.Info($"NOVER app starting{(Program.Options.AutoStart ? " (with Windows)" : "")}.");

#if NOVER_SCREENSHOTS
        var fake = Program.Options.ScreenshotDirectory is null ? null : Screenshots.ScreenshotRunner.CreateDaemon();
        var host = new AppHost(queue, _log, Quit, fake);
#else
        var host = new AppHost(queue, _log, Quit);
#endif
        _host = host;
        Loc.Localizer = host.Localizer;

        var window = new MainWindow(host.Shell);
        _window = window;
        window.AppWindow.Closing += OnWindowClosing;
        host.Dialogs.RootProvider = () => window.AppWindow.IsVisible ? window.Content?.XamlRoot : null;
        host.Picker.WindowProvider = () => window.Handle;

        host.Notifications.Invoked += (_, _) => queue.TryEnqueue(ShowWindow);
        host.Notifications.Initialize();

        DarkMenus.Enable(_log);
        _hook = new WindowMessageHook(window.Handle, _log) { MinWidth = MinWindowWidth, MinHeight = MinWindowHeight };
        _tray = new TrayIcon(window.Handle, AppPaths.AssetPath("nover.ico"), action => queue.TryEnqueue(() => action()), _log);
        _tray.OpenRequested += (_, _) => ShowWindow();
        _tray.MenuProvider = BuildTrayMenu;
        _tray.SetToolTip(host.Shell.TrayToolTip);
        _hook.Add(_tray);
        _tray.Show();

        host.Shell.PropertyChanged += OnShellPropertyChanged;
        host.Shell.ShowWindowRequested += (_, _) => ShowWindow();
        host.Startup.RepairIfEnabled();
        host.Start();

        // "Start minimised" applies to the start with Windows, and only if the tray icon exists.
        var startInTray = Program.Options.AutoStart && host.Settings.AppSettings.StartMinimized && _tray.IsVisible;
        if (!startInTray)
        {
            ShowWindow();
        }

#if NOVER_SCREENSHOTS
        if (fake is not null)
        {
            window.AppWindow.Resize(new Windows.Graphics.SizeInt32(1040, 720));
            _ = Screenshots.ScreenshotRunner.RunAsync(window, host, fake, Program.Options.ScreenshotDirectory!, Quit);
        }
#endif
    }

    private void OnShellPropertyChanged(object? sender, PropertyChangedEventArgs e)
    {
        if (e.PropertyName == nameof(ShellViewModel.TrayToolTip) && _host is not null)
        {
            _tray?.SetToolTip(_host.Shell.TrayToolTip);
        }
    }

    private IReadOnlyList<TrayMenuItem> BuildTrayMenu()
    {
        if (_host is null)
        {
            return Array.Empty<TrayMenuItem>();
        }

        var shell = _host.Shell;
        return new[]
        {
            TrayMenuItem.Label(shell.TrayStatusText),
            TrayMenuItem.Separator,
            new TrayMenuItem(Loc.Get(S.Tray_Connect), shell.CanTrayConnect, () => shell.TrayConnectCommand.Execute(null)),
            new TrayMenuItem(Loc.Get(S.Tray_Disconnect), shell.CanTrayDisconnect, () => shell.TrayDisconnectCommand.Execute(null)),
            TrayMenuItem.Separator,
            new TrayMenuItem(Loc.Get(S.Tray_Open), true, ShowWindow, IsDefault: true),
            new TrayMenuItem(Loc.Get(S.Tray_Quit), true, Quit),
        };
    }

    private void ShowWindow()
    {
        if (_window is null || _quitting)
        {
            return;
        }

        _window.ShowAndActivate();
        if (_host?.Shell.IsDashboardSelected == true)
        {
            _host.Dashboard.Activate();
        }
    }

    private void HideWindow()
    {
        if (_window is null)
        {
            return;
        }

        _window.AppWindow.Hide();
        _host?.Dashboard.Deactivate();

        if (!_trayHintShown && _host is not null && _host.Settings.AppSettings.Notifications)
        {
            _trayHintShown = true;
            _host.Notifications.ShowHint(Loc.Get(S.Tray_StillRunningTitle), Loc.Get(S.Tray_StillRunningBody));
        }
    }

    /// <summary>The close button hides the window to the tray; Quit (tray menu) really exits.</summary>
    private void OnWindowClosing(AppWindow sender, AppWindowClosingEventArgs args)
    {
        if (_quitting)
        {
            return;
        }

        if (_tray?.IsVisible == true)
        {
            args.Cancel = true;
            HideWindow();
        }
        else
        {
            // Without a tray icon there would be no way back to a hidden window.
            args.Cancel = true;
            Quit();
        }
    }

    /// <summary>Closes the app. The connection is managed by noverd and is not changed.</summary>
    private void Quit()
    {
        if (_quitting)
        {
            return;
        }

        _quitting = true;
        _log.Info("Quitting the app (the NOVER service keeps the connection as it is).");
        _tray?.Dispose();
        _tray = null;
        try
        {
            _host?.Shutdown();
        }
        catch (Exception ex)
        {
            _log.Warn("Shutdown was not clean.", ex);
        }

        _hook?.Dispose();
        _window?.Close();
        Exit();
    }

    private void OnUnhandledException(object sender, Microsoft.UI.Xaml.UnhandledExceptionEventArgs e)
    {
        _log.Error("Unhandled UI exception.", e.Exception);
        // Keep the tray app alive; the state shown always comes from noverd.
        e.Handled = true;
    }
}
