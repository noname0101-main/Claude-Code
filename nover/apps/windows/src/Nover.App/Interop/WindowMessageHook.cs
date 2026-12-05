using System.Runtime.InteropServices;
using Nover.Core.Abstractions;
using static Nover.App.Interop.NativeMethods;

namespace Nover.App.Interop;

/// <summary>Something that wants to see the main window's messages (the tray icon).</summary>
internal interface IWindowMessageHandler
{
    /// <summary>Returns true when the message was handled and must not reach the window.</summary>
    bool TryHandle(uint message, IntPtr wParam, IntPtr lParam);
}

/// <summary>
/// Subclasses the WinUI window (comctl32 SetWindowSubclass) for the two things
/// WinUI does not offer: a minimum window size and tray icon callbacks.
/// </summary>
internal sealed class WindowMessageHook : IDisposable
{
    private static readonly UIntPtr SubclassId = new(0x4E4F5652);
    private readonly IntPtr _hwnd;
    private readonly IAppLog _log;
    private readonly SubclassProc _proc; // Kept in a field so the delegate is not collected.
    private readonly List<IWindowMessageHandler> _handlers = new();
    private bool _attached;

    public WindowMessageHook(IntPtr hwnd, IAppLog log)
    {
        _hwnd = hwnd;
        _log = log;
        _proc = WindowProc;
        _attached = SetWindowSubclass(hwnd, _proc, SubclassId, UIntPtr.Zero);
        if (!_attached)
        {
            _log.Warn($"SetWindowSubclass failed ({Marshal.GetLastWin32Error()}).");
        }
    }

    /// <summary>Minimum client size in device-independent pixels (0 = none).</summary>
    public int MinWidth { get; set; }

    public int MinHeight { get; set; }

    public void Add(IWindowMessageHandler handler) => _handlers.Add(handler);

    public void Dispose()
    {
        if (_attached)
        {
            RemoveWindowSubclass(_hwnd, _proc, SubclassId);
            _attached = false;
        }
    }

    private IntPtr WindowProc(IntPtr hWnd, uint msg, IntPtr wParam, IntPtr lParam, UIntPtr id, UIntPtr refData)
    {
        // Exceptions must never cross back into native code.
        try
        {
            if (msg == WM_GETMINMAXINFO && (MinWidth > 0 || MinHeight > 0))
            {
                var result = DefSubclassProc(hWnd, msg, wParam, lParam);
                var info = Marshal.PtrToStructure<MINMAXINFO>(lParam);
                var scale = GetDpiForWindow(hWnd) / 96.0;
                if (scale <= 0)
                {
                    scale = 1;
                }

                info.ptMinTrackSize.X = Math.Max(info.ptMinTrackSize.X, (int)(MinWidth * scale));
                info.ptMinTrackSize.Y = Math.Max(info.ptMinTrackSize.Y, (int)(MinHeight * scale));
                Marshal.StructureToPtr(info, lParam, false);
                return result;
            }

            foreach (var handler in _handlers)
            {
                if (handler.TryHandle(msg, wParam, lParam))
                {
                    return IntPtr.Zero;
                }
            }

            if (msg == WM_DESTROY && _attached)
            {
                RemoveWindowSubclass(hWnd, _proc, SubclassId);
                _attached = false;
            }
        }
        catch (Exception ex)
        {
            _log.Error("Window message handling failed.", ex);
        }

        return DefSubclassProc(hWnd, msg, wParam, lParam);
    }
}
