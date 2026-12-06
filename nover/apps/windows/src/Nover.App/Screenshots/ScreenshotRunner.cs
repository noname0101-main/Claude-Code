#if NOVER_SCREENSHOTS
using System.Text.Json.Nodes;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Nover.App.Services;
using Nover.Core.Tests.Fakes;
using Windows.Graphics.Imaging;
using Windows.Storage.Streams;

namespace Nover.App.Screenshots;

/// <summary>
/// Screenshot build only (dotnet build -p:NoverScreenshots=true): drives the
/// real window through its main screens with an in-memory noverd that serves
/// test data, and saves each screen as a PNG. Release builds do not contain
/// this file, the fake service or the --screenshots switch.
/// The servers and addresses are fixtures for the pictures, not NOVER
/// locations; 203.0.113.0/24 is a documentation range.
/// Each capture is also checked for elements that reach past the window's
/// right edge (cut off); any found are listed in screenshots.log and the run
/// ends with exit code 2 after all screens are saved.
/// </summary>
internal static class ScreenshotRunner
{
    public static FakeDaemon CreateDaemon()
    {
        var daemon = new FakeDaemon
        {
            Servers = new JsonArray
            {
                Copenhagen(),
                TestData.Server("de-fra-1", "DE", "Germany", "Frankfurt", load: 12, latency: 21, latitude: 50.11, longitude: 8.68),
                TestData.Server("de-fra-2", "DE", "Germany", "Frankfurt", status: "maintenance", latitude: 50.11, longitude: 8.68),
                TestData.Server("nl-ams-1", "NL", "Netherlands", "Amsterdam", load: 57, latency: 24, latitude: 52.37, longitude: 4.90),
                TestData.Server("se-sto-1", "SE", "Sweden", "Stockholm", load: 41, favorite: true, latency: 17, latitude: 59.33, longitude: 18.07),
                TestData.Server("us-nyc-1", "US", "United States", "New York", load: 18, latency: 96, latitude: 40.71, longitude: -74.01),
                TestData.Server("sg-sin-1", "SG", "Singapore", "Singapore", status: "offline", latitude: 1.35, longitude: 103.82),
                TestData.Server("ch-zrh-1", "CH", "Switzerland", "Zurich", load: 33, latency: 19), // no location entered
            },
            Settings = TestData.Settings(true, "nover", "dk-cph-1", @"C:\Program Files (x86)\Steam", @"D:\Games\Racing\racer.exe"),
        };
        daemon.Account!["user"]!["email"] = "you@example.com";
        daemon.State = TestData.State("disconnected", loggedIn: true);
        return daemon;
    }

    private static JsonObject Copenhagen() =>
        TestData.Server("dk-cph-1", "DK", "Denmark", "Copenhagen", load: 23, recommended: true, latency: 9, latitude: 55.68, longitude: 12.57);

    public static async Task RunAsync(MainWindow window, AppHost host, FakeDaemon daemon, string directory, Action quit)
    {
        Directory.CreateDirectory(directory);
        var log = Path.Combine(directory, "screenshots.log");
        var problems = 0;
        try
        {
            var shell = host.Shell;
            var server = Copenhagen();
            await WaitAsync(() => shell.IsSignedIn, "signed in");
            await Task.Delay(2000);
            problems += await CaptureAsync(window, directory, "dashboard_disconnected", log);

            await daemon.PushStateAsync(TestData.State("connecting", server: server, killSwitchActive: true));
            await Task.Delay(1200);
            problems += await CaptureAsync(window, directory, "dashboard_connecting", log);

            // Two state events two seconds apart, as noverd sends them, so the
            // dashboard has a measured speed (from the fixture's byte counters).
            var since = DateTime.UtcNow.AddMinutes(-12).AddSeconds(-34).ToString("yyyy-MM-ddTHH:mm:ssZ");
            JsonObject Connected(long rx, long tx) => TestData.State(
                "connected", isProtected: true, server: server, since: since, exitIp: "203.0.113.10",
                killSwitchActive: true, rx: rx, tx: tx, tunnelIpv4: "10.64.0.2", splitApps: 2,
                lastHandshake: DateTime.UtcNow.AddSeconds(-20).ToString("yyyy-MM-ddTHH:mm:ssZ"));
            await daemon.PushStateAsync(Connected(48_300_000, 6_200_000));
            await Task.Delay(2000);
            await daemon.PushStateAsync(Connected(54_300_000, 6_800_000));
            await Task.Delay(1500);
            problems += await CaptureAsync(window, directory, "dashboard_connected", log);

            shell.ShowServersCommand.Execute(null);
            host.Servers.ShowMapViewCommand.Execute(null);
            await Task.Delay(1500);
            problems += await CaptureAsync(window, directory, "servers_map", log);
            host.Servers.ShowListViewCommand.Execute(null);
            shell.ShowDashboardCommand.Execute(null);
            await Task.Delay(800);

            await daemon.PushStateAsync(TestData.State(
                "error", server: server,
                error: TestData.Error("verification_failed", "Tunnel established but traffic could not be verified.")));
            await Task.Delay(1500);
            problems += await CaptureAsync(window, directory, "dashboard_error", log);

            await daemon.PushStateAsync(TestData.State("disconnected", loggedIn: true));
            shell.ShowServersCommand.Execute(null);
            await Task.Delay(1500);
            problems += await CaptureAsync(window, directory, "servers", log);

            shell.ShowSettingsCommand.Execute(null);
            await Task.Delay(1200);
            problems += await CaptureAsync(window, directory, "settings", log);

            // The split tunnelling section, scrolled into view.
            if (FindByName(window.Content, "SplitSection") is FrameworkElement split)
            {
                split.StartBringIntoView(new BringIntoViewOptions { VerticalAlignmentRatio = 0, AnimationDesired = false });
                await Task.Delay(800);
                problems += await CaptureAsync(window, directory, "settings_split", log);
            }
            else
            {
                File.AppendAllText(log, "settings_split: section not found\n");
                problems++;
            }

            shell.ShowAccountCommand.Execute(null);
            await Task.Delay(2000);
            problems += await CaptureAsync(window, directory, "account", log);

            // A wide window: pages are capped and centred, and must still fit.
            // Windows keeps a window within the screen, so on a small screen
            // (a CI runner's default is 1024x768) these are skipped, not faked.
            window.AppWindow.Resize(new Windows.Graphics.SizeInt32(1456, 900));
            await Task.Delay(1500);
            var wideWidth = ((FrameworkElement)window.Content).ActualWidth;
            if (wideWidth < 1300)
            {
                File.AppendAllText(log, $"wide: skipped, the window could only grow to {wideWidth:0} px\n");
            }
            else
            {
                problems += await CaptureAsync(window, directory, "wide_account", log);
                await daemon.PushStateAsync(Connected(60_300_000, 7_400_000));
                await Task.Delay(2000);
                await daemon.PushStateAsync(Connected(67_100_000, 8_100_000));
                shell.ShowDashboardCommand.Execute(null);
                await Task.Delay(1500);
                problems += await CaptureAsync(window, directory, "wide_dashboard_connected", log);
                shell.ShowServersCommand.Execute(null);
                await Task.Delay(1200);
                problems += await CaptureAsync(window, directory, "wide_servers", log);
            }

            window.AppWindow.Resize(new Windows.Graphics.SizeInt32(1040, 720));
            await Task.Delay(1200);

            await daemon.PushStateAsync(TestData.State("disconnected", loggedIn: false));
            await WaitAsync(() => shell.IsSignedOut, "signed out");
            await Task.Delay(1500);
            problems += await CaptureAsync(window, directory, "login", log);

            File.AppendAllText(log, "done\n");
            if (problems > 0)
            {
                File.AppendAllText(log, $"layout: {problems} element(s) cut off at the right edge\n");
                Environment.Exit(2);
            }

            quit();
        }
        catch (Exception ex)
        {
            File.AppendAllText(log, ex + "\n");
            Environment.Exit(1);
        }
    }

    private static async Task WaitAsync(Func<bool> condition, string what)
    {
        for (var i = 0; i < 100; i++)
        {
            if (condition())
            {
                return;
            }

            await Task.Delay(100);
        }

        throw new TimeoutException($"The app did not reach '{what}'.");
    }

    /// <summary>Saves the window as name.png and returns the number of layout problems found.</summary>
    private static async Task<int> CaptureAsync(MainWindow window, string directory, string name, string log)
    {
        if (window.Content is not FrameworkElement root)
        {
            throw new InvalidOperationException("The window has no content.");
        }

        var bitmap = new RenderTargetBitmap();
        await bitmap.RenderAsync(root);
        var pixels = await bitmap.GetPixelsAsync();
        var bytes = new byte[pixels.Length];
        using (var reader = DataReader.FromBuffer(pixels))
        {
            reader.ReadBytes(bytes);
        }

        using var stream = new InMemoryRandomAccessStream();
        var encoder = await BitmapEncoder.CreateAsync(BitmapEncoder.PngEncoderId, stream);
        encoder.SetPixelData(BitmapPixelFormat.Bgra8, BitmapAlphaMode.Premultiplied,
            (uint)bitmap.PixelWidth, (uint)bitmap.PixelHeight, 96, 96, bytes);
        await encoder.FlushAsync();

        stream.Seek(0);
        var png = new byte[stream.Size];
        using (var reader = new DataReader(stream.GetInputStreamAt(0)))
        {
            await reader.LoadAsync((uint)stream.Size);
            reader.ReadBytes(png);
        }

        await File.WriteAllBytesAsync(Path.Combine(directory, name + ".png"), png);
        return CheckLayout(root, name, log);
    }

    private static FrameworkElement? FindByName(DependencyObject? node, string name)
    {
        if (node is null)
        {
            return null;
        }

        if (node is FrameworkElement fe && fe.Name == name)
        {
            return fe;
        }

        var count = VisualTreeHelper.GetChildrenCount(node);
        for (var i = 0; i < count; i++)
        {
            if (FindByName(VisualTreeHelper.GetChild(node, i), name) is { } found)
            {
                return found;
            }
        }

        return null;
    }

    /// <summary>
    /// Lists shown elements whose right edge is past the window's (outermost
    /// ones only) and the horizontal metrics of every shown ScrollViewer.
    /// </summary>
    private static int CheckLayout(FrameworkElement root, string name, string log)
    {
        var width = root.ActualWidth;
        var lines = new List<string>();
        var problems = 0;

        void Visit(DependencyObject node)
        {
            if (node is UIElement { Visibility: Visibility.Collapsed })
            {
                return;
            }

            if (node is FrameworkElement fe && fe.ActualWidth > 0)
            {
                var bounds = fe.TransformToVisual(root).TransformBounds(new Windows.Foundation.Rect(0, 0, fe.ActualWidth, fe.ActualHeight));
                if (node is ScrollViewer sv)
                {
                    var content = sv.Content as FrameworkElement;
                    lines.Add($"{name}: ScrollViewer x={bounds.X:0} width={bounds.Width:0} viewport={sv.ViewportWidth:0} extent={sv.ExtentWidth:0} "
                        + $"offset={sv.HorizontalOffset:0} bar={sv.HorizontalScrollBarVisibility} content={content?.GetType().Name} "
                        + $"actual={content?.ActualWidth:0} desired={content?.DesiredSize.Width:0}");
                }

                if (bounds.Right > width + 1)
                {
                    problems++;
                    lines.Add($"{name}: CUT OFF {fe.GetType().Name} '{fe.Name}' x={bounds.X:0} right={bounds.Right:0} "
                        + $"width={fe.ActualWidth:0} desired={fe.DesiredSize.Width:0} (window {width:0})");
                    return;
                }
            }

            var count = VisualTreeHelper.GetChildrenCount(node);
            for (var i = 0; i < count; i++)
            {
                Visit(VisualTreeHelper.GetChild(node, i));
            }
        }

        Visit(root);
        File.AppendAllLines(log, lines);
        return problems;
    }
}
#endif
