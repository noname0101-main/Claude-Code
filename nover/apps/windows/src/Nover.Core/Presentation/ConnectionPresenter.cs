using Nover.Core.Localization;
using Nover.Core.Models;

namespace Nover.Core.Presentation;

/// <summary>Colour roles from brand/tokens.json; the app maps them to brushes.</summary>
public enum ColorToken
{
    TextPrimary,
    TextSecondary,
    TextTertiary,
    Success,
    Warning,
    Danger,
}

/// <summary>What the big button on the dashboard does.</summary>
public enum PrimaryAction
{
    None,
    Connect,

    /// <summary>Abort a connection attempt (sends <c>disconnect</c>).</summary>
    Cancel,
    Disconnect,
}

public sealed record ConnectionPresentation(
    string LabelKey,
    ColorToken Color,
    PrimaryAction Action,
    string ActionKey,
    bool ActionEnabled,
    bool IsProtected,
    bool ShowDuration,
    bool ShowDisconnectLink,
    bool IsTransitioning);

/// <summary>
/// Maps noverd's <see cref="DaemonState"/> to what the UI shows. The single
/// rule that matters most: "Protected" appears only when noverd reports
/// <c>protected == true</c> in state <c>connected</c>.
/// </summary>
public static class ConnectionPresenter
{
    /// <param name="state">Latest state from noverd (ignored when <paramref name="serviceReady"/> is false).</param>
    /// <param name="serviceReady">noverd is reachable and the snapshot is loaded.</param>
    /// <param name="requestInFlight">A connect/disconnect request was sent and has not been answered yet.</param>
    public static ConnectionPresentation Present(DaemonState? state, bool serviceReady, bool requestInFlight)
    {
        if (!serviceReady || state is null)
        {
            return new(S.Status_ServiceUnavailable, ColorToken.TextSecondary, PrimaryAction.None, S.Action_Connect,
                false, false, false, false, false);
        }

        if (!state.LoggedIn)
        {
            return new(S.Status_NotProtected, ColorToken.TextSecondary, PrimaryAction.None, S.Action_Connect,
                false, false, false, false, false);
        }

        var enabled = !requestInFlight;
        return state.Kind switch
        {
            ConnectionState.Connected when state.IsProtected =>
                new(S.Status_Protected, ColorToken.Success, PrimaryAction.Disconnect, S.Action_Disconnect, enabled, true, true, false, false),

            // Handshake done but the connection check has not passed: not protected yet.
            ConnectionState.Connected =>
                new(S.Status_Verifying, ColorToken.Warning, PrimaryAction.Cancel, S.Action_Cancel, enabled, false, false, false, true),

            ConnectionState.Connecting =>
                new(S.Status_Connecting, ColorToken.Warning, PrimaryAction.Cancel, S.Action_Cancel, enabled, false, false, false, true),

            ConnectionState.Reconnecting =>
                new(S.Status_Reconnecting, ColorToken.Warning, PrimaryAction.Disconnect, S.Action_Disconnect, enabled, false, false, false, true),

            ConnectionState.Disconnecting =>
                new(S.Status_Disconnecting, ColorToken.TextSecondary, PrimaryAction.None, S.Action_Disconnecting, false, false, false, false, true),

            ConnectionState.Error =>
                new(S.Status_Error, ColorToken.Danger, PrimaryAction.Connect, S.Action_TryAgain, enabled, false, false, true, false),

            ConnectionState.Disconnected =>
                new(S.Status_NotProtected, ColorToken.TextSecondary, PrimaryAction.Connect, S.Action_Connect, enabled, false, false, false, false),

            _ =>
                new(S.Status_Unknown, ColorToken.TextSecondary, PrimaryAction.None, S.Action_Connect, false, false, false, false, false),
        };
    }

    /// <summary>
    /// The marker next to the server noverd is using (server list, recommended
    /// cards), or null when it is not using one. "Connected" only for state
    /// <c>connected</c> with <c>protected == true</c>; while the tunnel is
    /// being set up, checked or taken down the marker says so instead.
    /// </summary>
    public static ServerMarker? MarkerFor(DaemonState? state) => state?.Kind switch
    {
        ConnectionState.Connected when state.IsProtected => new(S.Servers_Current, ColorToken.Success),
        ConnectionState.Connected => new(S.Status_Verifying, ColorToken.Warning),
        ConnectionState.Connecting => new(S.Status_Connecting, ColorToken.Warning),
        ConnectionState.Reconnecting => new(S.Status_Reconnecting, ColorToken.Warning),
        ConnectionState.Disconnecting => new(S.Status_Disconnecting, ColorToken.TextSecondary),
        _ => null,
    };
}

/// <summary>Label and colour of the "in use" marker; see <see cref="ConnectionPresenter.MarkerFor"/>.</summary>
public sealed record ServerMarker(string LabelKey, ColorToken Color);
