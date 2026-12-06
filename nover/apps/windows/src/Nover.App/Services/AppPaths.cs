namespace Nover.App.Services;

/// <summary>Where the app keeps its own files (never anything of noverd's).</summary>
internal static class AppPaths
{
    /// <summary>%LOCALAPPDATA%\NOVER</summary>
    public static string DataDirectory { get; } = Path.Combine(
        Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData, Environment.SpecialFolderOption.Create),
        "NOVER");

    public static string LogDirectory { get; } = Path.Combine(DataDirectory, "Logs");

    public static string AppSettingsFile { get; } = Path.Combine(DataDirectory, "app-settings.json");

    public static string AssetPath(string fileName) => Path.Combine(AppContext.BaseDirectory, "Assets", fileName);

    /// <summary>noverd.exe installed next to the app (installer layout), or null when running elsewhere.</summary>
    public static string? InstalledServiceExecutable
    {
        get
        {
            var path = Path.Combine(AppContext.BaseDirectory, "noverd.exe");
            return File.Exists(path) ? path : null;
        }
    }
}
