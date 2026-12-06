namespace Nover.Core.Ipc;

/// <summary>
/// Error codes: the API codes (API.md), the codes noverd adds (IPC.md), and three
/// codes the app produces itself when noverd cannot be reached or misbehaves.
/// </summary>
public static class ErrorCodes
{
    // API.md
    public const string BadRequest = "bad_request";
    public const string InvalidCredentials = "invalid_credentials";
    public const string Unauthorized = "unauthorized";
    public const string Forbidden = "forbidden";
    public const string NotFound = "not_found";
    public const string Conflict = "conflict";
    public const string RateLimited = "rate_limited";
    public const string WeakPassword = "weak_password";
    public const string EmailTaken = "email_taken";
    public const string EmailNotVerified = "email_not_verified";
    public const string DeviceLimit = "device_limit";
    public const string NoSubscription = "no_subscription";
    public const string ServerUnavailable = "server_unavailable";
    public const string InvalidCode = "invalid_code";
    public const string Internal = "internal";

    // IPC.md (noverd)
    public const string NotLoggedIn = "not_logged_in";
    public const string Busy = "busy";
    public const string Unavailable = "unavailable";
    public const string TunnelFailed = "tunnel_failed";
    public const string VerificationFailed = "verification_failed";
    public const string SplitProtected = "split_protected";
    public const string Unsupported = "unsupported";

    // Produced by the app itself.
    /// <summary>The pipe could not be reached or the connection to noverd was lost.</summary>
    public const string ServiceUnavailable = "service_unavailable";

    /// <summary>noverd did not answer a request in time.</summary>
    public const string Timeout = "timeout";

    /// <summary>noverd sent something that is not valid IPC.</summary>
    public const string ProtocolError = "protocol_error";

    /// <summary>The pipe exists but is not owned by SYSTEM/Administrators (possible impostor).</summary>
    public const string UntrustedService = "untrusted_service";

    public static readonly IReadOnlyList<string> All = new[]
    {
        BadRequest, InvalidCredentials, Unauthorized, Forbidden, NotFound, Conflict, RateLimited,
        WeakPassword, EmailTaken, EmailNotVerified, DeviceLimit, NoSubscription, ServerUnavailable,
        InvalidCode, Internal, NotLoggedIn, Busy, Unavailable, TunnelFailed, VerificationFailed, SplitProtected, Unsupported,
        ServiceUnavailable, Timeout, ProtocolError, UntrustedService,
    };
}

/// <summary>A failed IPC request, carrying noverd's error code and message.</summary>
public class IpcException : Exception
{
    public IpcException(string code, string? message, Exception? inner = null)
        : base(string.IsNullOrEmpty(message) ? code : message, inner)
    {
        Code = string.IsNullOrEmpty(code) ? ErrorCodes.Internal : code;
        DaemonMessage = message;
    }

    /// <summary>Machine-readable code, e.g. <c>invalid_credentials</c>.</summary>
    public string Code { get; }

    /// <summary>The human text noverd sent, if any (English; the UI prefers its own localised text for known codes).</summary>
    public string? DaemonMessage { get; }

    public static IpcException ServiceUnavailable(string message = "The NOVER service is not reachable.", Exception? inner = null) =>
        new(ErrorCodes.ServiceUnavailable, message, inner);
}
