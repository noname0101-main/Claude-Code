using System.Globalization;

namespace Nover.App.Services;

/// <summary>Command-line switches of Nover.exe.</summary>
internal sealed record StartupOptions
{
    /// <summary>Started from the Run key at sign-in (may stay in the tray).</summary>
    public const string AutoStartSwitch = "--autostart";

    /// <summary>Installer: turn "Start with Windows" on for the user who installs, then exit.</summary>
    public const string EnableStartupSwitch = "--enable-startup";

    /// <summary>Uninstaller: remove the start-up entry and the notification registration, then exit.</summary>
    public const string UninstallCleanupSwitch = "--uninstall-cleanup";

    /// <summary>Restart after a language change: wait for the given process to exit first.</summary>
    public const string RestartAfterSwitch = "--restart-after";

    public static StartupOptions Default { get; } = new();

    public bool AutoStart { get; init; }

    public bool EnableStartup { get; init; }

    public bool UninstallCleanup { get; init; }

    public int? RestartAfterProcessId { get; init; }

#if NOVER_SCREENSHOTS
    /// <summary>Screenshot build only: "--screenshots DIR [--screenshot-language en|da]".</summary>
    public const string ScreenshotsSwitch = "--screenshots";

    public const string ScreenshotLanguageSwitch = "--screenshot-language";

    public string? ScreenshotDirectory { get; init; }

    public string? ScreenshotLanguage { get; init; }
#endif

    public bool IsMaintenance => EnableStartup || UninstallCleanup;

    public static StartupOptions Parse(IReadOnlyList<string> args)
    {
        var options = new StartupOptions();
        for (var i = 0; i < args.Count; i++)
        {
            var arg = args[i];
            if (Is(arg, AutoStartSwitch))
            {
                options = options with { AutoStart = true };
            }
            else if (Is(arg, EnableStartupSwitch))
            {
                options = options with { EnableStartup = true };
            }
            else if (Is(arg, UninstallCleanupSwitch))
            {
                options = options with { UninstallCleanup = true };
            }
            else if (Is(arg, RestartAfterSwitch) && i + 1 < args.Count &&
                     int.TryParse(args[i + 1], NumberStyles.None, CultureInfo.InvariantCulture, out var pid))
            {
                options = options with { RestartAfterProcessId = pid };
                i++;
            }
#if NOVER_SCREENSHOTS
            else if (Is(arg, ScreenshotsSwitch) && i + 1 < args.Count)
            {
                options = options with { ScreenshotDirectory = Path.GetFullPath(args[++i]) };
            }
            else if (Is(arg, ScreenshotLanguageSwitch) && i + 1 < args.Count)
            {
                options = options with { ScreenshotLanguage = args[++i] };
            }
#endif
        }

        return options;
    }

    private static bool Is(string arg, string name) => string.Equals(arg, name, StringComparison.OrdinalIgnoreCase);
}
