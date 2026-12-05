using System.Diagnostics;
using System.Runtime.InteropServices;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.Windows.AppLifecycle;
using Nover.App.Interop;
using Nover.App.Services;

namespace Nover.App;

/// <summary>
/// Entry point (replaces the XAML-generated Main, see DISABLE_XAML_GENERATED_MAIN):
/// handles the installer's maintenance switches, keeps a single instance and
/// forwards a second launch to the running one, which then shows its window.
/// </summary>
public static class Program
{
    private const string InstanceKey = "NOVER.WindowsApp.Main";

    internal static StartupOptions Options { get; private set; } = StartupOptions.Default;

    [STAThread]
    private static int Main(string[] args)
    {
        Options = StartupOptions.Parse(args);
        if (Options.IsMaintenance)
        {
            return RunMaintenance(Options);
        }

        if (Options.RestartAfterProcessId is { } previous)
        {
            WaitForExit(previous);
        }

        XamlCheckProcessRequirements();
        WinRT.ComWrappersSupport.InitializeComWrappers();

        if (RedirectToRunningInstance())
        {
            return 0;
        }

        Application.Start(callbackParams =>
        {
            var context = new DispatcherQueueSynchronizationContext(DispatcherQueue.GetForCurrentThread());
            SynchronizationContext.SetSynchronizationContext(context);
            _ = new App();
        });
        return 0;
    }

    /// <summary>Runs without UI for the installer and uninstaller.</summary>
    private static int RunMaintenance(StartupOptions options)
    {
        var log = new FileLog(AppPaths.LogDirectory);
        try
        {
            var startup = new RegistryStartupRegistration(log);
            if (options.EnableStartup)
            {
                startup.SetEnabled(true);
            }

            if (options.UninstallCleanup)
            {
                startup.SetEnabled(false);
                AppNotificationService.UnregisterAll(log);
            }

            return 0;
        }
        catch (Exception ex)
        {
            log.Error("Maintenance task failed.", ex);
            return 1;
        }
    }

    private static void WaitForExit(int processId)
    {
        try
        {
            using var process = Process.GetProcessById(processId);
            process.WaitForExit(10_000);
        }
        catch (Exception ex) when (ex is ArgumentException or InvalidOperationException or System.ComponentModel.Win32Exception)
        {
            // Already gone.
        }
    }

    /// <summary>
    /// Returns true when another NOVER window is already running; the launch is
    /// then handed to it (it comes to the front) and this process ends.
    /// </summary>
    private static bool RedirectToRunningInstance()
    {
        AppInstance main;
        try
        {
            main = AppInstance.FindOrRegisterForKey(InstanceKey);
        }
        catch (Exception)
        {
            return false; // Single-instancing unavailable: run anyway.
        }

        if (main.IsCurrent)
        {
            main.Activated += (_, _) => App.OnActivatedFromAnotherLaunch();
            return false;
        }

        // A second copy started by the Run key has nothing to show.
        if (Options.AutoStart)
        {
            return true;
        }

        try
        {
            var activation = AppInstance.GetCurrent().GetActivatedEventArgs();
            NativeMethods.AllowSetForegroundWindow(main.ProcessId);

            // Redirecting must not block the STA thread: wait with CoWaitForMultipleObjects.
            var done = NativeMethods.CreateEventW(IntPtr.Zero, true, false, null);
            Task.Run(() =>
            {
                try
                {
                    main.RedirectActivationToAsync(activation).AsTask().Wait(TimeSpan.FromSeconds(10));
                }
                catch (Exception)
                {
                    // The running instance may be closing; nothing else to do.
                }
                finally
                {
                    NativeMethods.SetEvent(done);
                }
            });
            NativeMethods.CoWaitForMultipleObjects(0, 15_000, 1, new[] { done }, out _);
            NativeMethods.CloseHandle(done);
        }
        catch (Exception ex) when (ex is COMException or InvalidOperationException)
        {
            // Fall through: the other instance keeps running either way.
        }

        return true;
    }

    [DllImport("Microsoft.ui.xaml.dll")]
    private static extern void XamlCheckProcessRequirements();
}
