using System.ComponentModel;
using System.IO.Pipes;
using System.Runtime.InteropServices;
using System.Runtime.Versioning;
using System.Security.Principal;
using System.Text;

namespace Nover.Core.Ipc;

/// <summary>
/// What Windows tells an unprivileged client about the process serving the
/// pipe. Collected by <see cref="PipeServerProbe"/> right after connecting and
/// before anything (e-mail, password) is written to the pipe.
/// </summary>
public sealed record PipeServerFacts
{
    /// <summary>Owner SID of the pipe object (e.g. "S-1-5-18"), or null if it could not be read.</summary>
    public string? PipeOwnerSid { get; init; }

    /// <summary>GetNamedPipeServerProcessId; null if Windows did not report it.</summary>
    public uint? ProcessId { get; init; }

    /// <summary>GetNamedPipeServerSessionId; services run in session 0.</summary>
    public uint? SessionId { get; init; }

    /// <summary>Token user of the server process (OpenProcessToken + TokenUser), or null if not readable.</summary>
    public string? ProcessUserSid { get; init; }

    /// <summary>
    /// True when Windows refused to open the server process or its token
    /// (ERROR_ACCESS_DENIED). That is normal for a standard user and a
    /// LocalSystem service; any other failure is not.
    /// </summary>
    public bool ProcessAccessDenied { get; init; }

    /// <summary>QueryFullProcessImageName of the server process, or null if not readable.</summary>
    public string? ImagePath { get; init; }
}

/// <summary>
/// Decides whether the pipe is served by noverd (LocalSystem) rather than a
/// program that created the pipe name first to collect sign-in details.
/// </summary>
public static class PipeServerPolicy
{
    public const string LocalSystemSid = "S-1-5-18";
    public const string AdministratorsSid = "S-1-5-32-544";

    /// <summary>Returns null when the server is trusted, otherwise the reason (for the log).</summary>
    /// <param name="facts">What was learned about the server.</param>
    /// <param name="expectedImagePath">
    /// Full path of the installed noverd.exe (next to the app), or null when the
    /// app does not run from an installation that contains it.
    /// </param>
    public static string? Evaluate(PipeServerFacts facts, string? expectedImagePath)
    {
        if (facts.ProcessId is null or 0)
        {
            return "The process serving the NOVER pipe could not be identified.";
        }

        if (facts.ProcessUserSid is not null)
        {
            // The direct answer: the token user of the serving process.
            if (!string.Equals(facts.ProcessUserSid, LocalSystemSid, StringComparison.OrdinalIgnoreCase))
            {
                return "The NOVER pipe is served by a process that does not run as LocalSystem.";
            }
        }
        else
        {
            // A standard user may not open a LocalSystem process or its token.
            // Anything else (process gone, unexpected error) is not trusted.
            if (!facts.ProcessAccessDenied)
            {
                return "The account of the process serving the NOVER pipe could not be read.";
            }

            // Then the server must be what only a LocalSystem service (or an
            // administrator) can produce: a pipe owned by SYSTEM/Administrators
            // (a standard user cannot assign those owners) in session 0.
            var owner = facts.PipeOwnerSid;
            var ownerOk = string.Equals(owner, LocalSystemSid, StringComparison.OrdinalIgnoreCase) ||
                          string.Equals(owner, AdministratorsSid, StringComparison.OrdinalIgnoreCase);
            if (!ownerOk)
            {
                return "The NOVER pipe is not owned by the system.";
            }

            if (facts.SessionId != 0)
            {
                return "The NOVER pipe is not served from the services session.";
            }
        }

        if (expectedImagePath is not null && facts.ImagePath is not null &&
            !SamePath(facts.ImagePath, expectedImagePath))
        {
            return "The NOVER pipe is served by a program outside the NOVER installation.";
        }

        return null;
    }

    private static bool SamePath(string a, string b)
    {
        try
        {
            return string.Equals(Path.GetFullPath(a), Path.GetFullPath(b), StringComparison.OrdinalIgnoreCase);
        }
        catch (Exception ex) when (ex is ArgumentException or NotSupportedException or PathTooLongException)
        {
            return false;
        }
    }
}

/// <summary>Collects <see cref="PipeServerFacts"/> with Win32 calls on the connected pipe handle.</summary>
[SupportedOSPlatform("windows")]
internal static class PipeServerProbe
{
    private const uint ProcessQueryLimitedInformation = 0x1000;
    private const uint TokenQuery = 0x0008;
    private const int TokenUserClass = 1;
    private const int ErrorAccessDenied = 5;
    private const int ErrorInsufficientBuffer = 122;

    public static PipeServerFacts Collect(NamedPipeClientStream pipe)
    {
        var handle = pipe.SafePipeHandle;
        string? owner = null;
        try
        {
            owner = (pipe.GetAccessControl().GetOwner(typeof(SecurityIdentifier)) as SecurityIdentifier)?.Value;
        }
        catch (Exception)
        {
            owner = null; // Judged by the policy (only matters when the process cannot be opened).
        }

        uint? processId = GetNamedPipeServerProcessId(handle, out var pid) ? pid : null;
        uint? sessionId = GetNamedPipeServerSessionId(handle, out var sid) ? sid : null;
        if (processId is null)
        {
            return new PipeServerFacts { PipeOwnerSid = owner, SessionId = sessionId };
        }

        var process = OpenProcess(ProcessQueryLimitedInformation, false, pid);
        if (process == IntPtr.Zero)
        {
            var denied = Marshal.GetLastWin32Error() == ErrorAccessDenied;
            return new PipeServerFacts { PipeOwnerSid = owner, ProcessId = processId, SessionId = sessionId, ProcessAccessDenied = denied };
        }

        try
        {
            var image = ReadImagePath(process);
            var (user, tokenDenied) = ReadTokenUser(process);
            return new PipeServerFacts
            {
                PipeOwnerSid = owner,
                ProcessId = processId,
                SessionId = sessionId,
                ProcessUserSid = user,
                ProcessAccessDenied = user is null && tokenDenied,
                ImagePath = image,
            };
        }
        finally
        {
            CloseHandle(process);
        }
    }

    private static string? ReadImagePath(IntPtr process)
    {
        var buffer = new StringBuilder(1024);
        var size = (uint)buffer.Capacity;
        return QueryFullProcessImageNameW(process, 0, buffer, ref size) ? buffer.ToString(0, (int)size) : null;
    }

    private static (string? Sid, bool AccessDenied) ReadTokenUser(IntPtr process)
    {
        if (!OpenProcessToken(process, TokenQuery, out var token))
        {
            return (null, Marshal.GetLastWin32Error() == ErrorAccessDenied);
        }

        try
        {
            GetTokenInformation(token, TokenUserClass, IntPtr.Zero, 0, out var needed);
            if (needed <= 0 || Marshal.GetLastWin32Error() != ErrorInsufficientBuffer)
            {
                return (null, false);
            }

            var buffer = Marshal.AllocHGlobal(needed);
            try
            {
                if (!GetTokenInformation(token, TokenUserClass, buffer, needed, out _))
                {
                    return (null, false);
                }

                // TOKEN_USER { SID_AND_ATTRIBUTES User { PSID Sid; DWORD Attributes; } }
                var sidPointer = Marshal.ReadIntPtr(buffer);
                return (new SecurityIdentifier(sidPointer).Value, false);
            }
            finally
            {
                Marshal.FreeHGlobal(buffer);
            }
        }
        catch (Exception ex) when (ex is ArgumentException or Win32Exception)
        {
            return (null, false);
        }
        finally
        {
            CloseHandle(token);
        }
    }

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetNamedPipeServerProcessId(SafeHandle pipe, out uint serverProcessId);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetNamedPipeServerSessionId(SafeHandle pipe, out uint serverSessionId);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern IntPtr OpenProcess(uint desiredAccess, [MarshalAs(UnmanagedType.Bool)] bool inheritHandle, uint processId);

    [DllImport("kernel32.dll", SetLastError = true, CharSet = CharSet.Unicode)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool QueryFullProcessImageNameW(IntPtr process, uint flags, StringBuilder exeName, ref uint size);

    [DllImport("advapi32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool OpenProcessToken(IntPtr process, uint desiredAccess, out IntPtr token);

    [DllImport("advapi32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetTokenInformation(IntPtr token, int tokenInformationClass, IntPtr tokenInformation, int tokenInformationLength, out int returnLength);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CloseHandle(IntPtr handle);
}
