using Nover.Core.Ipc;
using Nover.Core.Localization;
using Nover.Core.Models;

namespace Nover.Core.Presentation;

/// <summary>Turns error codes from noverd into localised, user-facing text.</summary>
public static class ErrorMessages
{
    public static string KeyFor(string? code) => code switch
    {
        ErrorCodes.BadRequest => S.Error_BadRequest,
        ErrorCodes.InvalidCredentials => S.Error_InvalidCredentials,
        ErrorCodes.Unauthorized => S.Error_Unauthorized,
        ErrorCodes.Forbidden => S.Error_Forbidden,
        ErrorCodes.NotFound => S.Error_NotFound,
        ErrorCodes.Conflict => S.Error_Conflict,
        ErrorCodes.RateLimited => S.Error_RateLimited,
        ErrorCodes.WeakPassword => S.Error_WeakPassword,
        ErrorCodes.EmailTaken => S.Error_EmailTaken,
        ErrorCodes.EmailNotVerified => S.Error_EmailNotVerified,
        ErrorCodes.DeviceLimit => S.Error_DeviceLimit,
        ErrorCodes.NoSubscription => S.Error_NoSubscription,
        ErrorCodes.ServerUnavailable => S.Error_ServerUnavailable,
        ErrorCodes.InvalidCode => S.Error_InvalidCode,
        ErrorCodes.Internal => S.Error_Internal,
        ErrorCodes.NotLoggedIn => S.Error_NotLoggedIn,
        ErrorCodes.Busy => S.Error_Busy,
        ErrorCodes.Unavailable => S.Error_Unavailable,
        ErrorCodes.TunnelFailed => S.Error_TunnelFailed,
        ErrorCodes.VerificationFailed => S.Error_VerificationFailed,
        ErrorCodes.SplitProtected => S.Error_SplitProtected,
        ErrorCodes.Unsupported => S.Error_Unsupported,
        ErrorCodes.ServiceUnavailable => S.Error_ServiceUnavailable,
        ErrorCodes.Timeout => S.Error_Timeout,
        ErrorCodes.ProtocolError => S.Error_ProtocolError,
        ErrorCodes.UntrustedService => S.Error_UntrustedService,
        _ => S.Error_Generic,
    };

    /// <summary>Message for a failed request. Unknown codes show noverd's own text when it sent one.</summary>
    public static string For(Exception exception, ILocalizer loc)
    {
        if (exception is IpcException ipc)
        {
            return For(ipc.Code, ipc.DaemonMessage, loc);
        }

        return loc.Get(S.Error_Generic);
    }

    public static string For(string? code, string? daemonMessage, ILocalizer loc)
    {
        var key = KeyFor(code);
        if (key == S.Error_Generic && !string.IsNullOrWhiteSpace(daemonMessage))
        {
            return daemonMessage!;
        }

        return loc.Get(key);
    }

    public static string For(ErrorInfo? error, ILocalizer loc) =>
        error is null ? loc.Get(S.Error_Generic) : For(error.Code, error.Message, loc);
}
