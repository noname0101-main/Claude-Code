using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Nover.Core.Abstractions;

namespace Nover.App.Services;

/// <summary>Confirmation dialogs (sign out, remove device) shown over the main window.</summary>
internal sealed class ContentDialogService : IDialogService
{
    private bool _open;

    /// <summary>Returns the XamlRoot of the visible main window, or null when it is hidden.</summary>
    public Func<XamlRoot?>? RootProvider { get; set; }

    public async Task<bool> ConfirmAsync(string title, string message, string confirmText, string cancelText)
    {
        var root = RootProvider?.Invoke();
        if (root is null || _open)
        {
            return false;
        }

        _open = true;
        try
        {
            var dialog = new ContentDialog
            {
                XamlRoot = root,
                Title = title,
                Content = new TextBlock { Text = message, TextWrapping = TextWrapping.Wrap, MaxWidth = 420 },
                PrimaryButtonText = confirmText,
                CloseButtonText = cancelText,
                DefaultButton = ContentDialogButton.Close,
                RequestedTheme = ElementTheme.Dark,
            };
            if (Application.Current.Resources.TryGetValue("DefaultContentDialogStyle", out var style) && style is Style dialogStyle)
            {
                dialog.Style = dialogStyle;
            }

            return await dialog.ShowAsync() == ContentDialogResult.Primary;
        }
        finally
        {
            _open = false;
        }
    }
}
