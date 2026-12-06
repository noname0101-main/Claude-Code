using Microsoft.UI.Xaml.Markup;
using Nover.Core.Localization;

namespace Nover.App.Helpers;

/// <summary>
/// XAML access to the app strings: <c>Text="{l:Loc Key=Login_Title}"</c>.
/// The strings are the .resw tables in Nover.Core (English and Danish); the
/// language is chosen once at start-up (Settings → Language needs a restart).
/// </summary>
[MarkupExtensionReturnType(ReturnType = typeof(string))]
public sealed class Loc : MarkupExtension
{
    /// <summary>Set by the app before the first window is created.</summary>
    public static ILocalizer? Localizer { get; set; }

    /// <summary>A key from <see cref="S"/>.</summary>
    public string Key { get; set; } = "";

    public static string Get(string key) => Localizer?.Get(key) ?? key;

    protected override object ProvideValue() => Get(Key);
}
