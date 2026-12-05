using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using Nover.Core.Localization;
using Nover.Core.Models;
using Nover.Core.Presentation;

namespace Nover.Core.ViewModels;

/// <summary>One row in a server list. Every value comes from noverd; unknown values show "—".</summary>
public sealed partial class ServerItemViewModel : ObservableObject
{
    private readonly Func<ServerItemViewModel, Task> _connect;
    private readonly Func<ServerItemViewModel, Task> _toggleFavorite;

    [ObservableProperty] private bool _isFavorite;
    [ObservableProperty] private bool _isCurrent;
    [ObservableProperty] private string _currentText = "";
    [ObservableProperty] private ColorToken _currentColor = ColorToken.TextSecondary;
    [ObservableProperty] private bool _isSelected;

    public ServerItemViewModel(
        ServerView server,
        ILocalizer loc,
        Func<ServerItemViewModel, Task> connect,
        Func<ServerItemViewModel, Task> toggleFavorite)
    {
        Server = server;
        _connect = connect;
        _toggleFavorite = toggleFavorite;
        _isFavorite = server.Favorite;

        Id = server.Id;
        City = Formatters.Text(server.City);
        Country = Formatters.Text(server.Country);
        Badge = Formatters.CountryBadge(server.CountryCode);
        LatencyText = Formatters.Latency(server.LatencyMs, loc);
        LoadText = Formatters.Load(server.Load, loc);
        IsAvailable = server.IsOnline;
        IsRecommended = server.Recommended && server.IsOnline;
        StatusText = server.Status switch
        {
            ServerStatuses.Online => "",
            ServerStatuses.Maintenance => loc.Get(S.Server_Maintenance),
            _ => loc.Get(S.Server_Offline),
        };
        FavoriteLabel = loc.Get(S.Servers_FavoriteToggle);
        ConnectLabel = loc.Format(S.Servers_ConnectTo, Formatters.Location(server));
    }

    public ServerView Server { get; }

    public string Id { get; }

    public string City { get; }

    public string Country { get; }

    public string Badge { get; }

    public string LatencyText { get; }

    public string LoadText { get; }

    /// <summary>Empty for online servers; "Offline"/"Maintenance" otherwise.</summary>
    public string StatusText { get; }

    public bool HasStatus => StatusText.Length > 0;

    public bool IsAvailable { get; }

    public bool IsRecommended { get; }

    /// <summary>Accessible name of the favourite button.</summary>
    public string FavoriteLabel { get; }

    /// <summary>Accessible name of the row.</summary>
    public string ConnectLabel { get; }

    [RelayCommand(CanExecute = nameof(IsAvailable))]
    private Task ConnectAsync() => _connect(this);

    [RelayCommand]
    private Task ToggleFavoriteAsync() => _toggleFavorite(this);
}

/// <summary>A titled group of servers (a country, or the favourites).</summary>
public sealed class ServerGroupViewModel
{
    public ServerGroupViewModel(string key, string title, string subtitle, IReadOnlyList<ServerItemViewModel> items, bool isFavorites)
    {
        Key = key;
        Title = title;
        Subtitle = subtitle;
        Items = items;
        IsFavorites = isFavorites;
    }

    public string Key { get; }

    public string Title { get; }

    public string Subtitle { get; }

    public IReadOnlyList<ServerItemViewModel> Items { get; }

    public bool IsFavorites { get; }
}

/// <summary>An entry of the dashboard's country picker. <see cref="Code"/> null = recommended server.</summary>
public sealed class CountryOption
{
    public CountryOption(string? code, string name)
    {
        Code = code;
        Name = name;
    }

    public string? Code { get; }

    public string Name { get; }

    public override string ToString() => Name;
}

public enum ServerSortMode
{
    Recommended,
    Name,
}

public sealed class SortOption
{
    public SortOption(ServerSortMode mode, string name)
    {
        Mode = mode;
        Name = name;
    }

    public ServerSortMode Mode { get; }

    public string Name { get; }

    public override string ToString() => Name;
}
