using System.Globalization;
using System.Reflection;
using System.Text.RegularExpressions;
using Nover.Core.Abstractions;
using Nover.Core.Localization;

namespace Nover.Core.Tests.Presentation;

public sealed partial class LocalizationTests
{
    private static IReadOnlyDictionary<string, string> English => ReswLocalizer.LoadTable(ReswLocalizer.English);

    private static IReadOnlyDictionary<string, string> Danish => ReswLocalizer.LoadTable(ReswLocalizer.Danish);

    private static IEnumerable<string> CodeKeys =>
        typeof(S).GetFields(BindingFlags.Public | BindingFlags.Static).Select(f => (string)f.GetValue(null)!);

    [Fact]
    public void English_and_Danish_define_the_same_keys()
    {
        Assert.Empty(English.Keys.Except(Danish.Keys));
        Assert.Empty(Danish.Keys.Except(English.Keys));
    }

    [Fact]
    public void Every_key_used_in_code_exists()
    {
        var missing = CodeKeys.Where(k => !English.ContainsKey(k)).ToList();
        Assert.Empty(missing);
    }

    [Fact]
    public void Placeholders_match_between_languages()
    {
        foreach (var (key, en) in English)
        {
            var da = Danish[key];
            Assert.True(Placeholders(en).SetEquals(Placeholders(da)), $"Placeholders differ for {key}: '{en}' vs '{da}'");
            // Both must be valid format strings.
            _ = string.Format(CultureInfo.InvariantCulture, en, 1, 2, 3);
            _ = string.Format(CultureInfo.InvariantCulture, da, 1, 2, 3);
        }
    }

    [Fact]
    public void No_empty_strings_and_no_forbidden_marketing_claims()
    {
        var forbidden = new[] { "military", "no logs", "no-logs", "audited", "wireguard", "unbreakable", "100% anonymous" };
        foreach (var table in new[] { English, Danish })
        {
            foreach (var (key, value) in table)
            {
                Assert.False(string.IsNullOrWhiteSpace(value), $"{key} is empty");
                foreach (var word in forbidden)
                {
                    Assert.DoesNotContain(word, value, StringComparison.OrdinalIgnoreCase);
                }
            }
        }
    }

    [Fact]
    public void Every_key_used_in_xaml_exists()
    {
        var appDir = FindAppDirectory();
        var keys = new HashSet<string>();
        foreach (var file in Directory.EnumerateFiles(appDir, "*.xaml", SearchOption.AllDirectories))
        {
            foreach (Match m in XamlKey().Matches(File.ReadAllText(file)))
            {
                keys.Add(m.Groups[1].Value);
            }
        }

        foreach (var file in Directory.EnumerateFiles(appDir, "*.cs", SearchOption.AllDirectories))
        {
            foreach (Match m in CodeKey().Matches(File.ReadAllText(file)))
            {
                keys.Add(m.Groups[1].Value);
            }
        }

        Assert.NotEmpty(keys);
        var missing = keys.Where(k => !English.ContainsKey(k)).ToList();
        Assert.Empty(missing);
    }

    [Theory]
    [InlineData(LanguageCodes.English, "da-DK", ReswLocalizer.English)]
    [InlineData(LanguageCodes.Danish, "en-US", ReswLocalizer.Danish)]
    [InlineData(LanguageCodes.System, "da-DK", ReswLocalizer.Danish)]
    [InlineData(LanguageCodes.System, "da", ReswLocalizer.Danish)]
    [InlineData(LanguageCodes.System, "en-GB", ReswLocalizer.English)]
    [InlineData(LanguageCodes.System, "de-DE", ReswLocalizer.English)]
    [InlineData(null, "da-DK", ReswLocalizer.Danish)]
    public void Language_follows_windows_unless_overridden(string? setting, string ui, string expected) =>
        Assert.Equal(expected, ReswLocalizer.ResolveLanguage(setting, CultureInfo.GetCultureInfo(ui)));

    [Fact]
    public void Missing_keys_fall_back_to_the_key()
    {
        var loc = new ReswLocalizer(ReswLocalizer.Danish);
        Assert.Equal("Beskyttet", loc.Get(S.Status_Protected));
        Assert.Equal("Does_Not_Exist", loc.Get("Does_Not_Exist"));
        Assert.Equal("da-DK", loc.Culture.Name);
    }

    private static HashSet<string> Placeholders(string text) =>
        PlaceholderRegex().Matches(text).Select(m => m.Value).ToHashSet();

    private static string FindAppDirectory()
    {
        var dir = new DirectoryInfo(AppContext.BaseDirectory);
        while (dir is not null)
        {
            var candidate = Path.Combine(dir.FullName, "src", "Nover.App");
            if (Directory.Exists(candidate))
            {
                return candidate;
            }

            dir = dir.Parent;
        }

        throw new DirectoryNotFoundException("src/Nover.App not found above the test output directory.");
    }

    [GeneratedRegex(@"\{\d+\}")]
    private static partial Regex PlaceholderRegex();

    [GeneratedRegex(@"\{l:Loc\s+(?:Key=)?([A-Za-z0-9_]+)\s*\}")]
    private static partial Regex XamlKey();

    [GeneratedRegex(@"\bS\.([A-Z][A-Za-z0-9]*_[A-Za-z0-9_]+)\b")]
    private static partial Regex CodeKey();
}
