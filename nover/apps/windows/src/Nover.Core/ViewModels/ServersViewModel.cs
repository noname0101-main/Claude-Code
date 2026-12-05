using System.Collections.ObjectModel;
using System.ComponentModel;
using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using Nover.Core.Abstractions;
using Nover.Core.Ipc;
using Nover.Core.Localization;
using Nover.Core.Models;
using Nover.Core.Presentation;
using Nover.Core.Services;

namespace Nover.Core.ViewModels;

/// <summary>
/// Server list: search, grouping by country, favourites on top, sorting by
/// recommended → latency (or by name). Only servers noverd reported are shown.
/// </summary>
public sealed partial class ServersViewModel : ObservableObject
{
    private readonly NoverSession _session;
    private readonly ConnectionController _connection;
    private readonly ILocalizer _loc;
    private readonly TimeProvider _time;
    private readonly IAppLog _log;

    [ObservableProperty] private string _searchText = "";
    [ObservableProperty] private SortOption _selectedSort;
    [ObservableProperty] private bool _isEmpty = true;
    [ObservableProperty] private string _emptyText = "";
    [ObservableProperty] private string? _errorMessage;
    [ObservableProperty] private string _updatedText = Formatters.Dash;
    [ObservableProperty] private bool _isRefreshing;
    [ObservableProperty] private string _recommendedTitle = Formatters.Dash;
    [ObservableProperty] private string _recommendedDetail = "";
    [ObservableProperty] private bool _hasRecommended;
    [ObservableProperty] private bool _isRecommendedCurrent;
    [ObservableProperty] private string _recommendedMarkerText = "";
    [ObservableProperty] private ColorToken _recommendedMarkerColor = ColorToken.TextSecondary;
    [ObservableProperty] private bool _showMap;

    public ServersViewModel(NoverSession session, ConnectionController connection, ILocalizer loc, TimeProvider? time = null, IAppLog? log = null)
    {
        _session = session;
        _connection = connection;
        _loc = loc;
        _time = time ?? TimeProvider.System;
        _log = log ?? NullLog.Instance;

        SortOptions = new[]
        {
            new SortOption(ServerSortMode.Recommended, loc.Get(S.Servers_SortRecommended)),
            new SortOption(ServerSortMode.Name, loc.Get(S.Servers_SortName)),
        };
        _selectedSort = SortOptions[0];
        Map = new WorldMapViewModel(session, connection, loc);

        _session.PropertyChanged += OnSessionChanged;
        _connection.PropertyChanged += OnConnectionChanged;
        Rebuild();
    }

    public IReadOnlyList<SortOption> SortOptions { get; }

    public ObservableCollection<ServerGroupViewModel> Groups { get; } = new();

    /// <summary>The map view of the same servers (shown instead of the list when <see cref="ShowMap"/>).</summary>
    public WorldMapViewModel Map { get; }

    public bool ShowList => !ShowMap;

    public bool HasError => !string.IsNullOrEmpty(ErrorMessage);

    /// <summary>All server rows currently shown (a favourite appears twice: in Favourites and in its country).</summary>
    public IEnumerable<ServerItemViewModel> AllItems => Groups.SelectMany(g => g.Items);

    [RelayCommand]
    private async Task RefreshAsync()
    {
        IsRefreshing = true;
        ErrorMessage = null;
        try
        {
            await _session.RefreshServersAsync(refresh: true);
        }
        catch (IpcException ex)
        {
            ErrorMessage = ErrorMessages.For(ex, _loc);
        }
        finally
        {
            IsRefreshing = false;
        }
    }

    [RelayCommand]
    private Task ConnectRecommendedAsync() => _connection.ConnectToAsync(null);

    [RelayCommand]
    private void ClearSearch() => SearchText = "";

    [RelayCommand]
    private void ShowListView() => ShowMap = false;

    [RelayCommand]
    private void ShowMapView() => ShowMap = true;

    partial void OnShowMapChanged(bool value) => OnPropertyChanged(nameof(ShowList));

    partial void OnSearchTextChanged(string value) => Rebuild();

    partial void OnSelectedSortChanged(SortOption value)
    {
        if (value is null)
        {
            SelectedSort = SortOptions[0];
            return;
        }

        Rebuild();
    }

    partial void OnErrorMessageChanged(string? value) => OnPropertyChanged(nameof(HasError));

    /// <summary>Re-evaluates the "updated … ago" text (called by the view on a timer or on navigation).</summary>
    public void Tick() => UpdatedText = _session.ServersUpdatedAt is null
        ? Formatters.Dash
        : Formatters.Ago(_session.ServersUpdatedAt, _time.GetUtcNow(), _loc);

    private void OnSessionChanged(object? sender, PropertyChangedEventArgs e)
    {
        switch (e.PropertyName)
        {
            case nameof(NoverSession.Servers):
            case nameof(NoverSession.IsLoggedIn):
                Rebuild();
                break;
            case nameof(NoverSession.State):
                UpdateMarkers();
                break;
            case nameof(NoverSession.ServersUpdatedAt):
                Tick();
                break;
        }
    }

    private void OnConnectionChanged(object? sender, PropertyChangedEventArgs e)
    {
        if (e.PropertyName == nameof(ConnectionController.SelectedServerId))
        {
            UpdateMarkers();
        }
    }

    private void Rebuild()
    {
        var servers = _session.IsLoggedIn ? _session.Servers : Array.Empty<ServerView>();
        var matching = servers.Where(s => ServerRanking.Matches(s, SearchText)).ToList();
        var groups = BuildGroups(matching, SelectedSort.Mode);

        Groups.Clear();
        foreach (var group in groups)
        {
            Groups.Add(group);
        }

        IsEmpty = Groups.Count == 0;
        EmptyText = servers.Count == 0
            ? _loc.Get(S.Servers_EmptyNone)
            : _loc.Format(S.Servers_EmptySearch, SearchText.Trim());

        var recommended = ServerRanking.PickRecommended(servers);
        HasRecommended = recommended is not null;
        RecommendedTitle = recommended is null ? _loc.Get(S.Servers_NoneOnline) : Formatters.Location(recommended);
        RecommendedDetail = recommended is null
            ? ""
            : _loc.Format(S.Servers_RecommendedDetail, Formatters.Latency(recommended.LatencyMs, _loc), Formatters.Load(recommended.Load, _loc));

        UpdateMarkers();
        Tick();
    }

    private List<ServerGroupViewModel> BuildGroups(IReadOnlyList<ServerView> servers, ServerSortMode mode)
    {
        var result = new List<ServerGroupViewModel>();

        var favorites = ServerRanking.Sort(servers.Where(s => s.Favorite));
        if (favorites.Count > 0)
        {
            result.Add(new ServerGroupViewModel(
                "favorites",
                _loc.Get(S.Servers_Favorites),
                CountText(favorites.Count),
                favorites.Select(CreateItem).ToList(),
                isFavorites: true));
        }

        var countries = servers
            .GroupBy(s => s.CountryCode.ToUpperInvariant())
            .Select(g => (Code: g.Key, Servers: ServerRanking.Sort(g)))
            .ToList();

        IEnumerable<(string Code, IReadOnlyList<ServerView> Servers)> ordered = mode == ServerSortMode.Name
            ? countries.OrderBy(c => c.Servers[0].Country, StringComparer.CurrentCultureIgnoreCase)
            : countries.OrderBy(c => c.Servers[0], ServerRanking.Comparer);

        foreach (var (code, list) in ordered)
        {
            var title = string.IsNullOrWhiteSpace(list[0].Country) ? Formatters.CountryBadge(code) : list[0].Country;
            result.Add(new ServerGroupViewModel(code, title, CountText(list.Count), list.Select(CreateItem).ToList(), isFavorites: false));
        }

        return result;
    }

    private string CountText(int count) =>
        count == 1 ? _loc.Get(S.Servers_CountOne) : _loc.Format(S.Servers_CountMany, count);

    private ServerItemViewModel CreateItem(ServerView server) =>
        new(server, _loc, item => _connection.ConnectToAsync(item.Id), ToggleFavoriteAsync);

    private void UpdateMarkers()
    {
        var state = _session.State;
        var marker = ConnectionPresenter.MarkerFor(state);
        var currentId = marker is null ? null : state.Server?.Id;
        var markerText = marker is null ? "" : _loc.Get(marker.LabelKey);
        var markerColor = marker?.Color ?? ColorToken.TextSecondary;
        foreach (var item in AllItems)
        {
            item.IsCurrent = currentId is not null && string.Equals(item.Id, currentId, StringComparison.Ordinal);
            item.CurrentText = item.IsCurrent ? markerText : "";
            item.CurrentColor = markerColor;
            item.IsSelected = string.Equals(item.Id, _connection.SelectedServerId, StringComparison.Ordinal);
        }

        var recommended = ServerRanking.PickRecommended(_session.Servers);
        IsRecommendedCurrent = currentId is not null && recommended is not null && string.Equals(recommended.Id, currentId, StringComparison.Ordinal);
        RecommendedMarkerText = IsRecommendedCurrent ? markerText : "";
        RecommendedMarkerColor = markerColor;
    }

    private async Task ToggleFavoriteAsync(ServerItemViewModel item)
    {
        var desired = !item.IsFavorite;
        var original = _session.FindServer(item.Id);
        ErrorMessage = null;

        // Optimistic: show the change at once, undo it if noverd refuses.
        foreach (var row in AllItems.Where(r => r.Id == item.Id))
        {
            row.IsFavorite = desired;
        }

        try
        {
            await _session.Daemon.SetFavoriteAsync(item.Id, desired);
            if (original is not null)
            {
                _session.ReplaceServer(original.With(favorite: desired));
            }
        }
        catch (IpcException ex)
        {
            _log.Info($"favorite failed: {ex.Code}");
            foreach (var row in AllItems.Where(r => r.Id == item.Id))
            {
                row.IsFavorite = !desired;
            }

            ErrorMessage = ErrorMessages.For(ex, _loc);
        }
    }
}
