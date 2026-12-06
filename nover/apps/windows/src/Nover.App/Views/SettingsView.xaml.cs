using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Nover.Core.ViewModels;

namespace Nover.App.Views;

/// <summary>noverd's settings and the app's own.</summary>
public sealed partial class SettingsView : UserControl
{
    public SettingsView(SettingsViewModel viewModel)
    {
        ViewModel = viewModel;
        InitializeComponent();
    }

    public SettingsViewModel ViewModel { get; }

    // RadioButton.IsChecked is a nullable bool, so the choice is passed back by event.
    private void OnNoverDnsChecked(object sender, RoutedEventArgs e) => ViewModel.UseNoverDns = true;

    private void OnCustomDnsChecked(object sender, RoutedEventArgs e) => ViewModel.UseCustomDns = true;
}
