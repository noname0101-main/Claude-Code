using System.IO.Pipes;
using System.Security.Principal;

namespace Nover.Core.Ipc;

/// <summary>Opens a duplex byte stream to noverd.</summary>
public interface IIpcTransport
{
    /// <summary>
    /// Connects to noverd. Throws <see cref="IpcException"/> with
    /// <see cref="ErrorCodes.ServiceUnavailable"/> when nothing is listening.
    /// </summary>
    Task<Stream> ConnectAsync(CancellationToken cancellationToken);
}

/// <summary>
/// Windows transport: the named pipe <c>\\.\pipe\nover-daemon</c> served by the
/// NOVER service (LocalSystem). Kept separate so the rest of the client can be
/// tested over in-memory streams on any OS.
/// </summary>
/// <remarks>
/// noverd cannot reserve the pipe name, so another local program could create
/// it first and pose as the service to collect e-mail and password. Before the
/// stream is handed out (and so before the first request), the server is
/// checked with <see cref="PipeServerPolicy"/>: its process must run as
/// LocalSystem (token user S-1-5-18). When Windows does not let a standard user
/// read that token, the pipe must be owned by SYSTEM/Administrators and served
/// from session 0, which a standard user cannot fake. If the installed
/// noverd.exe is known, the serving program must be that file.
/// </remarks>
public sealed class NamedPipeTransport : IIpcTransport
{
    public const string DefaultPipeName = "nover-daemon";

    private readonly string _pipeName;
    private readonly TimeSpan _connectTimeout;
    private readonly bool _verifyServer;
    private readonly string? _expectedServerImagePath;

    /// <param name="pipeName">Pipe name without the <c>\\.\pipe\</c> prefix.</param>
    /// <param name="connectTimeout">How long to wait for a free pipe instance.</param>
    /// <param name="verifyServer">Refuse servers that are not the LocalSystem service (Windows only).</param>
    /// <param name="expectedServerImagePath">Full path of the installed noverd.exe, if known.</param>
    public NamedPipeTransport(
        string pipeName = DefaultPipeName,
        TimeSpan? connectTimeout = null,
        bool verifyServer = true,
        string? expectedServerImagePath = null)
    {
        _pipeName = pipeName;
        _connectTimeout = connectTimeout ?? TimeSpan.FromSeconds(3);
        _verifyServer = verifyServer;
        _expectedServerImagePath = expectedServerImagePath;
    }

    public async Task<Stream> ConnectAsync(CancellationToken cancellationToken)
    {
        // Identification lets noverd see who is calling but never act as this user.
        var pipe = new NamedPipeClientStream(
            ".",
            _pipeName,
            PipeDirection.InOut,
            PipeOptions.Asynchronous,
            TokenImpersonationLevel.Identification);
        try
        {
            await pipe.ConnectAsync((int)_connectTimeout.TotalMilliseconds, cancellationToken).ConfigureAwait(false);
        }
        catch (Exception ex) when (ex is TimeoutException or IOException or UnauthorizedAccessException)
        {
            await pipe.DisposeAsync().ConfigureAwait(false);
            throw IpcException.ServiceUnavailable("The NOVER service is not running.", ex);
        }
        catch
        {
            await pipe.DisposeAsync().ConfigureAwait(false);
            throw;
        }

        if (_verifyServer && OperatingSystem.IsWindows())
        {
            string? problem;
            try
            {
                problem = PipeServerPolicy.Evaluate(PipeServerProbe.Collect(pipe), _expectedServerImagePath);
            }
            catch (Exception ex)
            {
                problem = "The NOVER service could not be verified: " + ex.GetType().Name;
            }

            if (problem is not null)
            {
                await pipe.DisposeAsync().ConfigureAwait(false);
                throw new IpcException(ErrorCodes.UntrustedService, problem);
            }
        }

        return pipe;
    }
}
