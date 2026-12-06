using System.Globalization;
using Nover.Core.Abstractions;

namespace Nover.App.Services;

/// <summary>
/// Small rolling diagnostics log in %LOCALAPPDATA%\NOVER\Logs\app.log.
/// Only messages written by the app (method names, states, error codes) and
/// exception types are recorded; exception messages are not, because they can
/// echo user input. Nothing is ever sent anywhere.
/// </summary>
internal sealed class FileLog : IAppLog
{
    private const long MaxBytes = 1024 * 1024;
    private readonly object _gate = new();
    private readonly string _path;
    private readonly string _previousPath;

    public FileLog(string directory)
    {
        _path = Path.Combine(directory, "app.log");
        _previousPath = Path.Combine(directory, "app.1.log");
        try
        {
            Directory.CreateDirectory(directory);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            // Logging is best effort.
        }
    }

    public void Info(string message) => Write("INFO ", message, null, includeStack: false);

    public void Warn(string message, Exception? exception = null) => Write("WARN ", message, exception, includeStack: false);

    public void Error(string message, Exception? exception = null) => Write("ERROR", message, exception, includeStack: true);

    private void Write(string level, string message, Exception? exception, bool includeStack)
    {
        var line = string.Create(CultureInfo.InvariantCulture, $"{DateTimeOffset.UtcNow:yyyy-MM-dd HH:mm:ss.fff}Z {level} {message}");
        if (exception is not null)
        {
            line += string.Create(CultureInfo.InvariantCulture, $" [{exception.GetType().FullName}, 0x{exception.HResult:X8}]");
            if (includeStack && exception.StackTrace is { } stack)
            {
                line += Environment.NewLine + stack;
            }
        }

        lock (_gate)
        {
            try
            {
                var info = new FileInfo(_path);
                if (info.Exists && info.Length > MaxBytes)
                {
                    File.Move(_path, _previousPath, overwrite: true);
                }

                File.AppendAllText(_path, line + Environment.NewLine);
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
            {
                // Logging is best effort.
            }
        }
    }
}
