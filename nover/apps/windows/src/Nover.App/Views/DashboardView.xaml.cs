using Microsoft.UI.Xaml.Controls;
using Nover.Core.ViewModels;

namespace Nover.App.Views;

/// <summary>Home: connection status, the main button, servers and connection details.</summary>
public sealed partial class DashboardView : UserControl
{
    public DashboardView(ShellViewModel shell)
    {
        Shell = shell;
        ViewModel = shell.Dashboard;
        InitializeComponent();
    }

    public ShellViewModel Shell { get; }

    public DashboardViewModel ViewModel { get; }
}
