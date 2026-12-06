using Nover.Core.Abstractions;
using Nover.Core.Localization;
using Nover.Core.Presentation;

namespace Nover.Core.Services;

/// <summary>
/// Shows a Windows notification when noverd reports a connection change that
/// matters (see <see cref="NotificationPolicy"/>), if the user enabled notifications.
/// </summary>
public sealed class NotificationCoordinator
{
    private readonly NoverSession _session;
    private readonly ConnectionController _connection;
    private readonly INotificationService _notifications;
    private readonly Func<bool> _enabled;
    private readonly ILocalizer _loc;
    private readonly IAppLog _log;

    public NotificationCoordinator(
        NoverSession session,
        ConnectionController connection,
        INotificationService notifications,
        Func<bool> enabled,
        ILocalizer loc,
        IAppLog? log = null)
    {
        _session = session;
        _connection = connection;
        _notifications = notifications;
        _enabled = enabled;
        _loc = loc;
        _log = log ?? NullLog.Instance;
        _session.StateTransition += OnTransition;
    }

    private void OnTransition(object? sender, StateTransitionEventArgs e)
    {
        // Losing the service clears the state; that is shown in the window, not as a toast.
        if (!_session.IsReady || !_enabled())
        {
            return;
        }

        var notification = NotificationPolicy.Build(e.Previous, e.Current, _connection.UserRequestedDisconnect, _loc);
        if (notification is null)
        {
            return;
        }

        try
        {
            _notifications.Show(notification.Title, notification.Body);
        }
        catch (Exception ex)
        {
            _log.Warn("Showing a notification failed.", ex);
        }
    }
}
