using System.Collections.Concurrent;
using System.Globalization;
using System.Xml;
using System.Xml.Linq;
using Nover.Core.Abstractions;

namespace Nover.Core.Localization;

public interface ILocalizer
{
    /// <summary>"en-US" or "da-DK".</summary>
    string Language { get; }

    CultureInfo Culture { get; }

    string Get(string key);

    string Format(string key, params object?[] args);
}

/// <summary>
/// Reads the app's .resw string tables (embedded in Nover.Core) for one language,
/// falling back to English for missing keys and to the key itself as a last resort.
/// Using our own reader instead of MRT lets the user override the OS language in
/// an unpackaged app and lets the same strings be tested on any OS.
/// </summary>
public sealed class ReswLocalizer : ILocalizer
{
    public const string English = "en-US";
    public const string Danish = "da-DK";

    public static readonly IReadOnlyList<string> SupportedLanguages = new[] { English, Danish };

    private static readonly ConcurrentDictionary<string, IReadOnlyDictionary<string, string>> Tables = new();

    private readonly IReadOnlyDictionary<string, string> _strings;
    private readonly IReadOnlyDictionary<string, string> _fallback;
    private readonly IAppLog _log;
    private readonly ConcurrentDictionary<string, bool> _reportedMissing = new();

    public ReswLocalizer(string language, IAppLog? log = null)
    {
        Language = SupportedLanguages.Contains(language) ? language : English;
        Culture = CultureInfo.GetCultureInfo(Language);
        _strings = LoadTable(Language);
        _fallback = Language == English ? _strings : LoadTable(English);
        _log = log ?? NullLog.Instance;
    }

    public string Language { get; }

    public CultureInfo Culture { get; }

    public string Get(string key)
    {
        if (_strings.TryGetValue(key, out var value) || _fallback.TryGetValue(key, out value))
        {
            return value;
        }

        if (_reportedMissing.TryAdd(key, true))
        {
            _log.Warn($"Missing UI string '{key}'.");
        }

        return key;
    }

    public string Format(string key, params object?[] args)
    {
        var format = Get(key);
        try
        {
            return string.Format(Culture, format, args);
        }
        catch (FormatException)
        {
            return format;
        }
    }

    /// <summary>All keys of a language's table (for tests and tooling).</summary>
    public static IReadOnlyDictionary<string, string> LoadTable(string language)
    {
        return Tables.GetOrAdd(language, static lang =>
        {
            var name = $"Nover.Strings.{lang}.resw";
            using var stream = typeof(ReswLocalizer).Assembly.GetManifestResourceStream(name)
                ?? throw new InvalidOperationException($"String table {name} is not embedded.");
            return Parse(stream);
        });
    }

    /// <summary>Parses the &lt;data name="…"&gt;&lt;value&gt;…&lt;/value&gt;&lt;/data&gt; entries of a .resw/.resx file.</summary>
    public static IReadOnlyDictionary<string, string> Parse(Stream stream)
    {
        var settings = new XmlReaderSettings { DtdProcessing = DtdProcessing.Prohibit, XmlResolver = null };
        using var reader = XmlReader.Create(stream, settings);
        var doc = XDocument.Load(reader);
        var table = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var data in doc.Root?.Elements("data") ?? Enumerable.Empty<XElement>())
        {
            var name = (string?)data.Attribute("name");
            var value = (string?)data.Element("value");
            if (!string.IsNullOrEmpty(name) && value is not null)
            {
                table[name] = value;
            }
        }

        return table;
    }

    /// <summary>
    /// Picks the UI language: the user's override ("en"/"da") or, for "system",
    /// Danish when the Windows display language is Danish and English otherwise.
    /// </summary>
    public static string ResolveLanguage(string? setting, CultureInfo uiCulture)
    {
        switch (setting)
        {
            case LanguageCodes.English:
                return English;
            case LanguageCodes.Danish:
                return Danish;
        }

        for (var culture = uiCulture; !string.IsNullOrEmpty(culture.Name); culture = culture.Parent)
        {
            if (string.Equals(culture.TwoLetterISOLanguageName, "da", StringComparison.OrdinalIgnoreCase))
            {
                return Danish;
            }

            if (string.Equals(culture.TwoLetterISOLanguageName, "en", StringComparison.OrdinalIgnoreCase))
            {
                return English;
            }
        }

        return English;
    }
}
