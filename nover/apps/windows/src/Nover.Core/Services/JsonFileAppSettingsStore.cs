using System.Text.Json;
using System.Text.Json.Serialization;
using Nover.Core.Abstractions;

namespace Nover.Core.Services;

/// <summary>Stores <see cref="AppSettings"/> as a small JSON file (on Windows: %LOCALAPPDATA%\NOVER\app-settings.json).</summary>
public sealed class JsonFileAppSettingsStore : IAppSettingsStore
{
    private readonly string _path;
    private readonly IAppLog _log;
    private readonly object _gate = new();

    public JsonFileAppSettingsStore(string path, IAppLog? log = null)
    {
        _path = path;
        _log = log ?? NullLog.Instance;
    }

    public AppSettings Load()
    {
        lock (_gate)
        {
            try
            {
                if (!File.Exists(_path))
                {
                    return new AppSettings();
                }

                var json = File.ReadAllText(_path);
                var stored = JsonSerializer.Deserialize(json, AppSettingsJsonContext.Default.StoredAppSettings);
                if (stored is null)
                {
                    return new AppSettings();
                }

                return new AppSettings
                {
                    StartMinimized = stored.StartMinimized ?? true,
                    Notifications = stored.Notifications ?? true,
                    Language = stored.Language is LanguageCodes.English or LanguageCodes.Danish or LanguageCodes.System
                        ? stored.Language
                        : LanguageCodes.System,
                };
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or JsonException)
            {
                _log.Warn("App settings could not be read; using defaults.", ex);
                return new AppSettings();
            }
        }
    }

    public void Save(AppSettings settings)
    {
        lock (_gate)
        {
            var dir = Path.GetDirectoryName(_path);
            if (!string.IsNullOrEmpty(dir))
            {
                Directory.CreateDirectory(dir);
            }

            var stored = new StoredAppSettings
            {
                StartMinimized = settings.StartMinimized,
                Notifications = settings.Notifications,
                Language = settings.Language,
            };
            var tmp = _path + ".tmp";
            File.WriteAllText(tmp, JsonSerializer.Serialize(stored, AppSettingsJsonContext.Default.StoredAppSettings));
            File.Move(tmp, _path, overwrite: true);
        }
    }
}

internal sealed class StoredAppSettings
{
    [JsonPropertyName("start_minimized")] public bool? StartMinimized { get; set; }
    [JsonPropertyName("notifications")] public bool? Notifications { get; set; }
    [JsonPropertyName("language")] public string? Language { get; set; }
}

[JsonSourceGenerationOptions(WriteIndented = true)]
[JsonSerializable(typeof(StoredAppSettings))]
internal sealed partial class AppSettingsJsonContext : JsonSerializerContext
{
}
