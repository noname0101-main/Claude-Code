using System.Net;
using System.Net.Sockets;
using Nover.Core.Localization;

namespace Nover.Core.Validation;

/// <summary>
/// Client-side checks that mirror API.md, so obvious mistakes are caught before
/// a request is sent. The API remains the authority; its error codes are still shown.
/// Each method returns a string key (see <see cref="S"/>) or null when valid.
/// </summary>
public static class InputValidation
{
    public const int PasswordMinLength = 10;
    public const int PasswordMaxLength = 128;
    public const int ResetCodeLength = 10;
    public const int EmailMaxLength = 254;
    public const int MaxCustomDnsServers = 8;

    public static string? Email(string? email)
    {
        var value = email?.Trim() ?? "";
        if (value.Length == 0)
        {
            return S.Validation_EmailRequired;
        }

        if (value.Length > EmailMaxLength || value.Any(char.IsWhiteSpace))
        {
            return S.Validation_EmailInvalid;
        }

        var at = value.IndexOf('@');
        if (at <= 0 || at != value.LastIndexOf('@') || at == value.Length - 1)
        {
            return S.Validation_EmailInvalid;
        }

        var domain = value[(at + 1)..];
        if (!domain.Contains('.') || domain.StartsWith('.') || domain.EndsWith('.') || domain.Contains(".."))
        {
            return S.Validation_EmailInvalid;
        }

        return null;
    }

    /// <summary>API.md: passwords are 10 to 128 characters.</summary>
    public static string? Password(string? password)
    {
        var length = password?.Length ?? 0;
        if (length == 0)
        {
            return S.Validation_PasswordRequired;
        }

        if (length < PasswordMinLength)
        {
            return S.Validation_PasswordTooShort;
        }

        return length > PasswordMaxLength ? S.Validation_PasswordTooLong : null;
    }

    public static string? PasswordConfirmation(string? password, string? confirmation) =>
        string.Equals(password ?? "", confirmation ?? "", StringComparison.Ordinal) ? null : S.Validation_PasswordMismatch;

    /// <summary>API.md: reset codes are 10 characters.</summary>
    public static string? ResetCode(string? code)
    {
        var value = NormalizeCode(code);
        if (value.Length == 0)
        {
            return S.Validation_CodeRequired;
        }

        return value.Length == ResetCodeLength ? null : S.Validation_CodeInvalid;
    }

    /// <summary>Removes spaces and dashes people add when copying a code from an e-mail.</summary>
    public static string NormalizeCode(string? code) =>
        new((code ?? "").Where(c => !char.IsWhiteSpace(c) && c != '-').ToArray());

    /// <summary>
    /// Parses a list of DNS server IP addresses separated by commas, semicolons,
    /// spaces or new lines. Only literal IPv4 (dotted quad) and IPv6 addresses are accepted.
    /// </summary>
    public static (IReadOnlyList<string> Servers, string? ErrorKey) DnsServers(string? text)
    {
        var parts = (text ?? "").Split(new[] { ',', ';', ' ', '\n', '\r', '\t' }, StringSplitOptions.RemoveEmptyEntries);
        if (parts.Length == 0)
        {
            return (Array.Empty<string>(), S.Validation_DnsRequired);
        }

        if (parts.Length > MaxCustomDnsServers)
        {
            return (Array.Empty<string>(), S.Validation_DnsTooMany);
        }

        var result = new List<string>();
        foreach (var part in parts)
        {
            if (!TryParseIp(part, out var address))
            {
                return (Array.Empty<string>(), S.Validation_DnsInvalid);
            }

            var normalized = address.ToString();
            if (!result.Contains(normalized))
            {
                result.Add(normalized);
            }
        }

        return (result, null);
    }

    /// <summary>
    /// Developer setting: https URLs, or plain http only for 127.0.0.1 and 10.x hosts (API.md).
    /// </summary>
    public static string? ApiBase(string? text)
    {
        if (!Uri.TryCreate(text?.Trim(), UriKind.Absolute, out var uri) || string.IsNullOrEmpty(uri.Host))
        {
            return S.Validation_ApiBaseInvalid;
        }

        if (uri.Scheme == Uri.UriSchemeHttps)
        {
            return null;
        }

        if (uri.Scheme == Uri.UriSchemeHttp && IPAddress.TryParse(uri.Host, out var ip) && ip.AddressFamily == AddressFamily.InterNetwork)
        {
            var bytes = ip.GetAddressBytes();
            if (ip.Equals(IPAddress.Loopback) || bytes[0] == 10)
            {
                return null;
            }
        }

        return S.Validation_ApiBaseInsecure;
    }

    private static bool TryParseIp(string text, out IPAddress address)
    {
        address = IPAddress.None;
        if (text.Contains(':'))
        {
            return IPAddress.TryParse(text, out address!) && address.AddressFamily == AddressFamily.InterNetworkV6 && address.ScopeId == 0;
        }

        // IPAddress.TryParse accepts "1" or "1.2"; require four decimal octets.
        var octets = text.Split('.');
        if (octets.Length != 4)
        {
            return false;
        }

        foreach (var octet in octets)
        {
            // Leading zeros are rejected: some parsers read them as octal.
            if (octet.Length is 0 or > 3 || !octet.All(char.IsAsciiDigit) || (octet.Length > 1 && octet[0] == '0') ||
                int.Parse(octet, System.Globalization.CultureInfo.InvariantCulture) > 255)
            {
                return false;
            }
        }

        return IPAddress.TryParse(text, out address!);
    }
}
