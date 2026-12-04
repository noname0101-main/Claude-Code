using Microsoft.UI.Dispatching;
using Nover.Core.Abstractions;

namespace Nover.App.Services;

/// <summary><see cref="IUiDispatcher"/> on the WinUI thread's DispatcherQueue.</summary>
internal sealed class WinUiDispatcher : IUiDispatcher
{
    private readonly DispatcherQueue _queue;

    public WinUiDispatcher(DispatcherQueue queue) => _queue = queue;

    public bool HasThreadAccess => _queue.HasThreadAccess;

    public void Post(Action action) => _queue.TryEnqueue(() => action());
}
