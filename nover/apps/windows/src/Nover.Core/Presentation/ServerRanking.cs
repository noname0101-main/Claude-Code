using System.Globalization;
using System.Text;
using Nover.Core.Models;

namespace Nover.Core.Presentation;

/// <summary>
/// Ordering and picking of servers, using only what noverd reports:
/// online first, then <c>recommended</c>, then measured latency (unknown last),
/// then load (unknown last), then name.
/// </summary>
public static class ServerRanking
{
    public static readonly IComparer<ServerView> Comparer = Comparer<ServerView>.Create(Compare);

    public static int Compare(ServerView? a, ServerView? b)
    {
        if (ReferenceEquals(a, b))
        {
            return 0;
        }

        if (a is null)
        {
            return 1;
        }

        if (b is null)
        {
            return -1;
        }

        var c = b.IsOnline.CompareTo(a.IsOnline);
        if (c != 0)
        {
            return c;
        }

        c = b.Recommended.CompareTo(a.Recommended);
        if (c != 0)
        {
            return c;
        }

        c = CompareNullableAscending(a.LatencyMs, b.LatencyMs);
        if (c != 0)
        {
            return c;
        }

        c = CompareNullableAscending(a.Load, b.Load);
        if (c != 0)
        {
            return c;
        }

        c = string.Compare(a.Country, b.Country, StringComparison.CurrentCultureIgnoreCase);
        if (c != 0)
        {
            return c;
        }

        c = string.Compare(a.City, b.City, StringComparison.CurrentCultureIgnoreCase);
        return c != 0 ? c : string.CompareOrdinal(a.Id, b.Id);
    }

    public static IReadOnlyList<ServerView> Sort(IEnumerable<ServerView> servers) =>
        servers.OrderBy(s => s, Comparer).ToList();

    /// <summary>
    /// The server to suggest: among online servers that the API marks
    /// <c>recommended</c>, the one with the lowest measured latency (API.md).
    /// Falls back to the best online server. Null when nothing is online.
    /// </summary>
    public static ServerView? PickRecommended(IEnumerable<ServerView> servers)
    {
        var online = servers.Where(s => s.IsOnline).ToList();
        if (online.Count == 0)
        {
            return null;
        }

        return online.OrderBy(s => s, Comparer).First();
    }

    /// <summary>Best online server in a country, or null.</summary>
    public static ServerView? PickForCountry(IEnumerable<ServerView> servers, string countryCode) =>
        PickRecommended(servers.Where(s => string.Equals(s.CountryCode, countryCode, StringComparison.OrdinalIgnoreCase)));

    /// <summary>Case- and accent-insensitive match on country, city, country code and id.</summary>
    public static bool Matches(ServerView server, string? query)
    {
        if (string.IsNullOrWhiteSpace(query))
        {
            return true;
        }

        var terms = Normalize(query).Split(' ', StringSplitOptions.RemoveEmptyEntries);
        var haystack = Normalize($"{server.Country} {server.City} {server.CountryCode} {server.Id}");
        return terms.All(haystack.Contains);
    }

    public static string Normalize(string text)
    {
        var decomposed = text.Trim().ToLowerInvariant().Normalize(NormalizationForm.FormD);
        var sb = new StringBuilder(decomposed.Length);
        foreach (var ch in decomposed)
        {
            if (CharUnicodeInfo.GetUnicodeCategory(ch) == UnicodeCategory.NonSpacingMark)
            {
                continue;
            }

            // Danish/Norwegian letters that do not decompose.
            sb.Append(ch switch
            {
                'ø' => 'o',
                'æ' => 'a',
                'ß' => 's',
                _ => ch,
            });
        }

        return sb.ToString();
    }

    private static int CompareNullableAscending(int? a, int? b)
    {
        if (a.HasValue && b.HasValue)
        {
            return a.Value.CompareTo(b.Value);
        }

        if (a.HasValue)
        {
            return -1;
        }

        return b.HasValue ? 1 : 0;
    }
}
