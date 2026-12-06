using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Media;
using Nover.Core.Presentation;

namespace Nover.App.Helpers;

/// <summary>Small pure functions used from x:Bind (no converters needed).</summary>
public static class Ui
{
    /// <summary>The brush for a colour token chosen by the view models.</summary>
    public static Brush Brush(ColorToken token) => Resource(token switch
    {
        ColorToken.TextPrimary => "NoverTextPrimaryBrush",
        ColorToken.TextTertiary => "NoverTextTertiaryBrush",
        ColorToken.Success => "NoverSuccessBrush",
        ColorToken.Warning => "NoverWarningBrush",
        ColorToken.Danger => "NoverDangerBrush",
        _ => "NoverTextSecondaryBrush",
    });

    public static Visibility Visible(bool value) => value ? Visibility.Visible : Visibility.Collapsed;

    public static Visibility Collapsed(bool value) => value ? Visibility.Collapsed : Visibility.Visible;

    public static Visibility VisibleIfText(string? value) => string.IsNullOrEmpty(value) ? Visibility.Collapsed : Visibility.Visible;

    /// <summary>Visible when <paramref name="when"/> holds and <paramref name="unless"/> does not.</summary>
    public static Visibility VisibleUnless(bool when, bool unless) => when && !unless ? Visibility.Visible : Visibility.Collapsed;

    public static bool Not(bool value) => !value;

    /// <summary>Segoe Fluent Icons: a folder, or the default app icon for a program.</summary>
    public static string SplitGlyph(bool folder) => folder ? "\uE8B7" : "\uECAA";

    /// <summary>"Remove" + "game.exe" for an accessible name.</summary>
    public static string Join(string first, string second) => first + " " + second;

    /// <summary>For RadioButton.IsChecked, which is a nullable bool.</summary>
    public static bool? Check(bool value) => value;

    /// <summary>Filled or outlined star (Segoe Fluent Icons / Segoe MDL2 Assets).</summary>
    public static string StarGlyph(bool favorite) => favorite ? "" : "";

    /// <summary>Navigation item text colour.</summary>
    public static Brush NavForeground(bool selected) =>
        Resource(selected ? "NoverTextPrimaryBrush" : "NoverTextSecondaryBrush");

    /// <summary>Navigation item background.</summary>
    public static Brush NavBackground(bool selected) =>
        Resource(selected ? "NoverSelectedOverlayBrush" : "NoverTransparentBrush");

    private static Brush Resource(string key)
    {
        var resources = Application.Current.Resources;
        if (resources.TryGetValue(key, out var value) && value is Brush brush)
        {
            return brush;
        }

        return new SolidColorBrush(Microsoft.UI.Colors.Transparent);
    }
}
