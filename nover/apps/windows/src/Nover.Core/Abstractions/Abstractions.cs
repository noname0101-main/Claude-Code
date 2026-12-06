namespace Nover.Core.Abstractions;

/// <summary>Runs work on the UI thread. The WinUI app wraps its DispatcherQueue; tests run inline.</summary>
public interface IUiDispatcher
{
    bool HasThreadAccess { get; }

    void Post(Action action);
}

/// <summary>Runs every action immediately on the calling thread (tests, tools).</summary>
public sealed class InlineDispatcher : IUiDispatcher
{
    public static InlineDispatcher Instance { get; } = new();

    public bool HasThreadAccess => true;

    public void Post(Action action) => action();
}

/// <summary>
/// Minimal diagnostics log. Callers must never pass e-mail addresses, passwords,
/// reset codes, tokens, keys or IP addresses; only method names, states and error codes.
/// </summary>
public interface IAppLog
{
    void Info(string message);

    void Warn(string message, Exception? exception = null);

    void Error(string message, Exception? exception = null);
}

public sealed class NullLog : IAppLog
{
    public static NullLog Instance { get; } = new();

    public void Info(string message) { }

    public void Warn(string message, Exception? exception = null) { }

    public void Error(string message, Exception? exception = null) { }
}

/// <summary>Settings that belong to the app alone (IPC.md: not stored by noverd).</summary>
public sealed class AppSettings
{
    public bool StartMinimized { get; set; } = true;

    public bool Notifications { get; set; } = true;

    /// <summary>"system", "en" or "da".</summary>
    public string Language { get; set; } = LanguageCodes.System;

    public AppSettings Clone() => new() { StartMinimized = StartMinimized, Notifications = Notifications, Language = Language };
}

public static class LanguageCodes
{
    public const string System = "system";
    public const string English = "en";
    public const string Danish = "da";
}

public interface IAppSettingsStore
{
    AppSettings Load();

    void Save(AppSettings settings);
}

/// <summary>"Start with Windows" (HKCU Run key on Windows).</summary>
public interface IStartupRegistration
{
    bool IsEnabled { get; }

    void SetEnabled(bool enabled);
}

public interface INotificationService
{
    void Show(string title, string body);
}

public interface IDialogService
{
    /// <summary>Asks the user to confirm a destructive action. Returns true when confirmed.</summary>
    Task<bool> ConfirmAsync(string title, string message, string confirmText, string cancelText);
}

/// <summary>Lets the user choose a program or a folder (split tunnelling).</summary>
public interface IPathPicker
{
    /// <summary>Returns the full path of the chosen .exe, or null if the user cancelled.</summary>
    Task<string?> PickProgramAsync();

    /// <summary>Returns the full path of the chosen folder, or null if the user cancelled.</summary>
    Task<string?> PickFolderAsync();
}

/// <summary>Restarts the app (used after a language change).</summary>
public interface IAppLifecycle
{
    string AppVersion { get; }

    bool TryRestart();
}
