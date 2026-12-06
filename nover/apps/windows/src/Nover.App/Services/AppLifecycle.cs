using System.ComponentModel;
using System.Diagnostics;
using System.Globalization;
using System.Reflection;
using Nover.Core.Abstractions;

namespace Nover.App.Services;

/// <summary>Version and restart (after a language change).</summary>
internal sealed class AppLifecycle : IAppLifecycle
{
    private readonly Action _quit;
    private readonly IAppLog _log;

    public AppLifecycle(Action quit, IAppLog log)
    {
        _quit = quit;
        _log = log;
        AppVersion = ReadVersion();
    }

    public string AppVersion { get; }

    public bool TryRestart()
    {
        var exe = Environment.ProcessPath;
        if (string.IsNullOrEmpty(exe))
        {
            return false;
        }

        try
        {
            var start = new ProcessStartInfo(exe) { UseShellExecute = false };
            // The new instance waits for this one to exit; otherwise single-instancing
            // would hand it straight back to this process.
            start.ArgumentList.Add(StartupOptions.RestartAfterSwitch);
            start.ArgumentList.Add(Environment.ProcessId.ToString(CultureInfo.InvariantCulture));
            using var process = Process.Start(start);
            if (process is null)
            {
                return false;
            }
        }
        catch (Exception ex) when (ex is Win32Exception or InvalidOperationException)
        {
            _log.Warn("Restart failed.", ex);
            return false;
        }

        _log.Info("Restarting.");
        _quit();
        return true;
    }

    private static string ReadVersion()
    {
        var assembly = Assembly.GetEntryAssembly() ?? typeof(AppLifecycle).Assembly;
        var informational = assembly.GetCustomAttribute<AssemblyInformationalVersionAttribute>()?.InformationalVersion;
        if (!string.IsNullOrWhiteSpace(informational))
        {
            var plus = informational.IndexOf('+', StringComparison.Ordinal);
            return plus > 0 ? informational[..plus] : informational;
        }

        var version = assembly.GetName().Version;
        return version is null ? "0.1.0" : $"{version.Major}.{version.Minor}.{version.Build}";
    }
}
