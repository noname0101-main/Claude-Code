using Microsoft.UI.Xaml.Controls;
using Nover.Core.ViewModels;

namespace Nover.App.Views;

/// <summary>E-mail, subscription, devices and sign out.</summary>
public sealed partial class AccountView : UserControl
{
    public AccountView(AccountViewModel viewModel)
    {
        ViewModel = viewModel;
        InitializeComponent();
    }

    public AccountViewModel ViewModel { get; }
}
