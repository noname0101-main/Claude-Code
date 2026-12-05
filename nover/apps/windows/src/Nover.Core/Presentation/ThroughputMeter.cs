using Nover.Core.Models;

namespace Nover.Core.Presentation;

/// <summary>Bits per second through the tunnel, down (received) and up (sent).</summary>
public sealed record Throughput(double DownBitsPerSecond, double UpBitsPerSecond);

/// <summary>
/// The live speed of the connection: the change in noverd's tunnel byte
/// counters (<c>rx_bytes</c>, <c>tx_bytes</c>) between two state events,
/// divided by the time between them. noverd sends a state event at least
/// every two seconds while connected (docs/IPC.md). This is the traffic that
/// is actually flowing, not a speed test, and it is only reported while noverd
/// says the connection is protected.
/// </summary>
public sealed class ThroughputMeter
{
    /// <summary>A value older than this (no state event since) is no longer shown.</summary>
    public static readonly TimeSpan StaleAfter = TimeSpan.FromSeconds(6);

    /// <summary>Two samples closer than this are not divided (too noisy); the older one is kept.</summary>
    public static readonly TimeSpan MinInterval = TimeSpan.FromMilliseconds(500);

    private DaemonState? _seen;
    private string? _serverId;
    private long _rx;
    private long _tx;
    private DateTimeOffset _at;
    private Throughput? _value;
    private DateTimeOffset _valueAt;

    /// <summary>Feeds the latest state; calling again with the same state object does nothing.</summary>
    public void Update(DaemonState state, DateTimeOffset now)
    {
        if (ReferenceEquals(state, _seen))
        {
            return;
        }

        _seen = state;
        if (!state.IsProtected || state.Server is null)
        {
            _serverId = null;
            _value = null;
            return;
        }

        var restart = _serverId != state.Server.Id || state.RxBytes < _rx || state.TxBytes < _tx;
        if (restart)
        {
            _serverId = state.Server.Id;
            (_rx, _tx, _at, _value) = (state.RxBytes, state.TxBytes, now, null);
            return;
        }

        var seconds = (now - _at).TotalSeconds;
        if (seconds < MinInterval.TotalSeconds)
        {
            return;
        }

        _value = new Throughput((state.RxBytes - _rx) * 8 / seconds, (state.TxBytes - _tx) * 8 / seconds);
        _valueAt = now;
        (_rx, _tx, _at) = (state.RxBytes, state.TxBytes, now);
    }

    /// <summary>The latest measurement, or null when there is none or it is stale.</summary>
    public Throughput? Current(DateTimeOffset now) => _value is not null && now - _valueAt <= StaleAfter ? _value : null;
}
