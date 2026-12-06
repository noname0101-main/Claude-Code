using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Windows.Foundation;

namespace Nover.App.Helpers;

/// <summary>
/// Gives its children the full width up to <see cref="ColumnMaxWidth"/> and
/// centres that column in any extra space.
/// </summary>
/// <remarks>
/// Use this instead of MaxWidth on a stretched page element. WinUI centres
/// such an element by its desired width but draws it at MaxWidth, so a page
/// with short content (the account page, for one) was pushed right and cut
/// off at the window edge. The screenshot build's layout check found it.
/// </remarks>
public sealed class CenteredColumn : Panel
{
    public static readonly DependencyProperty ColumnMaxWidthProperty = DependencyProperty.Register(
        nameof(ColumnMaxWidth),
        typeof(double),
        typeof(CenteredColumn),
        new PropertyMetadata(double.PositiveInfinity, (d, _) => ((CenteredColumn)d).InvalidateMeasure()));

    public double ColumnMaxWidth
    {
        get => (double)GetValue(ColumnMaxWidthProperty);
        set => SetValue(ColumnMaxWidthProperty, value);
    }

    protected override Size MeasureOverride(Size availableSize)
    {
        var width = Math.Min(availableSize.Width, ColumnMaxWidth);
        double desiredWidth = 0, desiredHeight = 0;
        foreach (var child in Children)
        {
            child.Measure(new Size(width, availableSize.Height));
            desiredWidth = Math.Max(desiredWidth, child.DesiredSize.Width);
            desiredHeight = Math.Max(desiredHeight, child.DesiredSize.Height);
        }

        // Ask for the whole column so the parent never centres by content width.
        return new Size(double.IsInfinity(width) ? desiredWidth : width, desiredHeight);
    }

    protected override Size ArrangeOverride(Size finalSize)
    {
        var width = Math.Min(finalSize.Width, ColumnMaxWidth);
        var x = (finalSize.Width - width) / 2;
        foreach (var child in Children)
        {
            child.Arrange(new Rect(x, 0, width, finalSize.Height));
        }

        return finalSize;
    }
}
