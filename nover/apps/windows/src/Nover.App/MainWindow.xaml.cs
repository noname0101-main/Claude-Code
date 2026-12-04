using Microsoft.UI;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Nover.App.Interop;
using Nover.App.Services;
using Nover.App.Views;
using Nover.Core.ViewModels;
using Windows.Graphics;
using WinRT.Interop;

namespace Nover.App;

/// <summary>
/// The only window: custom dark title bar with the NOVER logo, the pages, and
/// the window plumbing (size, icon, show/activate). No NOVER logic here.
/// </summary>
public sealed partial class MainWindow : Window
{
    private const int DefaultWidth = 1040;
    private const int DefaultHeight = 720;

    public MainWindow(ShellViewModel viewModel)
    {
        ViewModel = viewModel;
        InitializeComponent();
        Handle = WindowNative.GetWindowHandle(this);
        Title = "NOVER";

        ExtendsContentIntoTitleBar = true;
        SetTitleBar(AppTitleBar);
        ConfigureAppWindow();

        DashboardHost.Child = new DashboardView(viewModel);
        ServersHost.Child = new ServersView(viewModel.Servers);
        AccountHost.Child = new AccountView(viewModel.Account);
        SettingsHost.Child = new SettingsView(viewModel.Settings);
        LoginHost.Child = new LoginView(viewModel.Login);
        RegisterHost.Child = new RegisterView(viewModel.Register);
        PasswordResetHost.Child = new PasswordResetView(viewModel.PasswordReset);
    }

    public ShellViewModel ViewModel { get; }

    /// <summary>Win32 handle (tray callbacks, minimum size).</summary>
    public IntPtr Handle { get; }

    /// <summary>Shows the window (also from the tray), restores it if minimised and brings it to the front.</summary>
    public void ShowAndActivate()
    {
        AppWindow.Show();
        if (AppWindow.Presenter is OverlappedPresenter { State: OverlappedPresenterState.Minimized } presenter)
        {
            presenter.Restore();
        }

        Activate();
        NativeMethods.SetForegroundWindow(Handle);
    }

    private void ConfigureAppWindow()
    {
        var appWindow = AppWindow;
        try
        {
            appWindow.SetIcon(AppPaths.AssetPath("nover.ico"));
        }
        catch (Exception)
        {
            // The executable's own icon is used instead.
        }

        if (AppWindowTitleBar.IsCustomizationSupported())
        {
            var bar = appWindow.TitleBar;
            bar.PreferredHeightOption = TitleBarHeightOption.Tall;
            bar.ButtonBackgroundColor = Colors.Transparent;
            bar.ButtonInactiveBackgroundColor = Colors.Transparent;
            bar.ButtonForegroundColor = Colors.White;
            bar.ButtonInactiveForegroundColor = ColorHelper.FromArgb(0xFF, 0x6B, 0x6B, 0x6B);
            bar.ButtonHoverBackgroundColor = ColorHelper.FromArgb(0xFF, 0x1F, 0x1F, 0x1F);
            bar.ButtonHoverForegroundColor = Colors.White;
            bar.ButtonPressedBackgroundColor = ColorHelper.FromArgb(0xFF, 0x11, 0x11, 0x11);
            bar.ButtonPressedForegroundColor = Colors.White;
        }

        var scale = NativeMethods.GetDpiForWindow(Handle) / 96.0;
        if (scale <= 0)
        {
            scale = 1;
        }

        appWindow.Changed += (_, args) =>
        {
            if (args.DidSizeChange || args.DidPresenterChange || args.DidVisibilityChange)
            {
                UpdateTitleBarInsets();
            }
        };

        var width = (int)(DefaultWidth * scale);
        var height = (int)(DefaultHeight * scale);
        var area = DisplayArea.GetFromWindowId(appWindow.Id, DisplayAreaFallback.Primary).WorkArea;
        width = Math.Min(width, area.Width);
        height = Math.Min(height, area.Height);
        appWindow.MoveAndResize(new RectInt32(
            area.X + ((area.Width - width) / 2),
            area.Y + ((area.Height - height) / 2),
            width,
            height));

        UpdateTitleBarInsets();
    }

    /// <summary>Keeps the status chip clear of the caption buttons (insets are in physical pixels).</summary>
    private void UpdateTitleBarInsets()
    {
        if (!AppWindowTitleBar.IsCustomizationSupported())
        {
            return;
        }

        var scale = NativeMethods.GetDpiForWindow(Handle) / 96.0;
        if (scale <= 0)
        {
            return;
        }

        var bar = AppWindow.TitleBar;
        LeftInsetColumn.Width = new GridLength(Math.Max(bar.LeftInset / scale, 0));
        if (bar.RightInset > 0)
        {
            // Before the window is shown the inset can still be 0; keep the XAML default then.
            RightInsetColumn.Width = new GridLength(bar.RightInset / scale);
        }
    }
}
