using System.Text.Json.Nodes;

namespace Nover.Core.Tests.Fakes;

/// <summary>JSON objects shaped exactly like docs/IPC.md and docs/API.md (written by hand, not by our serializer).</summary>
public static class TestData
{
    public static JsonObject State(
        string state,
        bool loggedIn = true,
        bool isProtected = false,
        JsonObject? server = null,
        string? since = null,
        string? exitIp = null,
        bool killSwitchActive = false,
        JsonObject? error = null,
        string environment = "production",
        long rx = 0,
        long tx = 0,
        string? lastHandshake = null,
        string? tunnelIpv4 = null,
        int splitApps = 0) => new()
    {
        ["state"] = state,
        ["protected"] = isProtected,
        ["server"] = server?.DeepClone(),
        ["since"] = since,
        ["exit_ip"] = exitIp,
        ["tunnel_ipv4"] = tunnelIpv4,
        ["rx_bytes"] = rx,
        ["tx_bytes"] = tx,
        ["last_handshake"] = lastHandshake,
        ["kill_switch_active"] = killSwitchActive,
        ["split_apps"] = splitApps,
        ["error"] = error?.DeepClone(),
        ["logged_in"] = loggedIn,
        ["environment"] = environment,
    };

    public static JsonObject Server(
        string id,
        string countryCode,
        string country,
        string city,
        string status = "online",
        int? load = null,
        bool recommended = false,
        bool favorite = false,
        int? latency = null,
        double? latitude = null,
        double? longitude = null) => new()
    {
        ["id"] = id,
        ["country_code"] = countryCode,
        ["country"] = country,
        ["city"] = city,
        ["status"] = status,
        ["load"] = load,
        ["recommended"] = recommended,
        ["favorite"] = favorite,
        ["endpoint"] = $"{id}.example.net:51443",
        ["public_key"] = "q3V0b3RoZXJrZXlxM1YwYjNSb1pYSnJaWGt4TWpNPQ==",
        ["latitude"] = latitude,
        ["longitude"] = longitude,
        ["latency_ms"] = latency,
    };

    public static JsonArray Servers() => new()
    {
        Server("dk-cph-1", "DK", "Denmark", "Copenhagen", load: 40, recommended: true, latency: 12),
        Server("dk-cph-2", "DK", "Denmark", "Copenhagen", load: 20, latency: 9),
        Server("de-fra-1", "DE", "Germany", "Frankfurt", load: 10, recommended: true, latency: 25),
        Server("se-sto-1", "SE", "Sweden", "Stockholm", load: null, latency: null),
        Server("nl-ams-1", "NL", "Netherlands", "Amsterdam", status: "maintenance", load: 0, latency: 30),
    };

    public static JsonObject Settings(bool killSwitch = false, string dns = "nover", string? lastServerId = null, params string[] splitApps) => new()
    {
        ["auto_connect"] = false,
        ["kill_switch"] = killSwitch,
        ["allow_lan"] = true,
        ["dns"] = dns,
        ["custom_dns"] = new JsonArray(),
        ["last_server_id"] = lastServerId,
        ["api_base"] = "https://api.nover.test/v1",
        ["split_apps"] = Strings(splitApps),
    };

    private static JsonArray Strings(string[] values)
    {
        var array = new JsonArray();
        foreach (var value in values)
        {
            array.Add(value);
        }

        return array;
    }

    public static JsonObject Account(string status = "active", int devices = 2, int maxDevices = 5) => new()
    {
        ["user"] = new JsonObject
        {
            ["id"] = "6f1c2c1e-0000-4000-8000-000000000001",
            ["email"] = "user@example.com",
            ["email_verified"] = true,
            ["role"] = "user",
            ["created_at"] = "2026-01-02T03:04:05Z",
        },
        ["subscription"] = new JsonObject
        {
            ["status"] = status,
            ["plan"] = new JsonObject { ["id"] = "plan-1", ["name"] = "Standard" },
            ["current_period_end"] = "2027-01-01T00:00:00Z",
        },
        ["limits"] = new JsonObject { ["max_devices"] = maxDevices },
        ["devices"] = devices,
        ["device"] = Device("dev-this", "Workstation", "windows"),
    };

    public static JsonObject Device(string id, string name, string platform) => new()
    {
        ["id"] = id,
        ["name"] = name,
        ["platform"] = platform,
        ["public_key"] = "q3V0b3RoZXJrZXlxM1YwYjNSb1pYSnJaWGt4TWpNPQ==",
        ["ipv4"] = "10.64.0.2",
        ["ipv6"] = "fd6e:6f76:6572::2",
        ["created_at"] = "2026-03-01T12:00:00Z",
    };

    public static JsonArray Devices() => new()
    {
        Device("dev-this", "Workstation", "windows"),
        Device("dev-phone", "Pixel 8", "android"),
    };

    public static JsonObject Error(string code, string message) => new() { ["code"] = code, ["message"] = message };
}
