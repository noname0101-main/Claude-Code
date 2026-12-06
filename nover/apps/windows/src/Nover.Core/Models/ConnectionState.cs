namespace Nover.Core.Models;

/// <summary>States of noverd's connection state machine (IPC.md "State machine").</summary>
public enum ConnectionState
{
    /// <summary>A state name this version of the app does not know.</summary>
    Unknown,
    Disconnected,
    Connecting,
    Connected,
    Reconnecting,
    Disconnecting,
    Error,
}

public static class ConnectionStates
{
    public const string DisconnectedName = "disconnected";

    public static ConnectionState Parse(string? name) => name switch
    {
        "disconnected" => ConnectionState.Disconnected,
        "connecting" => ConnectionState.Connecting,
        "connected" => ConnectionState.Connected,
        "reconnecting" => ConnectionState.Reconnecting,
        "disconnecting" => ConnectionState.Disconnecting,
        "error" => ConnectionState.Error,
        _ => ConnectionState.Unknown,
    };
}
