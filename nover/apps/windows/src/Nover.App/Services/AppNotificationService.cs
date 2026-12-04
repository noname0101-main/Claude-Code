using Microsoft.Windows.AppNotifications;
using Microsoft.Windows.AppNotifications.Builder;
using Nover.Core.Abstractions;

namespace Nover.App.Services;

/// <summary>
/// Windows notifications through the Windows App SDK (unpackaged registration).
/// Texts are built by Core's NotificationPolicy: connection changes only, no
/// account data. Clicking a notification opens the window.
/// </summary>
internal sealed class AppNotificationService : INotificationService
{
    private const string Group = "nover";
    private const string ConnectionTag = "connection";
    private readonly IAppLog _log;
    private bool _registered;

    public AppNotificationService(IAppLog log) => _log = log;

    /// <summary>Raised (on a background thread) when the user clicks a notification.</summary>
    public event EventHandler? Invoked;

    public void Initialize()
    {
        try
        {
            if (!AppNotificationManager.IsSupported())
            {
                _log.Info("Notifications are not supported on this system.");
                return;
            }

            var manager = AppNotificationManager.Default;
            // The handler must be attached before Register().
            manager.NotificationInvoked += (_, _) => Invoked?.Invoke(this, EventArgs.Empty);
            manager.Register("NOVER", new Uri(AppPaths.AssetPath("nover-256.png")));
            _registered = true;
        }
        catch (Exception ex)
        {
            _log.Warn("Notifications could not be registered.", ex);
        }
    }

    public void Show(string title, string body) => Show(title, body, ConnectionTag);

    /// <summary>A one-off hint (e.g. "NOVER is still running") that does not replace connection notifications.</summary>
    public void ShowHint(string title, string body) => Show(title, body, "hint");

    private void Show(string title, string body, string tag)
    {
        if (!_registered)
        {
            return;
        }

        try
        {
            var notification = new AppNotificationBuilder()
                .AddText(title)
                .AddText(body)
                .BuildNotification();
            // A newer notification with the same tag replaces the previous one.
            notification.Tag = tag;
            notification.Group = Group;
            AppNotificationManager.Default.Show(notification);
        }
        catch (Exception ex)
        {
            _log.Warn("A notification could not be shown.", ex);
        }
    }

    /// <summary>Removes the registration (used by the uninstaller's clean-up run).</summary>
    public static void UnregisterAll(IAppLog log)
    {
        try
        {
            if (AppNotificationManager.IsSupported())
            {
                AppNotificationManager.Default.UnregisterAll();
            }
        }
        catch (Exception ex)
        {
            log.Warn("Notification registration could not be removed.", ex);
        }
    }
}
