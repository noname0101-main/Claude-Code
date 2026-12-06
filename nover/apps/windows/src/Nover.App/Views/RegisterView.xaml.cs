using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Nover.App.Helpers;
using Nover.Core.ViewModels;

namespace Nover.App.Views;

/// <summary>Create an account.</summary>
public sealed partial class RegisterView : UserControl
{
    public RegisterView(RegisterViewModel viewModel)
    {
        ViewModel = viewModel;
        InitializeComponent();
    }

    public RegisterViewModel ViewModel { get; }

    private void OnFormKeyDown(object sender, KeyRoutedEventArgs e) => FormKeys.SubmitOnEnter(e, ViewModel.SubmitCommand);
}
