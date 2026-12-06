using System.ComponentModel;
using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using Nover.Core.Localization;
using Nover.Core.Models;
using Nover.Core.Presentation;
using Nover.Core.Services;

namespace Nover.Core.ViewModels;

/// <summary>
/// The server map (dashboard card and the servers page's map view). Places
/// only servers whose location an administrator entered, and says how many
/// are not on the map. Clicking a place connects to its best online server,
/// like clicking a row in the server list.
/// </summary>
public sealed partial class WorldMapViewModel : ObservableObject
{
    private readonly NoverSession _session;
    private readonly ConnectionController _connection;
    private readonly ILocalizer _loc;
    private WorldMapPicture _picture = WorldMapPicture.Empty;

    [ObservableProperty] private IReadOnlyList<MapMarker> _markers = Array.Empty<MapMarker>();
    [ObservableProperty] private string _noteText = "";
    [ObservableProperty] private bool _hasNote;

    public WorldMapViewModel(NoverSession session, ConnectionController connection, ILocalizer loc)
    {
        _session = session;
        _connection = connection;
        _loc = loc;
        _session.PropertyChanged += OnChanged;
        _connection.PropertyChanged += OnChanged;
        Rebuild();
    }

    [RelayCommand]
    private Task ConnectAsync(string? serverId) =>
        string.IsNullOrEmpty(serverId) ? Task.CompletedTask : _connection.ConnectToAsync(serverId);

    private void OnChanged(object? sender, PropertyChangedEventArgs e)
    {
        switch (e.PropertyName)
        {
            case nameof(NoverSession.Servers):
            case nameof(NoverSession.State):
            case nameof(NoverSession.IsLoggedIn):
            case nameof(ConnectionController.SelectedServerId):
                Rebuild();
                break;
        }
    }

    private void Rebuild()
    {
        var servers = _session.IsLoggedIn ? _session.Servers : Array.Empty<ServerView>();
        var picture = WorldMapPresenter.Build(servers, _session.IsReady ? _session.State : null, _connection.SelectedServerId, _loc);
        if (!picture.SameAs(_picture))
        {
            _picture = picture;
            Markers = picture.Markers;
        }

        NoteText = servers.Count == 0 ? ""
            : picture.Markers.Count == 0 ? _loc.Get(S.Map_NoLocations)
            : picture.Unplaced == 1 ? _loc.Get(S.Map_UnplacedOne)
            : picture.Unplaced > 1 ? _loc.Format(S.Map_UnplacedMany, picture.Unplaced)
            : "";
        HasNote = NoteText.Length > 0;
    }
}
