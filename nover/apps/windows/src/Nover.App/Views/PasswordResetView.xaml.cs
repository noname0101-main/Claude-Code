using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Nover.App.Helpers;
using Nover.Core.ViewModels;

namespace Nover.App.Views;

/// <summary>Reset a forgotten password with a code sent by e-mail.</summary>
public sealed partial class PasswordResetView : UserControl
{
    public PasswordResetView(PasswordResetViewModel viewModel)
    {
        ViewModel = viewModel;
        InitializeComponent();
    }

    public PasswordResetViewModel ViewModel { get; }

    private void OnFormKeyDown(object sender, KeyRoutedEventArgs e) => FormKeys.SubmitOnEnter(e, ViewModel.SubmitCommand);
}
