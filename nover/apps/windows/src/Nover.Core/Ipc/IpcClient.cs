using System.Buffers;
using System.Collections.Concurrent;
using System.Text.Json;
using System.Text.Json.Serialization.Metadata;
using Nover.Core.Abstractions;

namespace Nover.Core.Ipc;

/// <summary>
/// One connection to noverd over any duplex <see cref="Stream"/> (IPC.md):
/// newline-delimited JSON, numbered requests, out-of-order responses matched by
/// <c>id</c>, per-request timeouts, and <c>{"event","data"}</c> messages.
/// The client never reconnects itself; <see cref="Services.NoverDaemonClient"/> does.
/// </summary>
public sealed class IpcClient : IAsyncDisposable
{
    public const int MaxMessageBytes = 1024 * 1024;

    private static readonly byte[] Newline = "\n"u8.ToArray();

    private readonly Stream _stream;
    private readonly IAppLog _log;
    private readonly TimeProvider _time;
    private readonly TimeSpan _defaultTimeout;
    private readonly ConcurrentDictionary<long, TaskCompletionSource<JsonElement>> _pending = new();
    private readonly SemaphoreSlim _writeLock = new(1, 1);
    private readonly CancellationTokenSource _lifetime = new();
    private readonly TaskCompletionSource<Exception?> _closed = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private long _nextId;
    private int _started;
    private int _closing;
    private Task? _readLoop;

    public IpcClient(Stream stream, IAppLog? log = null, TimeSpan? defaultTimeout = null, TimeProvider? timeProvider = null)
    {
        _stream = stream ?? throw new ArgumentNullException(nameof(stream));
        _log = log ?? NullLog.Instance;
        _defaultTimeout = defaultTimeout ?? TimeSpan.FromSeconds(30);
        _time = timeProvider ?? TimeProvider.System;
    }

    /// <summary>
    /// Raised for every <c>{"event": name, "data": …}</c> message, on the read
    /// loop's thread, in the order received. Handlers must not block.
    /// </summary>
    public event Action<string, JsonElement>? EventReceived;

    /// <summary>Completes when the connection ends; the value is the reason (null for a clean close).</summary>
    public Task<Exception?> Closed => _closed.Task;

    public bool IsClosed => Volatile.Read(ref _closing) != 0;

    /// <summary>Number of requests waiting for a response (for tests and diagnostics).</summary>
    public int PendingCount => _pending.Count;

    public void Start()
    {
        if (Interlocked.Exchange(ref _started, 1) != 0)
        {
            throw new InvalidOperationException("Already started.");
        }

        _readLoop = Task.Run(ReadLoopAsync);
    }

    /// <summary>Sends a request and returns the raw <c>result</c> element.</summary>
    public async Task<JsonElement> SendAsync(string method, Action<Utf8JsonWriter> writeParams, TimeSpan? timeout = null, CancellationToken cancellationToken = default)
    {
        ArgumentException.ThrowIfNullOrEmpty(method);
        if (IsClosed)
        {
            throw IpcException.ServiceUnavailable("The connection to the NOVER service is closed.");
        }

        var id = Interlocked.Increment(ref _nextId);
        var payload = Serialize(id, method, writeParams);
        var tcs = new TaskCompletionSource<JsonElement>(TaskCreationOptions.RunContinuationsAsynchronously);
        _pending[id] = tcs;

        try
        {
            await WriteLineAsync(payload, cancellationToken).ConfigureAwait(false);
        }
        catch (Exception ex)
        {
            _pending.TryRemove(id, out _);
            if (ex is OperationCanceledException && cancellationToken.IsCancellationRequested)
            {
                throw;
            }

            Close(ex);
            throw IpcException.ServiceUnavailable("The connection to the NOVER service was lost.", ex);
        }

        // The connection may have closed between registering and writing.
        if (IsClosed && !tcs.Task.IsCompleted)
        {
            _pending.TryRemove(id, out _);
            throw IpcException.ServiceUnavailable("The connection to the NOVER service was lost.");
        }

        try
        {
            return await tcs.Task.WaitAsync(timeout ?? _defaultTimeout, _time, cancellationToken).ConfigureAwait(false);
        }
        catch (TimeoutException)
        {
            _pending.TryRemove(id, out _);
            _log.Warn($"IPC request '{method}' timed out.");
            throw new IpcException(ErrorCodes.Timeout, "The NOVER service did not answer in time.");
        }
        catch (OperationCanceledException)
        {
            _pending.TryRemove(id, out _);
            throw;
        }
    }

    /// <summary>Sends a typed request and deserialises the typed result (source-generated metadata).</summary>
    public async Task<TResult> CallAsync<TParams, TResult>(
        string method,
        TParams parameters,
        JsonTypeInfo<TParams> paramsInfo,
        JsonTypeInfo<TResult> resultInfo,
        TimeSpan? timeout = null,
        CancellationToken cancellationToken = default)
    {
        var element = await SendAsync(method, w => JsonSerializer.Serialize(w, parameters, paramsInfo), timeout, cancellationToken)
            .ConfigureAwait(false);
        return DeserializeResult(method, element, resultInfo);
    }

    public static TResult DeserializeResult<TResult>(string method, JsonElement element, JsonTypeInfo<TResult> info)
    {
        if (element.ValueKind is JsonValueKind.Undefined or JsonValueKind.Null)
        {
            // "{}"-style results may legitimately be absent; typed results may not.
            if (typeof(TResult) == typeof(Models.EmptyResult))
            {
                return (TResult)(object)new Models.EmptyResult();
            }

            throw new IpcException(ErrorCodes.ProtocolError, $"The NOVER service sent no result for '{method}'.");
        }

        try
        {
            var value = element.Deserialize(info);
            return value ?? throw new IpcException(ErrorCodes.ProtocolError, $"The NOVER service sent an empty result for '{method}'.");
        }
        catch (JsonException ex)
        {
            throw new IpcException(ErrorCodes.ProtocolError, $"The NOVER service sent an invalid result for '{method}'.", ex);
        }
    }

    public async ValueTask DisposeAsync()
    {
        Close(null);
        if (_readLoop is not null)
        {
            try
            {
                await _readLoop.ConfigureAwait(false);
            }
            catch
            {
                // Already reported through Closed.
            }
        }

        _lifetime.Dispose();
        _writeLock.Dispose();
    }

    private static byte[] Serialize(long id, string method, Action<Utf8JsonWriter> writeParams)
    {
        var buffer = new ArrayBufferWriter<byte>(256);
        using (var writer = new Utf8JsonWriter(buffer))
        {
            writer.WriteStartObject();
            writer.WriteNumber("id", id);
            writer.WriteString("method", method);
            writer.WritePropertyName("params");
            writeParams(writer);
            writer.WriteEndObject();
        }

        if (buffer.WrittenCount + 1 > MaxMessageBytes)
        {
            throw new IpcException(ErrorCodes.ProtocolError, "Request exceeds the 1 MiB limit.");
        }

        var line = new byte[buffer.WrittenCount + 1];
        buffer.WrittenSpan.CopyTo(line);
        line[^1] = Newline[0];
        return line;
    }

    private async Task WriteLineAsync(byte[] line, CancellationToken cancellationToken)
    {
        await _writeLock.WaitAsync(cancellationToken).ConfigureAwait(false);
        try
        {
            await _stream.WriteAsync(line, cancellationToken).ConfigureAwait(false);
            await _stream.FlushAsync(cancellationToken).ConfigureAwait(false);
        }
        finally
        {
            _writeLock.Release();
        }
    }

    private async Task ReadLoopAsync()
    {
        var framer = new LineFramer(MaxMessageBytes);
        var buffer = ArrayPool<byte>.Shared.Rent(64 * 1024);
        Exception? reason = null;
        try
        {
            while (!_lifetime.IsCancellationRequested)
            {
                var read = await _stream.ReadAsync(buffer.AsMemory(), _lifetime.Token).ConfigureAwait(false);
                if (read == 0)
                {
                    reason = IpcException.ServiceUnavailable("The NOVER service closed the connection.");
                    break;
                }

                foreach (var line in framer.Push(buffer.AsSpan(0, read)))
                {
                    HandleLine(line);
                }
            }
        }
        catch (OperationCanceledException) when (_lifetime.IsCancellationRequested)
        {
            reason = null;
        }
        catch (Exception ex)
        {
            reason = ex;
            if (ex is IpcException { Code: ErrorCodes.ProtocolError })
            {
                _log.Warn("IPC protocol error; closing the connection.", ex);
            }
        }
        finally
        {
            ArrayPool<byte>.Shared.Return(buffer);
            Close(reason);
        }
    }

    private void HandleLine(byte[] line)
    {
        JsonDocument document;
        try
        {
            document = JsonDocument.Parse(line, new JsonDocumentOptions { MaxDepth = 64 });
        }
        catch (JsonException)
        {
            _log.Warn("Ignored an IPC message that is not valid JSON.");
            return;
        }

        using (document)
        {
            var root = document.RootElement;
            if (root.ValueKind != JsonValueKind.Object)
            {
                _log.Warn("Ignored an IPC message that is not a JSON object.");
                return;
            }

            if (root.TryGetProperty("event", out var eventName) && eventName.ValueKind == JsonValueKind.String)
            {
                var data = root.TryGetProperty("data", out var d) ? d.Clone() : default;
                DispatchEvent(eventName.GetString()!, data);
                return;
            }

            if (!root.TryGetProperty("id", out var idElement) || !idElement.TryGetInt64(out var id))
            {
                _log.Warn("Ignored an IPC message without an id or event.");
                return;
            }

            if (!_pending.TryRemove(id, out var tcs))
            {
                // A response to a request that already timed out or was cancelled.
                return;
            }

            if (root.TryGetProperty("error", out var error) && error.ValueKind == JsonValueKind.Object)
            {
                var code = error.TryGetProperty("code", out var c) && c.ValueKind == JsonValueKind.String ? c.GetString() : null;
                var message = error.TryGetProperty("message", out var m) && m.ValueKind == JsonValueKind.String ? m.GetString() : null;
                tcs.TrySetException(new IpcException(code ?? ErrorCodes.Internal, message));
                return;
            }

            var result = root.TryGetProperty("result", out var r) ? r.Clone() : default;
            tcs.TrySetResult(result);
        }
    }

    private void DispatchEvent(string name, JsonElement data)
    {
        var handler = EventReceived;
        if (handler is null)
        {
            return;
        }

        try
        {
            handler(name, data);
        }
        catch (Exception ex)
        {
            _log.Error($"IPC event handler for '{name}' failed.", ex);
        }
    }

    private void Close(Exception? reason)
    {
        if (Interlocked.Exchange(ref _closing, 1) != 0)
        {
            return;
        }

        try
        {
            _lifetime.Cancel();
        }
        catch (ObjectDisposedException)
        {
        }

        try
        {
            _stream.Dispose();
        }
        catch (Exception ex)
        {
            _log.Warn("Closing the IPC stream failed.", ex);
        }

        foreach (var id in _pending.Keys)
        {
            if (_pending.TryRemove(id, out var tcs))
            {
                tcs.TrySetException(IpcException.ServiceUnavailable("The connection to the NOVER service was lost.", reason));
            }
        }

        _closed.TrySetResult(reason);
    }
}
