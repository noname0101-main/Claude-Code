using System.Globalization;
using Nover.Core.Ipc;
using Nover.Core.Localization;
using Nover.Core.Models;
using Nover.Core.Presentation;
using Nover.Core.Validation;

namespace Nover.Core.Tests.Presentation;

public sealed class ConnectionPresenterTests
{
    private static DaemonState State(string name, bool isProtected = false, bool loggedIn = true) =>
        new() { StateName = name, Protected = isProtected, LoggedIn = loggedIn };

    [Theory]
    [InlineData("disconnected", false, S.Status_NotProtected, ColorToken.TextSecondary, PrimaryAction.Connect, true)]
    [InlineData("connecting", false, S.Status_Connecting, ColorToken.Warning, PrimaryAction.Cancel, true)]
    [InlineData("connected", false, S.Status_Verifying, ColorToken.Warning, PrimaryAction.Cancel, true)]
    [InlineData("connected", true, S.Status_Protected, ColorToken.Success, PrimaryAction.Disconnect, true)]
    [InlineData("reconnecting", false, S.Status_Reconnecting, ColorToken.Warning, PrimaryAction.Disconnect, true)]
    [InlineData("reconnecting", true, S.Status_Reconnecting, ColorToken.Warning, PrimaryAction.Disconnect, true)]
    [InlineData("disconnecting", false, S.Status_Disconnecting, ColorToken.TextSecondary, PrimaryAction.None, false)]
    [InlineData("error", false, S.Status_Error, ColorToken.Danger, PrimaryAction.Connect, true)]
    [InlineData("something-new", true, S.Status_Unknown, ColorToken.TextSecondary, PrimaryAction.None, false)]
    public void Maps_every_state(string name, bool isProtected, string label, ColorToken color, PrimaryAction action, bool enabled)
    {
        var p = ConnectionPresenter.Present(State(name, isProtected), serviceReady: true, requestInFlight: false);
        Assert.Equal(label, p.LabelKey);
        Assert.Equal(color, p.Color);
        Assert.Equal(action, p.Action);
        Assert.Equal(enabled, p.ActionEnabled);
    }

    [Theory]
    [InlineData("disconnected")]
    [InlineData("connecting")]
    [InlineData("connected")]
    [InlineData("reconnecting")]
    [InlineData("disconnecting")]
    [InlineData("error")]
    public void Protected_label_requires_connected_and_protected_true(string name)
    {
        foreach (var isProtected in new[] { false, true })
        {
            var p = ConnectionPresenter.Present(State(name, isProtected), true, false);
            var shouldBeProtected = name == "connected" && isProtected;
            Assert.Equal(shouldBeProtected, p.IsProtected);
            Assert.Equal(shouldBeProtected, p.LabelKey == S.Status_Protected);
        }
    }

    [Theory]
    [InlineData("connected", true, S.Servers_Current, ColorToken.Success)]
    [InlineData("connected", false, S.Status_Verifying, ColorToken.Warning)]
    [InlineData("connecting", false, S.Status_Connecting, ColorToken.Warning)]
    [InlineData("connecting", true, S.Status_Connecting, ColorToken.Warning)]
    [InlineData("reconnecting", true, S.Status_Reconnecting, ColorToken.Warning)]
    [InlineData("disconnecting", false, S.Status_Disconnecting, ColorToken.TextSecondary)]
    [InlineData("disconnected", false, null, ColorToken.TextSecondary)]
    [InlineData("error", false, null, ColorToken.TextSecondary)]
    [InlineData("something-new", true, null, ColorToken.TextSecondary)]
    public void Server_marker_says_connected_only_when_protected(string name, bool isProtected, string? label, ColorToken color)
    {
        var marker = ConnectionPresenter.MarkerFor(State(name, isProtected));
        Assert.Equal(label, marker?.LabelKey);
        if (marker is not null)
        {
            Assert.Equal(color, marker.Color);
        }
    }

    [Fact]
    public void Request_in_flight_disables_the_button()
    {
        foreach (var name in new[] { "disconnected", "connecting", "connected", "error" })
        {
            Assert.False(ConnectionPresenter.Present(State(name, true), true, requestInFlight: true).ActionEnabled);
        }
    }

    [Fact]
    public void Service_unavailable_never_shows_protected()
    {
        var p = ConnectionPresenter.Present(State("connected", true), serviceReady: false, requestInFlight: false);
        Assert.Equal(S.Status_ServiceUnavailable, p.LabelKey);
        Assert.False(p.IsProtected);
        Assert.False(p.ActionEnabled);
    }

    [Fact]
    public void Signed_out_has_no_action()
    {
        var p = ConnectionPresenter.Present(State("disconnected", loggedIn: false), true, false);
        Assert.Equal(PrimaryAction.None, p.Action);
        Assert.False(p.ActionEnabled);
    }
}

public sealed class FormatterTests
{
    private static readonly ReswLocalizer En = new(ReswLocalizer.English);
    private static readonly ReswLocalizer Da = new(ReswLocalizer.Danish);

    [Theory]
    [InlineData(0, "00:00:00")]
    [InlineData(59, "00:00:59")]
    [InlineData(5149, "01:25:49")]
    [InlineData(93790, "26:03:10")]
    [InlineData(-5, "00:00:00")]
    public void Duration(int seconds, string expected) =>
        Assert.Equal(expected, Formatters.Duration(TimeSpan.FromSeconds(seconds)));

    [Fact]
    public void Duration_without_start_is_a_dash() =>
        Assert.Equal("—", Formatters.Duration(null, DateTimeOffset.UtcNow));

    [Theory]
    [InlineData(0L, "0 B")]
    [InlineData(1023L, "1023 B")]
    [InlineData(1024L, "1.00 KB")]
    [InlineData(1536L, "1.50 KB")]
    [InlineData(10L * 1024 * 1024, "10.0 MB")]
    [InlineData(150L * 1024 * 1024, "150 MB")]
    [InlineData(5L * 1024 * 1024 * 1024 * 1024, "5.00 TB")]
    [InlineData(-1L, "—")]
    public void Bytes_english(long bytes, string expected) =>
        Assert.Equal(expected, Formatters.Bytes(bytes, CultureInfo.GetCultureInfo("en-US")));

    [Fact]
    public void Bytes_use_the_culture_decimal_separator() =>
        Assert.Equal("1,50 KB", Formatters.Bytes(1536, CultureInfo.GetCultureInfo("da-DK")));

    [Fact]
    public void Latency_and_load_show_dash_when_unknown()
    {
        Assert.Equal("—", Formatters.Latency(null, En));
        Assert.Equal("24 ms", Formatters.Latency(24, En));
        Assert.Equal("—", Formatters.Load(null, En));
        Assert.Equal("—", Formatters.Load(101, En));
        Assert.Equal("37%", Formatters.Load(37, En));
        Assert.Equal("37 %", Formatters.Load(37, Da));
    }

    [Fact]
    public void Location_and_badges()
    {
        Assert.Equal("Copenhagen, Denmark", Formatters.Location(new ServerView { City = "Copenhagen", Country = "Denmark" }));
        Assert.Equal("Denmark", Formatters.Location(new ServerView { Country = "Denmark" }));
        Assert.Equal("—", Formatters.Location(null));
        Assert.Equal("DK", Formatters.CountryBadge(" dk"));
    }

    [Fact]
    public void Ago_texts()
    {
        var now = new DateTimeOffset(2026, 12, 4, 12, 0, 0, TimeSpan.Zero);
        Assert.Equal("just now", Formatters.Ago(now.AddSeconds(-2), now, En));
        Assert.Equal("45 s ago", Formatters.Ago(now.AddSeconds(-45), now, En));
        Assert.Equal("3 min ago", Formatters.Ago(now.AddMinutes(-3), now, En));
        Assert.Equal("for 3 min. siden", Formatters.Ago(now.AddMinutes(-3), now, Da));
        Assert.Equal("2 h ago", Formatters.Ago(now.AddHours(-2), now, En));
        Assert.Equal("—", Formatters.Ago(null, now, En));
    }
}

public sealed class ServerRankingTests
{
    private static ServerView Server(string id, string cc = "DK", string status = "online", bool recommended = false, int? latency = null, int? load = null) =>
        new() { Id = id, CountryCode = cc, Country = cc, City = id, Status = status, Recommended = recommended, LatencyMs = latency, Load = load };

    [Fact]
    public void Recommended_pick_prefers_recommended_then_latency()
    {
        var servers = new[]
        {
            Server("fast-not-recommended", latency: 3),
            Server("recommended-slow", recommended: true, latency: 80),
            Server("recommended-fast", recommended: true, latency: 20),
            Server("recommended-offline", status: "offline", recommended: true, latency: 1),
        };
        Assert.Equal("recommended-fast", ServerRanking.PickRecommended(servers)!.Id);
    }

    [Fact]
    public void Recommended_pick_falls_back_to_best_online_and_null_when_nothing_is_online()
    {
        Assert.Equal("b", ServerRanking.PickRecommended(new[] { Server("a", latency: 50), Server("b", latency: 10) })!.Id);
        Assert.Null(ServerRanking.PickRecommended(new[] { Server("a", status: "maintenance") }));
        Assert.Null(ServerRanking.PickRecommended(Array.Empty<ServerView>()));
    }

    [Fact]
    public void Ties_on_latency_are_broken_by_load_with_unknown_last()
    {
        var sorted = ServerRanking.Sort(new[] { Server("x", latency: 10, load: null), Server("y", latency: 10, load: 70), Server("z", latency: 10, load: 5) });
        Assert.Equal(new[] { "z", "y", "x" }, sorted.Select(s => s.Id));
    }

    [Fact]
    public void Country_pick_only_uses_that_country()
    {
        var servers = new[] { Server("dk", "DK", latency: 50), Server("de", "DE", recommended: true, latency: 5) };
        Assert.Equal("dk", ServerRanking.PickForCountry(servers, "dk")!.Id);
        Assert.Null(ServerRanking.PickForCountry(servers, "SE"));
    }

    [Theory]
    [InlineData("Zürich", "zurich")]
    [InlineData("København", "kobenhavn")]
    [InlineData("Århus", "arhus")]
    public void Normalisation_removes_accents(string text, string expected) =>
        Assert.Equal(expected, ServerRanking.Normalize(text));
}

public sealed class ErrorMessageTests
{
    private static readonly ReswLocalizer En = new(ReswLocalizer.English);

    [Fact]
    public void Every_documented_code_has_its_own_message()
    {
        foreach (var code in ErrorCodes.All)
        {
            Assert.NotEqual(S.Error_Generic, ErrorMessages.KeyFor(code));
        }
    }

    [Fact]
    public void Unknown_code_shows_noverds_text_or_a_generic_message()
    {
        Assert.Equal("Quota exceeded.", ErrorMessages.For("quota", "Quota exceeded.", En));
        Assert.Equal("Something went wrong. Try again.", ErrorMessages.For("quota", null, En));
        Assert.Equal("Something went wrong. Try again.", ErrorMessages.For(new InvalidOperationException("x"), En));
    }

    [Fact]
    public void Known_codes_use_the_localised_text_not_the_daemon_text()
    {
        var da = new ReswLocalizer(ReswLocalizer.Danish);
        Assert.Equal("Din konto har intet aktivt abonnement.",
            ErrorMessages.For(new IpcException(ErrorCodes.NoSubscription, "Your account has no active subscription."), da));
    }
}

public sealed class ValidationTests
{
    [Theory]
    [InlineData("user@example.com", null)]
    [InlineData(" user@example.com ", null)]
    [InlineData("", S.Validation_EmailRequired)]
    [InlineData("user", S.Validation_EmailInvalid)]
    [InlineData("user@", S.Validation_EmailInvalid)]
    [InlineData("@example.com", S.Validation_EmailInvalid)]
    [InlineData("a@b@example.com", S.Validation_EmailInvalid)]
    [InlineData("user@localhost", S.Validation_EmailInvalid)]
    [InlineData("us er@example.com", S.Validation_EmailInvalid)]
    [InlineData("user@example..com", S.Validation_EmailInvalid)]
    public void Email(string input, string? expected) => Assert.Equal(expected, InputValidation.Email(input));

    [Fact]
    public void Password_is_10_to_128_characters()
    {
        Assert.Equal(S.Validation_PasswordRequired, InputValidation.Password(""));
        Assert.Equal(S.Validation_PasswordTooShort, InputValidation.Password(new string('a', 9)));
        Assert.Null(InputValidation.Password(new string('a', 10)));
        Assert.Null(InputValidation.Password(new string('a', 128)));
        Assert.Equal(S.Validation_PasswordTooLong, InputValidation.Password(new string('a', 129)));
    }

    [Theory]
    [InlineData("ABCDE12345", null)]
    [InlineData("ABCDE 12345", null)]
    [InlineData("ABCDE-12345", null)]
    [InlineData("ABCDE1234", S.Validation_CodeInvalid)]
    [InlineData("", S.Validation_CodeRequired)]
    public void Reset_code_has_10_characters(string code, string? expected) =>
        Assert.Equal(expected, InputValidation.ResetCode(code));

    [Theory]
    [InlineData("9.9.9.9", new[] { "9.9.9.9" })]
    [InlineData("9.9.9.9, 149.112.112.112\n2620:fe::fe", new[] { "9.9.9.9", "149.112.112.112", "2620:fe::fe" })]
    [InlineData("1.1.1.1;1.1.1.1", new[] { "1.1.1.1" })]
    public void Dns_lists_are_parsed(string text, string[] expected)
    {
        var (servers, error) = InputValidation.DnsServers(text);
        Assert.Null(error);
        Assert.Equal(expected, servers);
    }

    [Theory]
    [InlineData("", S.Validation_DnsRequired)]
    [InlineData("1", S.Validation_DnsInvalid)]
    [InlineData("1.2.3", S.Validation_DnsInvalid)]
    [InlineData("256.1.1.1", S.Validation_DnsInvalid)]
    [InlineData("010.0.0.1", S.Validation_DnsInvalid)]
    [InlineData("dns.example.com", S.Validation_DnsInvalid)]
    [InlineData("fe80::1%3", S.Validation_DnsInvalid)]
    [InlineData("1.1.1.1 2.2.2.2 3.3.3.3 4.4.4.4 5.5.5.5 6.6.6.6 7.7.7.7 8.8.8.8 9.9.9.9", S.Validation_DnsTooMany)]
    public void Bad_dns_lists_are_rejected(string text, string expected) =>
        Assert.Equal(expected, InputValidation.DnsServers(text).ErrorKey);

    [Theory]
    [InlineData("https://api.example.net/v1", null)]
    [InlineData("http://127.0.0.1:8080/v1", null)]
    [InlineData("http://10.1.2.3/v1", null)]
    [InlineData("http://192.168.1.2/v1", S.Validation_ApiBaseInsecure)]
    [InlineData("http://api.example.net/v1", S.Validation_ApiBaseInsecure)]
    [InlineData("ftp://api.example.net", S.Validation_ApiBaseInsecure)]
    [InlineData("api.example.net", S.Validation_ApiBaseInvalid)]
    [InlineData("", S.Validation_ApiBaseInvalid)]
    public void Api_base(string text, string? expected) => Assert.Equal(expected, InputValidation.ApiBase(text));
}
