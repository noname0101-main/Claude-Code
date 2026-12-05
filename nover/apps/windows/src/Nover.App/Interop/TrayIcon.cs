using System.Runtime.InteropServices;
using Nover.Core.Abstractions;
using static Nover.App.Interop.NativeMethods;

namespace Nover.App.Interop;

/// <summary>One entry of the tray menu.</summary>
internal sealed record TrayMenuItem(string Text, bool Enabled, Action? Invoke, bool IsDefault = false)
{
    public static TrayMenuItem Separator { get; } = new("-", false, null);

    public bool IsSeparator => ReferenceEquals(this, Separator);

    /// <summary>A disabled line that only shows information (the connection status).</summary>
    public static TrayMenuItem Label(string text) => new(text, false, null);
}

/// <summary>
/// The notification-area icon (Shell_NotifyIcon) with its context menu. Left
/// click opens the window; the menu offers Connect, Disconnect, Open and Quit.
/// Messages arrive through <see cref="WindowMessageHook"/> on the UI thread.
/// </summary>
internal sealed class TrayIcon : IWindowMessageHandler, IDisposable
{
    private const uint IconId = 1;
    private const uint CallbackMessage = WM_APP + 0x4E;

    private readonly IntPtr _hwnd;
    private readonly string _iconPath;
    private readonly IAppLog _log;
    private readonly Action<Action> _post;
    private readonly uint _taskbarCreated;
    private IntPtr _icon;
    private string _toolTip = "NOVER";
    private bool _added;
    private bool _disposed;

    /// <param name="hwnd">Window that receives the callbacks (the main window, also while hidden).</param>
    /// <param name="iconPath">The NOVER .ico file.</param>
    /// <param name="post">Runs menu actions after the menu has closed (on the UI thread).</param>
    public TrayIcon(IntPtr hwnd, string iconPath, Action<Action> post, IAppLog log)
    {
        _hwnd = hwnd;
        _iconPath = iconPath;
        _post = post;
        _log = log;
        _taskbarCreated = RegisterWindowMessageW("TaskbarCreated");
    }

    /// <summary>Left click or Enter on the icon.</summary>
    public event EventHandler? OpenRequested;

    /// <summary>Builds the menu each time it opens, so it always reflects the current state.</summary>
    public Func<IReadOnlyList<TrayMenuItem>>? MenuProvider { get; set; }

    /// <summary>True when the icon is in the notification area (close-to-tray is only safe then).</summary>
    public bool IsVisible => _added;

    public void Show()
    {
        if (_icon == IntPtr.Zero)
        {
            _icon = LoadImageW(IntPtr.Zero, _iconPath, IMAGE_ICON, GetSystemMetrics(SM_CXSMICON), GetSystemMetrics(SM_CYSMICON), LR_LOADFROMFILE);
            if (_icon == IntPtr.Zero)
            {
                _log.Warn($"The tray icon image could not be loaded ({Marshal.GetLastWin32Error()}).");
            }
        }

        Add();
    }

    public void SetToolTip(string text)
    {
        _toolTip = text.Length > 127 ? text[..127] : text;
        if (_added)
        {
            var data = CreateData(NIF_TIP | NIF_SHOWTIP);
            Shell_NotifyIconW(NIM_MODIFY, ref data);
        }
    }

    public bool TryHandle(uint message, IntPtr wParam, IntPtr lParam)
    {
        if (_disposed)
        {
            return false;
        }

        if (message == _taskbarCreated && _taskbarCreated != 0)
        {
            // Explorer restarted: the icon has to be added again.
            _added = false;
            Add();
            return false;
        }

        if (message != CallbackMessage)
        {
            return false;
        }

        // NOTIFYICON_VERSION_4: LOWORD(lParam) is the event, wParam holds the anchor point.
        var notification = (int)((long)lParam & 0xFFFF);
        switch (notification)
        {
            case NIN_SELECT:
            case NIN_KEYSELECT:
                OpenRequested?.Invoke(this, EventArgs.Empty);
                break;
            case WM_CONTEXTMENU:
                ShowMenu(LowWord(wParam), HighWord(wParam));
                break;
        }

        return true;
    }

    public void Dispose()
    {
        if (_disposed)
        {
            return;
        }

        _disposed = true;
        if (_added)
        {
            var data = CreateData(0);
            Shell_NotifyIconW(NIM_DELETE, ref data);
            _added = false;
        }

        if (_icon != IntPtr.Zero)
        {
            DestroyIcon(_icon);
            _icon = IntPtr.Zero;
        }
    }

    private void Add()
    {
        var data = CreateData(NIF_MESSAGE | NIF_ICON | NIF_TIP | NIF_SHOWTIP);
        _added = Shell_NotifyIconW(NIM_ADD, ref data);
        if (!_added)
        {
            _log.Warn("The tray icon could not be added.");
            return;
        }

        data.uVersion = NOTIFYICON_VERSION_4;
        Shell_NotifyIconW(NIM_SETVERSION, ref data);
    }

    private NOTIFYICONDATAW CreateData(uint flags) => new()
    {
        cbSize = (uint)Marshal.SizeOf<NOTIFYICONDATAW>(),
        hWnd = _hwnd,
        uID = IconId,
        uFlags = flags,
        uCallbackMessage = CallbackMessage,
        hIcon = _icon,
        szTip = _toolTip,
        szInfo = "",
        szInfoTitle = "",
    };

    private void ShowMenu(int x, int y)
    {
        var items = MenuProvider?.Invoke();
        if (items is null || items.Count == 0)
        {
            return;
        }

        var menu = CreatePopupMenu();
        if (menu == IntPtr.Zero)
        {
            return;
        }

        try
        {
            for (var i = 0; i < items.Count; i++)
            {
                var item = items[i];
                if (item.IsSeparator)
                {
                    AppendMenuW(menu, MF_SEPARATOR, UIntPtr.Zero, null);
                    continue;
                }

                var flags = MF_STRING;
                if (!item.Enabled)
                {
                    flags |= MF_GRAYED | MF_DISABLED;
                }

                if (item.IsDefault)
                {
                    flags |= MF_DEFAULT;
                }

                // Command ids start at 1; 0 means "nothing chosen".
                AppendMenuW(menu, flags, (UIntPtr)(uint)(i + 1), item.Text.Replace("&", "&&", StringComparison.Ordinal));
            }

            if (x == 0 && y == 0 && GetCursorPos(out var cursor))
            {
                x = cursor.X;
                y = cursor.Y;
            }

            // Required so the menu closes when the user clicks elsewhere (KB135788).
            SetForegroundWindow(_hwnd);
            var chosen = TrackPopupMenuEx(menu, TPM_RETURNCMD | TPM_RIGHTBUTTON | TPM_NONOTIFY | TPM_BOTTOMALIGN, x, y, _hwnd, IntPtr.Zero);
            PostMessageW(_hwnd, WM_NULL, IntPtr.Zero, IntPtr.Zero);

            if (chosen > 0 && chosen <= items.Count && items[(int)chosen - 1] is { Enabled: true, Invoke: { } action })
            {
                _post(action);
            }
        }
        finally
        {
            DestroyMenu(menu);
        }
    }
}

/// <summary>Lets the Win32 tray menu follow the dark theme on Windows 10 1903+ and 11.</summary>
internal static class DarkMenus
{
    private const int ForceDark = 2;

    public static void Enable(IAppLog log)
    {
        if (!OperatingSystem.IsWindowsVersionAtLeast(10, 0, 18362))
        {
            return;
        }

        try
        {
            SetPreferredAppMode(ForceDark);
            FlushMenuThemes();
        }
        catch (Exception ex) when (ex is EntryPointNotFoundException or DllNotFoundException)
        {
            log.Info("Dark menus are not available; the tray menu uses the system style.");
        }
    }
}
