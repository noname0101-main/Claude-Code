namespace Nover.Core.Ipc;

/// <summary>
/// Splits a byte stream into newline-terminated messages (IPC.md: one UTF-8 JSON
/// object per line, at most 1 MiB). A trailing '\r' is removed, empty lines are skipped.
/// </summary>
public sealed class LineFramer
{
    private readonly int _maxLineBytes;
    private byte[] _buffer;
    private int _length;
    private int _scanned;

    public LineFramer(int maxLineBytes)
    {
        if (maxLineBytes <= 0)
        {
            throw new ArgumentOutOfRangeException(nameof(maxLineBytes));
        }

        _maxLineBytes = maxLineBytes;
        _buffer = new byte[Math.Min(maxLineBytes + 1, 16 * 1024)];
    }

    /// <summary>Bytes received but not yet terminated by a newline.</summary>
    public int Pending => _length;

    /// <summary>
    /// Adds received bytes and returns every complete line. Throws
    /// <see cref="IpcException"/> (protocol_error) when a line exceeds the limit.
    /// </summary>
    public List<byte[]> Push(ReadOnlySpan<byte> data)
    {
        var lines = new List<byte[]>();
        while (!data.IsEmpty)
        {
            // Copy as much as fits (the buffer grows up to max + 1 bytes).
            EnsureCapacity(Math.Min(_length + data.Length, _maxLineBytes + 1));
            var take = Math.Min(data.Length, _buffer.Length - _length);
            if (take == 0)
            {
                throw new IpcException(ErrorCodes.ProtocolError, "Message exceeds the 1 MiB limit.");
            }

            data[..take].CopyTo(_buffer.AsSpan(_length));
            _length += take;
            data = data[take..];

            Extract(lines);

            if (_length > _maxLineBytes)
            {
                throw new IpcException(ErrorCodes.ProtocolError, "Message exceeds the 1 MiB limit.");
            }
        }

        return lines;
    }

    private void Extract(List<byte[]> lines)
    {
        var start = 0;
        for (var i = _scanned; i < _length; i++)
        {
            if (_buffer[i] != (byte)'\n')
            {
                continue;
            }

            var end = i;
            if (end > start && _buffer[end - 1] == (byte)'\r')
            {
                end--;
            }

            if (end - start > _maxLineBytes)
            {
                throw new IpcException(ErrorCodes.ProtocolError, "Message exceeds the 1 MiB limit.");
            }

            if (end > start)
            {
                lines.Add(_buffer.AsSpan(start, end - start).ToArray());
            }

            start = i + 1;
        }

        if (start > 0)
        {
            Buffer.BlockCopy(_buffer, start, _buffer, 0, _length - start);
            _length -= start;
        }

        _scanned = _length;
    }

    private void EnsureCapacity(int needed)
    {
        if (needed <= _buffer.Length)
        {
            return;
        }

        var size = _buffer.Length;
        while (size < needed)
        {
            size = Math.Min(size * 2, _maxLineBytes + 1);
        }

        Array.Resize(ref _buffer, size);
    }
}
