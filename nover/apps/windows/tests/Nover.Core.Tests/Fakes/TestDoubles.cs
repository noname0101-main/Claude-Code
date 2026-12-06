using System.Collections.Concurrent;
using Nover.Core.Abstractions;

namespace Nover.Core.Tests.Fakes;

public sealed class CaptureLog : IAppLog
{
    private readonly ConcurrentQueue<string> _lines = new();

    public IReadOnlyList<string> Lines => _lines.ToList();

    public string All => string.Join("\n", _lines);

    public void Info(string message) => _lines.Enqueue("INFO " + message);

    public void Warn(string message, Exception? exception = null) =>
        _lines.Enqueue("WARN " + message + (exception is null ? "" : " | " + exception));

    public void Error(string message, Exception? exception = null) =>
        _lines.Enqueue("ERROR " + message + (exception is null ? "" : " | " + exception));
}

public sealed class FakeDialogs : IDialogService
{
    public bool Answer { get; set; } = true;

    public List<string> Asked { get; } = new();

    public Task<bool> ConfirmAsync(string title, string message, string confirmText, string cancelText)
    {
        Asked.Add(title);
        return Task.FromResult(Answer);
    }
}

/// <summary>A file dialog that returns prepared answers (null = cancelled).</summary>
public sealed class FakePathPicker : IPathPicker
{
    public string? Program { get; set; }

    public string? Folder { get; set; }

    public Exception? Throw { get; set; }

    public int Calls { get; private set; }

    public Task<string?> PickProgramAsync() => Pick(Program);

    public Task<string?> PickFolderAsync() => Pick(Folder);

    private Task<string?> Pick(string? answer)
    {
        Calls++;
        return Throw is null ? Task.FromResult(answer) : Task.FromException<string?>(Throw);
    }
}

public sealed class FakeStartup : IStartupRegistration
{
    public bool IsEnabled { get; private set; }

    public bool Throw { get; set; }

    public void SetEnabled(bool enabled)
    {
        if (Throw)
        {
            throw new UnauthorizedAccessException("denied");
        }

        IsEnabled = enabled;
    }
}

public sealed class MemoryAppSettingsStore : IAppSettingsStore
{
    public AppSettings Stored { get; private set; } = new();

    public int Saves { get; private set; }

    public AppSettings Load() => Stored.Clone();

    public void Save(AppSettings settings)
    {
        Stored = settings.Clone();
        Saves++;
    }
}

public sealed class FakeLifecycle : IAppLifecycle
{
    public string AppVersion => "1.0.0-test";

    public int Restarts { get; private set; }

    public bool TryRestart()
    {
        Restarts++;
        return true;
    }
}

public sealed class FakeNotifications : INotificationService
{
    public List<(string Title, string Body)> Shown { get; } = new();

    public void Show(string title, string body)
    {
        lock (Shown)
        {
            Shown.Add((title, body));
        }
    }
}
