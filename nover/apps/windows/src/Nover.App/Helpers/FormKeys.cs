using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Windows.System;

namespace Nover.App.Helpers;

/// <summary>Enter in a text or password field submits the form it belongs to.</summary>
public static class FormKeys
{
    public static void SubmitOnEnter(KeyRoutedEventArgs e, System.Windows.Input.ICommand command)
    {
        if (e.Key != VirtualKey.Enter || e.KeyStatus.WasKeyDown)
        {
            return;
        }

        // Only from the fields themselves: Enter on a focused button or link already activates it.
        if (e.OriginalSource is not (TextBox or PasswordBox))
        {
            return;
        }

        if (command.CanExecute(null))
        {
            e.Handled = true;
            command.Execute(null);
        }
    }
}
