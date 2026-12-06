using Nover.Core.Localization;
using Nover.Core.Models;

namespace Nover.Core.Presentation;

/// <summary>
/// The projection of the world map picture (brand/map/world-map.png):
/// equirectangular, longitude -180..180 across the width and latitude 84..-58
/// down the height. Keep in step with brand/map/generate.py.
/// </summary>
public static class WorldMapProjection
{
    public const double LatitudeTop = 84;
    public const double LatitudeBottom = -58;

    /// <summary>Width divided by height of the map picture.</summary>
    public const double AspectRatio = 360.0 / (LatitudeTop - LatitudeBottom);

    /// <summary>
    /// Position as a fraction (0..1) of the picture's width and height, or null
    /// when a coordinate is missing or not a valid latitude/longitude. A server
    /// beyond the picture's latitude range is drawn at its top or bottom edge.
    /// </summary>
    public static (double X, double Y)? Project(double? latitude, double? longitude)
    {
        if (latitude is not { } lat || longitude is not { } lon ||
            !double.IsFinite(lat) || !double.IsFinite(lon) ||
            lat is < -90 or > 90 || lon is < -180 or > 180)
        {
            return null;
        }

        var x = (lon + 180) / 360;
        var y = (LatitudeTop - Math.Clamp(lat, LatitudeBottom, LatitudeTop)) / (LatitudeTop - LatitudeBottom);
        return (x, y);
    }
}

public enum MapMarkerKind
{
    /// <summary>At least one server here is online.</summary>
    Available,

    /// <summary>Every server here is offline or in maintenance.</summary>
    Unavailable,

    /// <summary>noverd is using (or connecting to) a server here.</summary>
    InUse,
}

/// <summary>
/// One place on the map: every server with the same entered coordinates.
/// <see cref="ConnectServerId"/> is the server a click connects to (the best
/// online one there), or null when a click does nothing.
/// </summary>
public sealed record MapMarker(
    string Key,
    double X,
    double Y,
    MapMarkerKind Kind,
    ColorToken Color,
    bool IsSelected,
    string Title,
    string ToolTip,
    string AccessibleName,
    string MenuText,
    string? ConnectServerId);

public sealed record WorldMapPicture(IReadOnlyList<MapMarker> Markers, int Unplaced)
{
    public static WorldMapPicture Empty { get; } = new(Array.Empty<MapMarker>(), 0);

    public bool SameAs(WorldMapPicture other) => Unplaced == other.Unplaced && Markers.SequenceEqual(other.Markers);
}

/// <summary>
/// Builds the map's markers from noverd's server list. Only servers with an
/// entered location are placed; the others are counted so the app can say so.
/// The marker of the server in use follows <see cref="ConnectionPresenter.MarkerFor"/>:
/// "Connected" (green) only when noverd reports protected.
/// </summary>
public static class WorldMapPresenter
{
    public static WorldMapPicture Build(IReadOnlyList<ServerView> servers, DaemonState? state, string? selectedServerId, ILocalizer loc)
    {
        var marker = ConnectionPresenter.MarkerFor(state);
        var inUseId = marker is null ? null : state?.Server?.Id;
        var unplaced = 0;
        var places = new List<(double X, double Y, List<ServerView> Servers)>();
        foreach (var server in servers)
        {
            if (WorldMapProjection.Project(server.Latitude, server.Longitude) is not { } p)
            {
                unplaced++;
                continue;
            }

            var place = places.FindIndex(x => x.X == p.X && x.Y == p.Y);
            if (place < 0)
            {
                places.Add((p.X, p.Y, new List<ServerView> { server }));
            }
            else
            {
                places[place].Servers.Add(server);
            }
        }

        var markers = new List<MapMarker>(places.Count);
        foreach (var (x, y, list) in places)
        {
            var ranked = ServerRanking.Sort(list);
            var inUse = inUseId is not null && ranked.Any(s => s.Id == inUseId);
            var best = ranked.FirstOrDefault(s => s.IsOnline);
            var kind = inUse ? MapMarkerKind.InUse : best is not null ? MapMarkerKind.Available : MapMarkerKind.Unavailable;
            var color = kind switch
            {
                MapMarkerKind.InUse => marker!.Color,
                MapMarkerKind.Available => ColorToken.TextPrimary,
                _ => ColorToken.TextTertiary,
            };
            var title = Formatters.Location(ranked[0]);
            var lines = new List<string> { title };
            foreach (var s in ranked)
            {
                var detail = loc.Format(S.Map_ServerLine, Formatters.Latency(s.LatencyMs, loc), Formatters.Load(s.Load, loc));
                string? status = s.Id == inUseId ? loc.Get(marker!.LabelKey)
                    : s.Status == ServerStatuses.Online ? null
                    : loc.Get(s.Status == ServerStatuses.Maintenance ? S.Server_Maintenance : S.Server_Offline);
                lines.Add(status is null ? detail : $"{status} · {detail}");
            }

            var connectId = inUse ? null : best?.Id;
            var placeState = inUse ? loc.Get(marker!.LabelKey)
                : best is null ? loc.Get(ranked.All(s => s.Status == ServerStatuses.Maintenance) ? S.Server_Maintenance : S.Server_Offline)
                : null;
            markers.Add(new MapMarker(
                Key: string.Join(",", ranked.Select(s => s.Id)),
                X: x,
                Y: y,
                Kind: kind,
                Color: color,
                IsSelected: selectedServerId is not null && ranked.Any(s => s.Id == selectedServerId),
                Title: title,
                ToolTip: string.Join("\n", lines),
                AccessibleName: connectId is null ? title : loc.Format(S.Servers_ConnectTo, title),
                MenuText: connectId is not null ? loc.Format(S.Servers_ConnectTo, title) : placeState is null ? title : $"{title} · {placeState}",
                ConnectServerId: connectId));
        }

        // Draw the selected place above the others and the one in use on top.
        var ordered = markers
            .OrderBy(m => m.Kind == MapMarkerKind.InUse ? 2 : m.IsSelected ? 1 : 0)
            .ThenBy(m => m.Key, StringComparer.Ordinal)
            .ToList();
        return new WorldMapPicture(ordered, unplaced);
    }

    /// <summary>
    /// <paramref name="marker"/> and every other marker drawn within
    /// <paramref name="radius"/> of it on a map of <paramref name="width"/> ×
    /// <paramref name="height"/>, nearest first. Nearby cities overlap on the
    /// map, so the tooltip and a click offer all of them.
    /// </summary>
    public static IReadOnlyList<MapMarker> Near(IReadOnlyList<MapMarker> markers, MapMarker marker, double width, double height, double radius)
    {
        double Distance(MapMarker m) => Math.Sqrt(Math.Pow((m.X - marker.X) * width, 2) + Math.Pow((m.Y - marker.Y) * height, 2));
        return markers
            .Where(m => ReferenceEquals(m, marker) || m == marker || Distance(m) <= radius)
            .OrderBy(m => m == marker ? 0 : 1)
            .ThenBy(Distance)
            .ToList();
    }
}
