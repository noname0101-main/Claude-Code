using Microsoft.Win32;
using Nover.Core.Abstractions;

namespace Nover.App.Services;

/// <summary>
/// "Start with Windows": the per-user Run key (no administrator rights needed).
/// The value starts the app with <c>--autostart</c> so it can stay in the tray
/// when "Start minimised" is on.
/// </summary>
internal sealed class RegistryStartupRegistration : IStartupRegistration
{
    private const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
    private const string StartupApprovedKey = @"Software\Microsoft\Windows\CurrentVersion\Explorer\StartupApproved\Run";
    private const string ValueName = "NOVER";

    private readonly IAppLog _log;

    public RegistryStartupRegistration(IAppLog log) => _log = log;

    public bool IsEnabled
    {
        get
        {
            using var run = Registry.CurrentUser.OpenSubKey(RunKey);
            if (run?.GetValue(ValueName) is not string command || command.Length == 0)
            {
                return false;
            }

            // Task Manager's "Startup apps" can switch the entry off without removing it.
            using var approved = Registry.CurrentUser.OpenSubKey(StartupApprovedKey);
            return approved?.GetValue(ValueName) is not byte[] { Length: > 0 } flags || (flags[0] & 1) == 0;
        }
    }

    private static string Command => $"\"{Environment.ProcessPath}\" {StartupOptions.AutoStartSwitch}";

    public void SetEnabled(bool enabled)
    {
        using (var run = Registry.CurrentUser.CreateSubKey(RunKey, writable: true))
        {
            if (enabled)
            {
                run.SetValue(ValueName, Command, RegistryValueKind.String);
            }
            else
            {
                run.DeleteValue(ValueName, throwOnMissingValue: false);
            }
        }

        // Turning it on in NOVER should not be overridden by an old "disabled" mark.
        using var approved = Registry.CurrentUser.OpenSubKey(StartupApprovedKey, writable: true);
        approved?.DeleteValue(ValueName, throwOnMissingValue: false);
        _log.Info(enabled ? "Start with Windows enabled." : "Start with Windows disabled.");
    }

    /// <summary>Keeps an existing entry pointing at this executable (e.g. after reinstalling elsewhere).</summary>
    public void RepairIfEnabled()
    {
        try
        {
            using var run = Registry.CurrentUser.OpenSubKey(RunKey, writable: true);
            if (run?.GetValue(ValueName) is string command && command.Length > 0 &&
                !string.Equals(command, Command, StringComparison.OrdinalIgnoreCase))
            {
                run.SetValue(ValueName, Command, RegistryValueKind.String);
            }
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or System.Security.SecurityException)
        {
            _log.Warn("Could not update the start-up entry.", ex);
        }
    }
}
