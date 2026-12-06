using System.Windows.Input;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Microsoft.UI.Xaml.Shapes;
using Nover.Core.Presentation;
using Windows.Foundation;

namespace Nover.App.Helpers;

/// <summary>
/// The dotted world map (Assets/WorldMap.png) with one button per server
/// location from <see cref="Markers"/>. A button's tooltip shows the latency
/// and load of the servers there; clicking it runs <see cref="ConnectCommand"/>
/// with <see cref="MapMarker.ConnectServerId"/> (nothing for a place that has no
/// online server, or the one already in use). Nearby cities overlap, so where
/// several places are under the pointer the tooltip shows all of them and a
/// click opens a menu with one entry per place. The map keeps the picture's
/// aspect ratio (<see cref="WorldMapProjection.AspectRatio"/>) and is centred in
/// any extra space.
/// </summary>
public sealed class WorldMap : Panel
{
    public static readonly DependencyProperty MarkersProperty = DependencyProperty.Register(
        nameof(Markers),
        typeof(object),
        typeof(WorldMap),
        new PropertyMetadata(null, (d, _) => ((WorldMap)d).Rebuild()));

    public static readonly DependencyProperty ConnectCommandProperty = DependencyProperty.Register(
        nameof(ConnectCommand),
        typeof(ICommand),
        typeof(WorldMap),
        new PropertyMetadata(null));

    private const double HitSize = 28;
    private readonly Image _image;
    private readonly Dictionary<UIElement, MapMarker> _placed = new();
    private readonly Dictionary<UIElement, IReadOnlyList<MapMarker>> _near = new();

    public WorldMap()
    {
        _image = new Image
        {
            Source = new BitmapImage(new Uri("ms-appx:///Assets/WorldMap.png")),
            Stretch = Stretch.Fill,
            Opacity = 0.2,
            IsHitTestVisible = false,
        };
        AutomationProperties.SetAccessibilityView(_image, AccessibilityView.Raw);
        Children.Add(_image);
    }

    public IReadOnlyList<MapMarker>? Markers
    {
        get => GetValue(MarkersProperty) as IReadOnlyList<MapMarker>;
        set => SetValue(MarkersProperty, value);
    }

    public ICommand? ConnectCommand
    {
        get => (ICommand?)GetValue(ConnectCommandProperty);
        set => SetValue(ConnectCommandProperty, value);
    }

    protected override Size MeasureOverride(Size availableSize)
    {
        var size = Fit(availableSize);
        foreach (var child in Children)
        {
            child.Measure(ReferenceEquals(child, _image) ? size : new Size(HitSize, HitSize));
        }

        return size;
    }

    protected override Size ArrangeOverride(Size finalSize)
    {
        var map = Fit(finalSize);
        var left = (finalSize.Width - map.Width) / 2;
        var top = (finalSize.Height - map.Height) / 2;
        foreach (var child in Children)
        {
            if (ReferenceEquals(child, _image))
            {
                child.Arrange(new Rect(left, top, map.Width, map.Height));
            }
            else if (_placed.TryGetValue(child, out var marker))
            {
                var x = left + marker.X * map.Width - HitSize / 2;
                var y = top + marker.Y * map.Height - HitSize / 2;
                child.Arrange(new Rect(x, y, HitSize, HitSize));

                // What is under the pointer depends on the map's size.
                var near = WorldMapPresenter.Near(Markers ?? Array.Empty<MapMarker>(), marker, map.Width, map.Height, HitSize * 0.75);
                if (!_near.TryGetValue(child, out var old) || !old.SequenceEqual(near))
                {
                    _near[child] = near;
                    ToolTipService.SetToolTip(child, string.Join("\n\n", near.Select(m => m.ToolTip)));
                }
            }
        }

        return finalSize;
    }

    /// <summary>The largest map with the picture's aspect ratio that fits.</summary>
    private static Size Fit(Size available)
    {
        var width = double.IsInfinity(available.Width) ? 720 : available.Width;
        var height = width / WorldMapProjection.AspectRatio;
        if (!double.IsInfinity(available.Height) && height > available.Height)
        {
            height = available.Height;
            width = height * WorldMapProjection.AspectRatio;
        }

        return new Size(Math.Max(0, width), Math.Max(0, height));
    }

    private void Rebuild()
    {
        for (var i = Children.Count - 1; i >= 0; i--)
        {
            if (!ReferenceEquals(Children[i], _image))
            {
                Children.RemoveAt(i);
            }
        }

        _placed.Clear();
        _near.Clear();
        foreach (var marker in Markers ?? Array.Empty<MapMarker>())
        {
            var button = CreateMarker(marker);
            _placed[button] = marker;
            Children.Add(button);
        }

        InvalidateArrange();
    }

    private Button CreateMarker(MapMarker marker)
    {
        var brush = Ui.Brush(marker.Color);
        var visual = new Grid { Width = HitSize, Height = HitSize };
        if (marker.Kind == MapMarkerKind.InUse)
        {
            visual.Children.Add(new Ellipse { Width = 24, Height = 24, Fill = brush, Opacity = 0.25 });
        }
        else if (marker.IsSelected)
        {
            visual.Children.Add(new Ellipse { Width = 18, Height = 18, Stroke = brush, StrokeThickness = 1.5 });
        }

        visual.Children.Add(marker.Kind == MapMarkerKind.Unavailable
            ? new Ellipse { Width = 9, Height = 9, Stroke = brush, StrokeThickness = 1.5 }
            : new Ellipse { Width = 10, Height = 10, Fill = brush });

        var button = new Button { Content = visual };
        if (Application.Current.Resources.TryGetValue("NoverMapMarkerButtonStyle", out var style) && style is Style s)
        {
            button.Style = s;
        }

        AutomationProperties.SetName(button, marker.AccessibleName);
        ToolTipService.SetToolTip(button, marker.ToolTip);
        button.Click += (_, _) =>
        {
            var near = _near.TryGetValue(button, out var list) ? list : new[] { marker };
            if (near.Count == 1)
            {
                Connect(marker.ConnectServerId);
                return;
            }

            var menu = new MenuFlyout();
            foreach (var m in near)
            {
                var item = new MenuFlyoutItem { Text = m.MenuText, IsEnabled = m.ConnectServerId is not null };
                var id = m.ConnectServerId;
                item.Click += (_, _) => Connect(id);
                menu.Items.Add(item);
            }

            menu.ShowAt(button);
        };
        return button;
    }

    private void Connect(string? serverId)
    {
        var command = ConnectCommand;
        if (serverId is not null && command?.CanExecute(serverId) == true)
        {
            command.Execute(serverId);
        }
    }
}
