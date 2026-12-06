using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml.Controls;
using Nover.Core.ViewModels;

namespace Nover.App.Views;

/// <summary>All servers: search, sort, favourites, connect.</summary>
public sealed partial class ServersView : UserControl
{
    private readonly DispatcherQueueTimer _timer;

    public ServersView(ServersViewModel viewModel)
    {
        ViewModel = viewModel;
        InitializeComponent();

        // Keeps "Updated … ago" current.
        _timer = DispatcherQueue.GetForCurrentThread().CreateTimer();
        _timer.Interval = TimeSpan.FromSeconds(20);
        _timer.Tick += (_, _) => ViewModel.Tick();
        Loaded += (_, _) => _timer.Start();
        Unloaded += (_, _) => _timer.Stop();
    }

    public ServersViewModel ViewModel { get; }
}
