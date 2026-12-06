using System.Text.Json.Serialization;

namespace Nover.Core.Models;

// Objects exchanged with noverd. Field names follow docs/IPC.md and docs/API.md
// exactly; every name is spelled out with [JsonPropertyName] so that the wire
// format does not depend on a naming policy. Unknown fields are ignored and
// missing fields keep their defaults, so a newer noverd does not break the app.

/// <summary>Connection state reported by noverd (IPC.md "State").</summary>
public sealed class DaemonState
{
    [JsonPropertyName("state")] public string StateName { get; init; } = ConnectionStates.DisconnectedName;
    [JsonPropertyName("protected")] public bool Protected { get; init; }
    [JsonPropertyName("server")] public ServerView? Server { get; init; }
    [JsonPropertyName("since"), JsonConverter(typeof(LenientTimestampConverter))] public DateTimeOffset? Since { get; init; }
    [JsonPropertyName("exit_ip")] public string? ExitIp { get; init; }
    [JsonPropertyName("tunnel_ipv4")] public string? TunnelIpv4 { get; init; }
    [JsonPropertyName("rx_bytes")] public long RxBytes { get; init; }
    [JsonPropertyName("tx_bytes")] public long TxBytes { get; init; }
    [JsonPropertyName("last_handshake"), JsonConverter(typeof(LenientTimestampConverter))] public DateTimeOffset? LastHandshake { get; init; }
    [JsonPropertyName("kill_switch_active")] public bool KillSwitchActive { get; init; }
    /// <summary>Programs and folders that bypass the tunnel in this connection (split tunnelling).</summary>
    [JsonPropertyName("split_apps")] public int SplitApps { get; init; }
    [JsonPropertyName("error")] public ErrorInfo? Error { get; init; }
    [JsonPropertyName("logged_in")] public bool LoggedIn { get; init; }
    [JsonPropertyName("environment")] public string? Environment { get; init; }

    [JsonIgnore] public ConnectionState Kind => ConnectionStates.Parse(StateName);

    /// <summary>
    /// The only condition under which any UI may say "Protected": noverd reports
    /// <c>protected == true</c> and the state is <c>connected</c>.
    /// </summary>
    [JsonIgnore] public bool IsProtected => Protected && Kind == ConnectionState.Connected;

    public static DaemonState Initial { get; } = new();
}

public sealed class ErrorInfo
{
    [JsonPropertyName("code")] public string? Code { get; init; }
    [JsonPropertyName("message")] public string? Message { get; init; }
}

/// <summary>API Server plus the latency measured by noverd.</summary>
public sealed class ServerView
{
    [JsonPropertyName("id")] public string Id { get; init; } = "";
    [JsonPropertyName("country_code")] public string CountryCode { get; init; } = "";
    [JsonPropertyName("country")] public string Country { get; init; } = "";
    [JsonPropertyName("city")] public string City { get; init; } = "";
    [JsonPropertyName("status")] public string Status { get; init; } = ServerStatuses.Offline;
    [JsonPropertyName("load")] public int? Load { get; init; }
    [JsonPropertyName("recommended")] public bool Recommended { get; init; }
    [JsonPropertyName("favorite")] public bool Favorite { get; init; }
    [JsonPropertyName("endpoint")] public string? Endpoint { get; init; }
    [JsonPropertyName("public_key")] public string? PublicKey { get; init; }

    /// <summary>Map position entered by an administrator; null when none was entered (never guessed).</summary>
    [JsonPropertyName("latitude")] public double? Latitude { get; init; }

    [JsonPropertyName("longitude")] public double? Longitude { get; init; }

    [JsonPropertyName("latency_ms")] public int? LatencyMs { get; init; }

    [JsonIgnore] public bool IsOnline => string.Equals(Status, ServerStatuses.Online, StringComparison.Ordinal);

    public ServerView With(bool? favorite = null) => new()
    {
        Id = Id, CountryCode = CountryCode, Country = Country, City = City, Status = Status,
        Load = Load, Recommended = Recommended, Favorite = favorite ?? Favorite,
        Endpoint = Endpoint, PublicKey = PublicKey, Latitude = Latitude, Longitude = Longitude, LatencyMs = LatencyMs,
    };
}

public static class ServerStatuses
{
    public const string Online = "online";
    public const string Offline = "offline";
    public const string Maintenance = "maintenance";
}

public sealed class ServerList
{
    private readonly List<ServerView> _servers = new();

    /// <summary>Never null: a JSON <c>null</c> reads as an empty list.</summary>
    [JsonPropertyName("servers")] public List<ServerView> Servers { get => _servers; init => _servers = value ?? new(); }
    [JsonPropertyName("updated_at"), JsonConverter(typeof(LenientTimestampConverter))] public DateTimeOffset? UpdatedAt { get; init; }
}

public sealed class User
{
    [JsonPropertyName("id")] public string Id { get; init; } = "";
    [JsonPropertyName("email")] public string Email { get; init; } = "";
    [JsonPropertyName("email_verified")] public bool EmailVerified { get; init; }
    [JsonPropertyName("role")] public string? Role { get; init; }
    [JsonPropertyName("created_at"), JsonConverter(typeof(LenientTimestampConverter))] public DateTimeOffset? CreatedAt { get; init; }
}

public sealed class Plan
{
    [JsonPropertyName("id")] public string Id { get; init; } = "";
    [JsonPropertyName("name")] public string Name { get; init; } = "";
}

public sealed class Subscription
{
    [JsonPropertyName("status")] public string Status { get; init; } = SubscriptionStatuses.None;
    [JsonPropertyName("plan")] public Plan? Plan { get; init; }
    [JsonPropertyName("current_period_end"), JsonConverter(typeof(LenientTimestampConverter))] public DateTimeOffset? CurrentPeriodEnd { get; init; }
}

public static class SubscriptionStatuses
{
    public const string Active = "active";
    public const string Expired = "expired";
    public const string Canceled = "canceled";
    public const string None = "none";
}

public sealed class AccountLimits
{
    [JsonPropertyName("max_devices")] public int MaxDevices { get; init; }
}

/// <summary>API Account plus this computer's device (IPC.md "Account").</summary>
public sealed class Account
{
    [JsonPropertyName("user")] public User User { get; init; } = new();
    [JsonPropertyName("subscription")] public Subscription Subscription { get; init; } = new();
    [JsonPropertyName("limits")] public AccountLimits Limits { get; init; } = new();
    [JsonPropertyName("devices")] public int Devices { get; init; }
    [JsonPropertyName("device")] public Device? Device { get; init; }
}

public sealed class Device
{
    [JsonPropertyName("id")] public string Id { get; init; } = "";
    [JsonPropertyName("name")] public string Name { get; init; } = "";
    [JsonPropertyName("platform")] public string Platform { get; init; } = "";
    [JsonPropertyName("public_key")] public string? PublicKey { get; init; }
    [JsonPropertyName("ipv4")] public string? Ipv4 { get; init; }
    [JsonPropertyName("ipv6")] public string? Ipv6 { get; init; }
    [JsonPropertyName("created_at"), JsonConverter(typeof(LenientTimestampConverter))] public DateTimeOffset? CreatedAt { get; init; }
}

public sealed class DeviceList
{
    private readonly List<Device> _devices = new();

    /// <summary>Never null: a JSON <c>null</c> reads as an empty list.</summary>
    [JsonPropertyName("devices")] public List<Device> Devices { get => _devices; init => _devices = value ?? new(); }
}

/// <summary>noverd settings (IPC.md "Settings").</summary>
public sealed class DaemonSettings
{
    [JsonPropertyName("auto_connect")] public bool AutoConnect { get; init; }
    [JsonPropertyName("kill_switch")] public bool KillSwitch { get; init; }
    [JsonPropertyName("allow_lan")] public bool AllowLan { get; init; }
    [JsonPropertyName("dns")] public string Dns { get; init; } = DnsModes.Nover;
    private readonly List<string> _customDns = new();
    private readonly List<string> _splitApps = new();

    /// <summary>Never null: a JSON <c>null</c> reads as an empty list.</summary>
    [JsonPropertyName("custom_dns")] public List<string> CustomDns { get => _customDns; init => _customDns = value ?? new(); }
    [JsonPropertyName("last_server_id")] public string? LastServerId { get; init; }
    [JsonPropertyName("api_base")] public string? ApiBase { get; init; }
    /// <summary>Programs (full .exe paths) and folders whose traffic bypasses the tunnel. Never null.</summary>
    [JsonPropertyName("split_apps")] public List<string> SplitApps { get => _splitApps; init => _splitApps = value ?? new(); }
}

public static class DnsModes
{
    public const string Nover = "nover";
    public const string Custom = "custom";
}

/// <summary>A subset of <see cref="DaemonSettings"/> for <c>settings_set</c>; null fields are not sent.</summary>
public sealed class SettingsPatch
{
    [JsonPropertyName("auto_connect")] public bool? AutoConnect { get; init; }
    [JsonPropertyName("kill_switch")] public bool? KillSwitch { get; init; }
    [JsonPropertyName("allow_lan")] public bool? AllowLan { get; init; }
    [JsonPropertyName("dns")] public string? Dns { get; init; }
    [JsonPropertyName("custom_dns")] public List<string>? CustomDns { get; init; }
    [JsonPropertyName("api_base")] public string? ApiBase { get; init; }
    [JsonPropertyName("split_apps")] public List<string>? SplitApps { get; init; }
}

public sealed class HelloResult
{
    [JsonPropertyName("daemon_version")] public string? DaemonVersion { get; init; }
    [JsonPropertyName("api_base")] public string? ApiBase { get; init; }
    [JsonPropertyName("environment")] public string? Environment { get; init; }

    [JsonIgnore] public bool IsDevelopment => Environments.IsDevelopment(Environment);
}

public static class Environments
{
    public const string Production = "production";
    public const string Development = "development";

    public static bool IsDevelopment(string? environment) =>
        string.Equals(environment, Development, StringComparison.OrdinalIgnoreCase);
}

// ---- request parameter objects ----

public sealed class EmptyParams
{
    public static EmptyParams Instance { get; } = new();
}

/// <summary>Result of methods that return <c>{}</c>; its content is ignored.</summary>
public sealed class EmptyResult
{
}

public sealed class HelloParams
{
    [JsonPropertyName("client")] public string Client { get; init; } = "windows-app";
    [JsonPropertyName("version")] public string Version { get; init; } = "";
}

public sealed class CredentialsParams
{
    [JsonPropertyName("email")] public string Email { get; init; } = "";
    [JsonPropertyName("password")] public string Password { get; init; } = "";
}

public sealed class EmailParams
{
    [JsonPropertyName("email")] public string Email { get; init; } = "";
}

public sealed class PasswordResetConfirmParams
{
    [JsonPropertyName("email")] public string Email { get; init; } = "";
    [JsonPropertyName("code")] public string Code { get; init; } = "";
    [JsonPropertyName("new_password")] public string NewPassword { get; init; } = "";
}

public sealed class ServersParams
{
    [JsonPropertyName("refresh")] public bool Refresh { get; init; }
}

public sealed class FavoriteParams
{
    [JsonPropertyName("server_id")] public string ServerId { get; init; } = "";
    [JsonPropertyName("favorite")] public bool Favorite { get; init; }
}

public sealed class ConnectParams
{
    /// <summary>Empty string = let noverd pick the recommended server.</summary>
    [JsonPropertyName("server_id")] public string ServerId { get; init; } = "";
}

public sealed class IdParams
{
    [JsonPropertyName("id")] public string Id { get; init; } = "";
}
