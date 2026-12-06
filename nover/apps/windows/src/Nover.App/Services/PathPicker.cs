using Nover.Core.Abstractions;
using Windows.Storage.Pickers;
using WinRT.Interop;

namespace Nover.App.Services;

/// <summary>The Windows file and folder dialogs (split tunnelling), opened over the main window.</summary>
internal sealed class PathPicker : IPathPicker
{
    /// <summary>Returns the main window's handle.</summary>
    public Func<IntPtr>? WindowProvider { get; set; }

    public async Task<string?> PickProgramAsync()
    {
        var picker = new FileOpenPicker
        {
            SuggestedStartLocation = PickerLocationId.ComputerFolder,
            ViewMode = PickerViewMode.List,
        };
        picker.FileTypeFilter.Add(".exe");
        Attach(picker);
        var file = await picker.PickSingleFileAsync();
        return string.IsNullOrEmpty(file?.Path) ? null : file.Path;
    }

    public async Task<string?> PickFolderAsync()
    {
        var picker = new FolderPicker
        {
            SuggestedStartLocation = PickerLocationId.ComputerFolder,
            ViewMode = PickerViewMode.List,
        };
        picker.FileTypeFilter.Add("*");
        Attach(picker);
        var folder = await picker.PickSingleFolderAsync();
        return string.IsNullOrEmpty(folder?.Path) ? null : folder.Path;
    }

    // An unpackaged app must tell the dialog which window owns it.
    private void Attach(object picker)
    {
        var hwnd = WindowProvider?.Invoke() ?? IntPtr.Zero;
        if (hwnd == IntPtr.Zero)
        {
            throw new InvalidOperationException("The main window is not open.");
        }

        InitializeWithWindow.Initialize(picker, hwnd);
    }
}
