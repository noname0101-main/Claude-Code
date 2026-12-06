using Microsoft.UI.Dispatching;
using Nover.Core.Abstractions;

namespace Nover.App.Services;

/// <summary>
/// <see cref="IUiDispatcher"/> on the WinUI thread's DispatcherQueue. An
/// exception escaping a queued callback ends the process at once (a stowed
/// exception in CoreMessagingXP.dll, past every handler), so each action is
/// guarded: the error is logged and the next update from noverd redraws the
/// screen.
/// </summary>
internal sealed class WinUiDispatcher : IUiDispatcher
{
    private readonly DispatcherQueue _queue;
    private readonly IAppLog _log;

    public WinUiDispatcher(DispatcherQueue queue, IAppLog log)
    {
        _queue = queue;
        _log = log;
    }

    public bool HasThreadAccess => _queue.HasThreadAccess;

    public void Post(Action action) => _queue.TryEnqueue(() =>
    {
        try
        {
            action();
        }
        catch (Exception ex)
        {
            _log.Error("UI update failed.", ex);
        }
    });
}
