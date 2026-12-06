using System.Text;
using System.Text.Json;
using Nover.Core.Ipc;
using Nover.Core.Models;

namespace Nover.Core.Tests.Ipc;

public sealed class LineFramerTests
{
    [Fact]
    public void Splits_multiple_lines_and_keeps_the_rest()
    {
        var framer = new LineFramer(1024);
        var lines = framer.Push(Encoding.UTF8.GetBytes("{\"a\":1}\n{\"b\":2}\n{\"c\""));
        Assert.Equal(new[] { "{\"a\":1}", "{\"b\":2}" }, lines.Select(l => Encoding.UTF8.GetString(l)));
        Assert.Equal(4, framer.Pending);

        lines = framer.Push(Encoding.UTF8.GetBytes(":3}\n"));
        Assert.Equal("{\"c\":3}", Encoding.UTF8.GetString(Assert.Single(lines)));
        Assert.Equal(0, framer.Pending);
    }

    [Fact]
    public void Skips_empty_lines_and_strips_carriage_returns()
    {
        var framer = new LineFramer(1024);
        var lines = framer.Push(Encoding.UTF8.GetBytes("\n\r\n{}\r\n\n"));
        Assert.Equal("{}", Encoding.UTF8.GetString(Assert.Single(lines)));
    }

    [Fact]
    public void Accepts_a_line_of_exactly_the_limit()
    {
        var framer = new LineFramer(16);
        var lines = framer.Push(Encoding.UTF8.GetBytes(new string('x', 16) + "\n"));
        Assert.Single(lines);
    }

    [Fact]
    public void Rejects_a_line_over_the_limit_even_without_newline()
    {
        var framer = new LineFramer(16);
        var ex = Assert.Throws<IpcException>(() => framer.Push(Encoding.UTF8.GetBytes(new string('x', 17))));
        Assert.Equal(ErrorCodes.ProtocolError, ex.Code);
    }

    [Fact]
    public void Byte_by_byte_input_produces_the_same_lines()
    {
        var framer = new LineFramer(64);
        var all = new List<string>();
        foreach (var b in Encoding.UTF8.GetBytes("{\"x\":\"æøå\"}\n{\"y\":2}\n"))
        {
            all.AddRange(framer.Push(new[] { b }).Select(l => Encoding.UTF8.GetString(l)));
        }

        Assert.Equal(new[] { "{\"x\":\"æøå\"}", "{\"y\":2}" }, all);
    }
}

public sealed class ModelTests
{
    private static NoverJsonContext Ctx => NoverJsonContext.Default;

    [Fact]
    public void Full_state_from_noverd_is_parsed()
    {
        const string json = """
            {"state":"connected","protected":true,
             "server":{"id":"dk-cph-1","country_code":"DK","country":"Denmark","city":"Copenhagen","status":"online",
                       "load":37,"recommended":true,"favorite":false,"endpoint":"dk-cph-1.example.net:51443","public_key":"k","latency_ms":14},
             "since":"2026-12-04T10:00:00.123456789Z","exit_ip":"203.0.113.9","tunnel_ipv4":"10.64.0.2",
             "rx_bytes":123456789012,"tx_bytes":42,"last_handshake":"2026-12-04T10:00:05Z",
             "kill_switch_active":true,"error":null,"logged_in":true,"environment":"development","future_field":[1,2]}
            """;
        var state = JsonSerializer.Deserialize(json, Ctx.DaemonState)!;
        Assert.Equal(ConnectionState.Connected, state.Kind);
        Assert.True(state.IsProtected);
        Assert.Equal("dk-cph-1", state.Server!.Id);
        Assert.Equal(14, state.Server.LatencyMs);
        Assert.Equal(37, state.Server.Load);
        // Nine fractional digits (Go's RFC3339Nano) are rounded to .NET's 100 ns ticks.
        var expected = new DateTimeOffset(2026, 12, 4, 10, 0, 0, TimeSpan.Zero).AddTicks(1234567);
        Assert.InRange((state.Since!.Value - expected).Ticks, 0, 1);
        Assert.Equal("203.0.113.9", state.ExitIp);
        Assert.Equal(123456789012L, state.RxBytes);
        Assert.True(state.KillSwitchActive);
        Assert.True(Environments.IsDevelopment(state.Environment));
    }

    [Theory]
    [InlineData("disconnected", ConnectionState.Disconnected)]
    [InlineData("connecting", ConnectionState.Connecting)]
    [InlineData("connected", ConnectionState.Connected)]
    [InlineData("reconnecting", ConnectionState.Reconnecting)]
    [InlineData("disconnecting", ConnectionState.Disconnecting)]
    [InlineData("error", ConnectionState.Error)]
    [InlineData("hibernating", ConnectionState.Unknown)]
    public void State_names_map_to_kinds(string name, ConnectionState expected) =>
        Assert.Equal(expected, ConnectionStates.Parse(name));

    [Fact]
    public void Protected_flag_outside_connected_is_not_protection()
    {
        var state = JsonSerializer.Deserialize("""{"state":"reconnecting","protected":true}""", Ctx.DaemonState)!;
        Assert.False(state.IsProtected);
    }

    [Fact]
    public void Null_lists_read_as_empty_lists()
    {
        // Go writes an empty slice as null; the Windows app closed on one.
        var settings = JsonSerializer.Deserialize("""{"dns":"nover","custom_dns":null,"split_apps":null}""", Ctx.DaemonSettings)!;
        Assert.Empty(settings.CustomDns);
        Assert.Empty(settings.SplitApps);
        Assert.Empty(JsonSerializer.Deserialize("""{"servers":null}""", Ctx.ServerList)!.Servers);
        Assert.Empty(JsonSerializer.Deserialize("""{"devices":null}""", Ctx.DeviceList)!.Devices);
    }

    [Fact]
    public void Missing_and_null_fields_keep_safe_defaults()
    {
        var state = JsonSerializer.Deserialize("""{"state":"disconnected","server":null,"since":null,"load":null}""", Ctx.DaemonState)!;
        Assert.False(state.Protected);
        Assert.Null(state.Server);
        Assert.Null(state.Since);
        Assert.False(state.LoggedIn);

        var server = JsonSerializer.Deserialize("""{"id":"x","load":null,"latency_ms":null}""", Ctx.ServerView)!;
        Assert.Null(server.Load);
        Assert.Null(server.LatencyMs);
        Assert.False(server.IsOnline);
    }

    [Theory]
    [InlineData("2026-12-04T10:00:00Z", true)]
    [InlineData("2026-12-04T10:00:00.5Z", true)]
    [InlineData("2026-12-04T10:00:00.123456789Z", true)]
    [InlineData("2026-12-04T12:00:00+02:00", true)]
    [InlineData("0001-01-01T00:00:00Z", false)]
    [InlineData("not a date", false)]
    [InlineData("", false)]
    public void Timestamps_are_parsed_leniently(string text, bool expectValue)
    {
        var value = LenientTimestampConverter.TryParse(text);
        Assert.Equal(expectValue, value.HasValue);
        if (expectValue)
        {
            Assert.Equal(new DateTime(2026, 12, 4), value!.Value.UtcDateTime.Date);
            Assert.Equal(10, value.Value.UtcDateTime.Hour);
        }
    }

    [Fact]
    public void Bad_timestamp_does_not_fail_the_whole_message()
    {
        var state = JsonSerializer.Deserialize("""{"state":"connected","protected":true,"since":12345}""", Ctx.DaemonState)!;
        Assert.Null(state.Since);
        Assert.True(state.IsProtected);
    }

    [Fact]
    public void Account_with_device_is_parsed()
    {
        var account = JsonSerializer.Deserialize(Fakes.TestData.Account().ToJsonString(), Ctx.Account)!;
        Assert.Equal("user@example.com", account.User.Email);
        Assert.Equal(SubscriptionStatuses.Active, account.Subscription.Status);
        Assert.Equal("Standard", account.Subscription.Plan!.Name);
        Assert.Equal(5, account.Limits.MaxDevices);
        Assert.Equal("dev-this", account.Device!.Id);
    }

    [Fact]
    public void Settings_round_trip_uses_ipc_names()
    {
        var json = JsonSerializer.Serialize(new DaemonSettings { KillSwitch = true, Dns = DnsModes.Custom, CustomDns = new() { "9.9.9.9" } }, Ctx.DaemonSettings);
        Assert.Contains("\"kill_switch\":true", json);
        Assert.Contains("\"custom_dns\":[\"9.9.9.9\"]", json);
        Assert.Contains("\"allow_lan\":false", json);
        Assert.DoesNotContain("\"last_server_id\"", json); // null is not written
    }
}
