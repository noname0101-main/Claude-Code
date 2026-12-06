using System.Globalization;
using Nover.Core.Localization;
using Nover.Core.Models;

namespace Nover.Core.Presentation;

/// <summary>Formatting for values shown in the UI. Unknown values are always shown as <see cref="Dash"/>.</summary>
public static class Formatters
{
    /// <summary>Shown wherever a value is not known. Never replaced by a guess.</summary>
    public const string Dash = "—";

    /// <summary>"01:25:49"; hours keep counting past 24 ("26:03:10").</summary>
    public static string Duration(TimeSpan duration)
    {
        if (duration < TimeSpan.Zero)
        {
            duration = TimeSpan.Zero;
        }

        var hours = (long)duration.TotalHours;
        return string.Create(CultureInfo.InvariantCulture, $"{hours:00}:{duration.Minutes:00}:{duration.Seconds:00}");
    }

    public static string Duration(DateTimeOffset? since, DateTimeOffset now) =>
        since is null ? Dash : Duration(now - since.Value);

    /// <summary>Binary units with Windows labels: "0 B", "512 B", "1.5 KB", "23.4 MB", "1.02 GB".</summary>
    public static string Bytes(long bytes, CultureInfo culture)
    {
        if (bytes < 0)
        {
            return Dash;
        }

        string[] units = { "B", "KB", "MB", "GB", "TB", "PB" };
        double value = bytes;
        var unit = 0;
        while (value >= 1024 && unit < units.Length - 1)
        {
            value /= 1024;
            unit++;
        }

        if (unit == 0)
        {
            return string.Format(culture, "{0} {1}", bytes, units[0]);
        }

        var format = value >= 100 ? "{0:0} {1}" : value >= 10 ? "{0:0.0} {1}" : "{0:0.00} {1}";
        return string.Format(culture, format, value, units[unit]);
    }

    /// <summary>A bit rate such as "24.1 Mbit/s" (decimal units, as network speeds are usually given).</summary>
    public static string BitRate(double? bitsPerSecond, CultureInfo culture)
    {
        if (bitsPerSecond is not { } bits || !double.IsFinite(bits) || bits < 0)
        {
            return Dash;
        }

        if (bits < 1_000_000)
        {
            return string.Format(culture, "{0:0} kbit/s", bits / 1_000);
        }

        if (bits < 1_000_000_000)
        {
            var mbit = bits / 1_000_000;
            return string.Format(culture, mbit >= 100 ? "{0:0} Mbit/s" : "{0:0.0} Mbit/s", mbit);
        }

        return string.Format(culture, "{0:0.00} Gbit/s", bits / 1_000_000_000);
    }

    public static string Latency(int? milliseconds, ILocalizer loc) =>
        milliseconds is null or < 0 ? Dash : loc.Format(S.Format_Latency, milliseconds.Value);

    public static string Load(int? percent, ILocalizer loc) =>
        percent is null or < 0 or > 100 ? Dash : loc.Format(S.Format_Load, percent.Value);

    public static string Text(string? value) => string.IsNullOrWhiteSpace(value) ? Dash : value;

    /// <summary>"Copenhagen, Denmark" style location; dash when unknown.</summary>
    public static string Location(ServerView? server)
    {
        if (server is null)
        {
            return Dash;
        }

        if (string.IsNullOrWhiteSpace(server.City))
        {
            return Text(server.Country);
        }

        return string.IsNullOrWhiteSpace(server.Country) ? server.City : $"{server.City}, {server.Country}";
    }

    /// <summary>Two-letter country badge ("DK"). Flags are not used: Windows has no flag emoji.</summary>
    public static string CountryBadge(string? countryCode) =>
        string.IsNullOrWhiteSpace(countryCode) ? "··" : countryCode.Trim().ToUpperInvariant();

    public static string Date(DateTimeOffset? value, CultureInfo culture) =>
        value is null ? Dash : value.Value.ToLocalTime().ToString("d", culture);

    public static string DateTime(DateTimeOffset? value, CultureInfo culture) =>
        value is null ? Dash : value.Value.ToLocalTime().ToString("g", culture);

    /// <summary>"just now", "45 s ago", "3 min ago", "2 h ago", or a date.</summary>
    public static string Ago(DateTimeOffset? value, DateTimeOffset now, ILocalizer loc)
    {
        if (value is null)
        {
            return Dash;
        }

        var age = now - value.Value;
        if (age < TimeSpan.FromSeconds(5))
        {
            return loc.Get(S.Time_JustNow);
        }

        if (age < TimeSpan.FromMinutes(1))
        {
            return loc.Format(S.Time_SecondsAgo, (int)age.TotalSeconds);
        }

        if (age < TimeSpan.FromHours(1))
        {
            return loc.Format(S.Time_MinutesAgo, (int)age.TotalMinutes);
        }

        if (age < TimeSpan.FromDays(1))
        {
            return loc.Format(S.Time_HoursAgo, (int)age.TotalHours);
        }

        return DateTime(value, loc.Culture);
    }
}
