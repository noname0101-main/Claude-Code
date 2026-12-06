using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Nover.App.Helpers;
using Nover.Core.ViewModels;

namespace Nover.App.Views;

/// <summary>Sign in.</summary>
public sealed partial class LoginView : UserControl
{
    public LoginView(LoginViewModel viewModel)
    {
        ViewModel = viewModel;
        InitializeComponent();
    }

    public LoginViewModel ViewModel { get; }

    private void OnFormKeyDown(object sender, KeyRoutedEventArgs e) => FormKeys.SubmitOnEnter(e, ViewModel.SubmitCommand);
}
