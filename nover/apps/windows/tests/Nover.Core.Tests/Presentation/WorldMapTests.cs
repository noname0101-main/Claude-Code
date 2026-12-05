using System.Globalization;
using System.Text.Json;
using Nover.Core.Localization;
using Nover.Core.Models;
using Nover.Core.Presentation;

namespace Nover.Core.Tests.Presentation;

public sealed class WorldMapTests
{
    private static readonly ReswLocalizer En = new(ReswLocalizer.English);

    private static ServerView Server(string id, double? lat, double? lon, string status = "online", int? latency = null, int? load = null, string city = "Copenhagen") =>
        new() { Id = id, CountryCode = "DK", Country = "Denmark", City = city, Status = status, Latitude = lat, Longitude = lon, LatencyMs = latency, Load = load };

    private static DaemonState State(string name, ServerView? server, bool isProtected = false) =>
        new() { StateName = name, Protected = isProtected, LoggedIn = true, Server = server };

    [Fact]
    public void Location_is_read_from_the_server_object_and_null_when_missing()
    {
        var ctx = NoverJsonContext.Default;
        var placed = JsonSerializer.Deserialize("""{"id":"x","latitude":55.6761,"longitude":12.5683}""", ctx.ServerView)!;
        Assert.Equal(55.6761, placed.Latitude);
        Assert.Equal(12.5683, placed.Longitude);
        var unplaced = JsonSerializer.Deserialize("""{"id":"y","latitude":null}""", ctx.ServerView)!;
        Assert.Null(unplaced.Latitude);
        Assert.Null(unplaced.Longitude);
        Assert.Equal(12.5683, placed.With(favorite: true).Longitude);
    }

    [Theory]
    [InlineData(84, -180, 0, 0)]
    [InlineData(-58, 180, 1, 1)]
    [InlineData(13, 0, 0.5, 0.5)]
    [InlineData(89.9, 0, 0.5, 0)] // beyond the picture: drawn at its edge
    [InlineData(-80, 0, 0.5, 1)]
    public void Projection_matches_the_map_picture(double lat, double lon, double x, double y)
    {
        var p = WorldMapProjection.Project(lat, lon)!.Value;
        Assert.Equal(x, p.X, 6);
        Assert.Equal(y, p.Y, 6);
    }

    [Theory]
    [InlineData(null, 12.0)]
    [InlineData(55.0, null)]
    [InlineData(91.0, 0.0)]
    [InlineData(0.0, -180.5)]
    [InlineData(double.NaN, 0.0)]
    [InlineData(0.0, double.PositiveInfinity)]
    public void Missing_or_invalid_coordinates_are_not_placed(double? lat, double? lon) =>
        Assert.Null(WorldMapProjection.Project(lat, lon));

    [Fact]
    public void Only_servers_with_a_location_are_placed_and_the_rest_are_counted()
    {
        var picture = WorldMapPresenter.Build(new[]
        {
            Server("dk-cph-1", 55.68, 12.57, latency: 12, load: 40),
            Server("se-sto-1", null, null),
            Server("nl-ams-1", null, 4.9),
        }, State("disconnected", null), null, En);

        var marker = Assert.Single(picture.Markers);
        Assert.Equal(2, picture.Unplaced);
        Assert.Equal("dk-cph-1", marker.Key);
        Assert.Equal(MapMarkerKind.Available, marker.Kind);
        Assert.Equal(ColorToken.TextPrimary, marker.Color);
        Assert.Equal("dk-cph-1", marker.ConnectServerId);
        Assert.Equal("Copenhagen, Denmark\nLatency 12 ms · load 40%", marker.ToolTip);
        Assert.Equal("Connect to Copenhagen, Denmark", marker.AccessibleName);
        Assert.Equal("Connect to Copenhagen, Denmark", marker.MenuText);
    }

    [Fact]
    public void Servers_at_the_same_place_share_one_marker_that_connects_to_the_best_online_one()
    {
        var picture = WorldMapPresenter.Build(new[]
        {
            Server("dk-cph-1", 55.68, 12.57, status: "maintenance"),
            Server("dk-cph-2", 55.68, 12.57, latency: 30),
            Server("dk-cph-3", 55.68, 12.57, latency: 9),
        }, null, "dk-cph-2", En);

        var marker = Assert.Single(picture.Markers);
        Assert.Equal("dk-cph-3", marker.ConnectServerId);
        Assert.True(marker.IsSelected);
        Assert.Equal(
            "Copenhagen, Denmark\nLatency 9 ms · load —\nLatency 30 ms · load —\nMaintenance · Latency — · load —",
            marker.ToolTip);
    }

    [Fact]
    public void A_place_with_nothing_online_cannot_be_clicked()
    {
        var marker = Assert.Single(WorldMapPresenter.Build(new[] { Server("x", 1, 1, status: "offline") }, null, null, En).Markers);
        Assert.Equal(MapMarkerKind.Unavailable, marker.Kind);
        Assert.Equal(ColorToken.TextTertiary, marker.Color);
        Assert.Null(marker.ConnectServerId);
        Assert.Equal("Copenhagen, Denmark", marker.AccessibleName);
        Assert.Equal("Copenhagen, Denmark · Offline", marker.MenuText);
        Assert.Contains("Offline", marker.ToolTip);
    }

    [Fact]
    public void Nearby_places_are_offered_together_nearest_first()
    {
        var picture = WorldMapPresenter.Build(new[]
        {
            Server("dk-cph", 55.68, 12.57),
            Server("se-sto", 59.33, 18.07, city: "Stockholm"),
            Server("nl-ams", 52.37, 4.90, city: "Amsterdam"),
            Server("us-nyc", 40.71, -74.01, city: "New York"),
        }, null, null, En);
        var cph = picture.Markers.Single(m => m.Key == "dk-cph");

        // A 750 × 296 px map and the 21 px reach of a 28 px marker: the European cities overlap.
        Assert.Equal(new[] { "dk-cph", "se-sto", "nl-ams" }, WorldMapPresenter.Near(picture.Markers, cph, 750, 296, 21).Select(m => m.Key));
        Assert.Equal(new[] { "dk-cph" }, WorldMapPresenter.Near(picture.Markers, cph, 4000, 1578, 21).Select(m => m.Key));
    }

    [Theory]
    [InlineData("connecting", false, ColorToken.Warning, "Connecting")]
    [InlineData("connected", false, ColorToken.Warning, "Verifying connection")]
    [InlineData("reconnecting", false, ColorToken.Warning, "Reconnecting")]
    [InlineData("connected", true, ColorToken.Success, "Connected")]
    public void The_place_in_use_says_connected_only_when_protected(string state, bool isProtected, ColorToken color, string label)
    {
        var cph = Server("dk-cph-1", 55.68, 12.57, latency: 9);
        var fra = Server("de-fra-1", 50.11, 8.68, latency: 20, city: "Frankfurt");
        var picture = WorldMapPresenter.Build(new[] { cph, fra }, State(state, cph, isProtected), null, En);

        var inUse = picture.Markers[^1]; // drawn on top
        Assert.Equal("dk-cph-1", inUse.Key);
        Assert.Equal(MapMarkerKind.InUse, inUse.Kind);
        Assert.Equal(color, inUse.Color);
        Assert.Null(inUse.ConnectServerId);
        Assert.Equal($"Copenhagen, Denmark · {label}", inUse.MenuText);
        Assert.StartsWith($"Copenhagen, Denmark\n{label} · Latency 9 ms", inUse.ToolTip);
        Assert.Equal(MapMarkerKind.Available, picture.Markers[0].Kind);
    }

    [Fact]
    public void Same_input_gives_an_equal_picture()
    {
        var servers = new[] { Server("a", 1, 2), Server("b", 3, 4, status: "offline") };
        Assert.True(WorldMapPresenter.Build(servers, null, "a", En).SameAs(WorldMapPresenter.Build(servers, null, "a", En)));
        Assert.False(WorldMapPresenter.Build(servers, null, "a", En).SameAs(WorldMapPresenter.Build(servers, null, "b", En)));
    }

    [Theory]
    [InlineData(null, "en-US", "—")]
    [InlineData(-1.0, "en-US", "—")]
    [InlineData(0.0, "en-US", "0 kbit/s")]
    [InlineData(512_000.0, "en-US", "512 kbit/s")]
    [InlineData(24_123_456.0, "en-US", "24.1 Mbit/s")]
    [InlineData(24_123_456.0, "da-DK", "24,1 Mbit/s")]
    [InlineData(312_000_000.0, "en-US", "312 Mbit/s")]
    [InlineData(1_250_000_000.0, "en-US", "1.25 Gbit/s")]
    public void Bit_rates(double? bits, string culture, string expected) =>
        Assert.Equal(expected, Formatters.BitRate(bits, CultureInfo.GetCultureInfo(culture)));
}

public sealed class ThroughputMeterTests
{
    private static readonly DateTimeOffset T0 = new(2026, 12, 5, 12, 0, 0, TimeSpan.Zero);
    private static readonly ServerView Cph = new() { Id = "dk-cph-1", Status = "online" };

    private static DaemonState S(long rx, long tx, string state = "connected", bool isProtected = true, ServerView? server = null) =>
        new() { StateName = state, Protected = isProtected, LoggedIn = true, Server = server ?? Cph, RxBytes = rx, TxBytes = tx };

    [Fact]
    public void Speed_is_the_change_in_the_byte_counters_over_time()
    {
        var meter = new ThroughputMeter();
        meter.Update(S(1_000_000, 100_000), T0);
        Assert.Null(meter.Current(T0)); // one sample is not a speed

        meter.Update(S(3_500_000, 350_000), T0.AddSeconds(2));
        var speed = meter.Current(T0.AddSeconds(2))!;
        Assert.Equal(10_000_000, speed.DownBitsPerSecond, 3);
        Assert.Equal(1_000_000, speed.UpBitsPerSecond, 3);

        // Idle tunnel: counters unchanged → 0, which is a real measurement.
        meter.Update(S(3_500_000, 350_000), T0.AddSeconds(4));
        Assert.Equal(0, meter.Current(T0.AddSeconds(4))!.DownBitsPerSecond);
    }

    [Fact]
    public void The_same_state_object_is_counted_once_and_old_values_expire()
    {
        var meter = new ThroughputMeter();
        var second = S(2_000_000, 0);
        meter.Update(S(0, 0), T0);
        meter.Update(second, T0.AddSeconds(2));
        meter.Update(second, T0.AddSeconds(3)); // a refresh for another reason, same event
        Assert.Equal(8_000_000, meter.Current(T0.AddSeconds(3))!.DownBitsPerSecond, 3);
        Assert.Null(meter.Current(T0.AddSeconds(2) + ThroughputMeter.StaleAfter + TimeSpan.FromSeconds(1)));
    }

    [Fact]
    public void Samples_too_close_together_wait_for_the_next_one()
    {
        var meter = new ThroughputMeter();
        meter.Update(S(0, 0), T0);
        meter.Update(S(100_000, 0), T0.AddMilliseconds(100));
        Assert.Null(meter.Current(T0.AddMilliseconds(100)));
        meter.Update(S(1_000_000, 0), T0.AddSeconds(2));
        Assert.Equal(4_000_000, meter.Current(T0.AddSeconds(2))!.DownBitsPerSecond, 3);
    }

    [Theory]
    [InlineData("connected", false)]
    [InlineData("reconnecting", true)]
    [InlineData("connecting", false)]
    [InlineData("disconnected", false)]
    public void Nothing_is_reported_unless_protected(string state, bool isProtected)
    {
        var meter = new ThroughputMeter();
        meter.Update(S(0, 0), T0);
        meter.Update(S(1_000_000, 0), T0.AddSeconds(2));
        meter.Update(S(2_000_000, 0, state, isProtected), T0.AddSeconds(3));
        Assert.Null(meter.Current(T0.AddSeconds(3)));
        // Back to protected: starts over instead of using the old baseline.
        meter.Update(S(3_000_000, 0), T0.AddSeconds(4));
        Assert.Null(meter.Current(T0.AddSeconds(4)));
    }

    [Fact]
    public void A_new_server_or_reset_counters_start_over()
    {
        var meter = new ThroughputMeter();
        meter.Update(S(5_000_000, 0), T0);
        meter.Update(S(1_000, 0), T0.AddSeconds(2)); // counters went back: a new tunnel
        Assert.Null(meter.Current(T0.AddSeconds(2)));
        meter.Update(S(9_000, 0, server: new ServerView { Id = "de-fra-1", Status = "online" }), T0.AddSeconds(4));
        Assert.Null(meter.Current(T0.AddSeconds(4)));
    }
}
