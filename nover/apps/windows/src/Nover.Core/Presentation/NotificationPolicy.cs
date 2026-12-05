using Nover.Core.Localization;
using Nover.Core.Models;

namespace Nover.Core.Presentation;

public enum StateNotificationKind
{
    Protected,
    ConnectionLost,
    Failed,
    Disconnected,
}

public sealed record StateNotification(StateNotificationKind Kind, string Title, string Body);

/// <summary>
/// Decides which connection changes deserve a Windows notification. Only real
/// transitions reported by noverd produce one; changes the user just made in
/// this app (pressing Disconnect) do not.
/// </summary>
public static class NotificationPolicy
{
    public static StateNotificationKind? Evaluate(DaemonState previous, DaemonState current, bool userRequestedDisconnect)
    {
        if (!current.LoggedIn)
        {
            return null;
        }

        var was = previous.Kind;
        var now = current.Kind;

        if (current.IsProtected && !previous.IsProtected)
        {
            return StateNotificationKind.Protected;
        }

        if (now == ConnectionState.Reconnecting && was == ConnectionState.Connected)
        {
            return StateNotificationKind.ConnectionLost;
        }

        if (now == ConnectionState.Error && was != ConnectionState.Error)
        {
            return StateNotificationKind.Failed;
        }

        if (now == ConnectionState.Disconnected && previous.IsProtected && !userRequestedDisconnect)
        {
            return StateNotificationKind.Disconnected;
        }

        return null;
    }

    public static StateNotification? Build(DaemonState previous, DaemonState current, bool userRequestedDisconnect, ILocalizer loc)
    {
        var kind = Evaluate(previous, current, userRequestedDisconnect);
        return kind switch
        {
            StateNotificationKind.Protected => new(kind.Value, loc.Get(S.Notify_ProtectedTitle),
                current.Server is null ? loc.Get(S.Notify_ProtectedBodyNoServer) : loc.Format(S.Notify_ProtectedBody, Formatters.Location(current.Server))),
            StateNotificationKind.ConnectionLost => new(kind.Value, loc.Get(S.Notify_ConnectionLostTitle),
                current.KillSwitchActive ? loc.Get(S.Notify_ConnectionLostBodyKillSwitch) : loc.Get(S.Notify_ConnectionLostBody)),
            StateNotificationKind.Failed => new(kind.Value, loc.Get(S.Notify_FailedTitle), ErrorMessages.For(current.Error, loc)),
            StateNotificationKind.Disconnected => new(kind.Value, loc.Get(S.Notify_DisconnectedTitle), loc.Get(S.Notify_DisconnectedBody)),
            _ => null,
        };
    }
}
