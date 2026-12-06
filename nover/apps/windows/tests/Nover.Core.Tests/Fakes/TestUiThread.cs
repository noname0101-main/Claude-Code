using System.Collections.Concurrent;
using Nover.Core.Abstractions;

namespace Nover.Core.Tests.Fakes;

/// <summary>
/// A real single "UI thread" with its own SynchronizationContext, like the WinUI
/// dispatcher: everything posted runs there in order, and awaits inside view-model
/// commands resume there. Tests touch view models only through <see cref="Run"/>/<see cref="Get"/>.
/// </summary>
public sealed class TestUiThread : IUiDispatcher, IDisposable
{
    private readonly BlockingCollection<Action> _queue = new();
    private readonly Thread _thread;
    private readonly ConcurrentQueue<Exception> _errors = new();

    public TestUiThread()
    {
        _thread = new Thread(Loop) { IsBackground = true, Name = "Test UI thread" };
        _thread.Start();
    }

    public IReadOnlyCollection<Exception> Errors => _errors.ToArray();

    public bool HasThreadAccess => Thread.CurrentThread == _thread;

    public void Post(Action action)
    {
        if (!_queue.IsAddingCompleted)
        {
            _queue.Add(action);
        }
    }

    /// <summary>Runs an async action on the UI thread and waits for it to finish.</summary>
    public Task Run(Func<Task> action)
    {
        var tcs = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        Post(async () =>
        {
            try
            {
                await action();
                tcs.SetResult();
            }
            catch (Exception ex)
            {
                tcs.SetException(ex);
            }
        });
        return tcs.Task;
    }

    public Task Run(Action action) => Run(() =>
    {
        action();
        return Task.CompletedTask;
    });

    /// <summary>Reads a value on the UI thread.</summary>
    public Task<T> Get<T>(Func<T> read)
    {
        var tcs = new TaskCompletionSource<T>(TaskCreationOptions.RunContinuationsAsynchronously);
        Post(() =>
        {
            try
            {
                tcs.SetResult(read());
            }
            catch (Exception ex)
            {
                tcs.SetException(ex);
            }
        });
        return tcs.Task;
    }

    /// <summary>Waits until all work queued so far has run.</summary>
    public Task Drain() => Run(() => { });

    public void Dispose() => _queue.CompleteAdding();

    private void Loop()
    {
        SynchronizationContext.SetSynchronizationContext(new Context(this));
        foreach (var action in _queue.GetConsumingEnumerable())
        {
            try
            {
                action();
            }
            catch (Exception ex)
            {
                _errors.Enqueue(ex);
            }
        }
    }

    private sealed class Context : SynchronizationContext
    {
        private readonly TestUiThread _owner;

        public Context(TestUiThread owner) => _owner = owner;

        public override void Post(SendOrPostCallback d, object? state) => _owner.Post(() => d(state));

        public override void Send(SendOrPostCallback d, object? state)
        {
            if (_owner.HasThreadAccess)
            {
                d(state);
                return;
            }

            _owner.Get(() =>
            {
                d(state);
                return 0;
            }).GetAwaiter().GetResult();
        }

        public override SynchronizationContext CreateCopy() => this;
    }
}
