package store

import (
	"context"
	"errors"
	"net/netip"
	"time"

	"github.com/jackc/pgx/v5"
	"github.com/jackc/pgx/v5/pgconn"
)

// Server is a VPN node.
type Server struct {
	ID           string
	CountryCode  string
	Country      string
	City         string
	Endpoint     string
	PublicKey    string
	ExitIPv4     *netip.Addr
	ExitIPv6     *netip.Addr
	DNS          []string
	CapacityMbps *int
	AdminStatus  string // active, maintenance, disabled
	Location     *Location
	CreatedAt    time.Time

	LastHeartbeat  *time.Time
	NodeVersion    *string
	Peers          *int
	ActivePeers    *int
	ConnectedPeers *int
	RxBytes        *int64
	TxBytes        *int64
	Load           *int
	UptimeS        *int64
}

// Location is where a server is, in degrees (WGS 84).
type Location struct {
	Latitude  float64
	Longitude float64
}

// OnlineWindow is how recent a heartbeat must be for a server to count as
// online.
const OnlineWindow = 90 * time.Second

// Online reports whether the node is reachable and in service.
func (s *Server) Online(now time.Time) bool {
	return s.AdminStatus == "active" && s.LastHeartbeat != nil && now.Sub(*s.LastHeartbeat) < OnlineWindow
}

// Status is the public status: online, offline or maintenance. Disabled
// servers are not shown to users at all.
func (s *Server) Status(now time.Time) string {
	switch {
	case s.AdminStatus == "maintenance":
		return "maintenance"
	case s.Online(now):
		return "online"
	default:
		return "offline"
	}
}

const serverCols = `id, country_code, country, city, endpoint, public_key, exit_ipv4, exit_ipv6, dns, capacity_mbps,
	admin_status, created_at, last_heartbeat_at, node_version, peers, active_peers, connected_peers, rx_bytes, tx_bytes, load, uptime_s,
	latitude, longitude`

func scanServer(row pgx.Row) (Server, error) {
	var x Server
	var lat, lon *float64
	err := row.Scan(&x.ID, &x.CountryCode, &x.Country, &x.City, &x.Endpoint, &x.PublicKey, &x.ExitIPv4, &x.ExitIPv6,
		&x.DNS, &x.CapacityMbps, &x.AdminStatus, &x.CreatedAt, &x.LastHeartbeat, &x.NodeVersion, &x.Peers,
		&x.ActivePeers, &x.ConnectedPeers, &x.RxBytes, &x.TxBytes, &x.Load, &x.UptimeS, &lat, &lon)
	if lat != nil && lon != nil {
		x.Location = &Location{Latitude: *lat, Longitude: *lon}
	}
	return x, mapErr(err)
}

// ListServers lists servers. With includeDisabled false, disabled servers
// are left out.
func (s *Store) ListServers(ctx context.Context, includeDisabled bool) ([]Server, error) {
	rows, err := s.pool.Query(ctx, `SELECT `+serverCols+` FROM servers
		WHERE $1 OR admin_status <> 'disabled' ORDER BY country, city, id`, includeDisabled)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, func(r pgx.CollectableRow) (Server, error) { return scanServer(r) })
}

// ServerByID returns one server.
func (s *Store) ServerByID(ctx context.Context, id string) (Server, error) {
	return scanServer(s.pool.QueryRow(ctx, `SELECT `+serverCols+` FROM servers WHERE id = $1`, id))
}

// ServerByNodeToken returns the server a node token belongs to.
func (s *Store) ServerByNodeToken(ctx context.Context, tokenHash []byte) (Server, error) {
	return scanServer(s.pool.QueryRow(ctx, `SELECT `+serverCols+` FROM servers WHERE node_token_hash = $1`, tokenHash))
}

// ServerByExitIP returns the active server with this exit address.
func (s *Store) ServerByExitIP(ctx context.Context, ip netip.Addr) (Server, error) {
	return scanServer(s.pool.QueryRow(ctx, `SELECT `+serverCols+` FROM servers
		WHERE admin_status <> 'disabled' AND (exit_ipv4 = $1 OR exit_ipv6 = $1) LIMIT 1`, ip))
}

// ServerInput holds the administrator-editable fields of a server.
type ServerInput struct {
	ID           string
	CountryCode  string
	Country      string
	City         string
	Endpoint     string
	PublicKey    string
	ExitIPv4     *netip.Addr
	ExitIPv6     *netip.Addr
	DNS          []string
	CapacityMbps *int
	AdminStatus  string
	Location     *Location
}

// coords splits a location into the two nullable columns.
func (in ServerInput) coords() (lat, lon *float64) {
	if in.Location == nil {
		return nil, nil
	}
	return &in.Location.Latitude, &in.Location.Longitude
}

// CreateServer adds a server with the hash of its node token.
func (s *Store) CreateServer(ctx context.Context, in ServerInput, tokenHash []byte) (Server, error) {
	if in.DNS == nil {
		in.DNS = []string{}
	}
	lat, lon := in.coords()
	return scanServer(s.pool.QueryRow(ctx, `INSERT INTO servers (id, country_code, country, city, endpoint, public_key,
		exit_ipv4, exit_ipv6, dns, capacity_mbps, admin_status, node_token_hash, latitude, longitude)
		VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12, $13, $14) RETURNING `+serverCols,
		in.ID, in.CountryCode, in.Country, in.City, in.Endpoint, in.PublicKey, in.ExitIPv4, in.ExitIPv6, in.DNS,
		in.CapacityMbps, in.AdminStatus, tokenHash, lat, lon))
}

// UpdateServer changes a server's editable fields (not its ID).
func (s *Store) UpdateServer(ctx context.Context, in ServerInput) (Server, error) {
	if in.DNS == nil {
		in.DNS = []string{}
	}
	lat, lon := in.coords()
	return scanServer(s.pool.QueryRow(ctx, `UPDATE servers SET country_code = $2, country = $3, city = $4, endpoint = $5,
		public_key = $6, exit_ipv4 = $7, exit_ipv6 = $8, dns = $9, capacity_mbps = $10, admin_status = $11,
		latitude = $12, longitude = $13, updated_at = now()
		WHERE id = $1 RETURNING `+serverCols,
		in.ID, in.CountryCode, in.Country, in.City, in.Endpoint, in.PublicKey, in.ExitIPv4, in.ExitIPv6, in.DNS,
		in.CapacityMbps, in.AdminStatus, lat, lon))
}

// SetServerToken replaces a server's node token hash.
func (s *Store) SetServerToken(ctx context.Context, id string, tokenHash []byte) error {
	return s.exec1(ctx, `UPDATE servers SET node_token_hash = $2, updated_at = now() WHERE id = $1`, id, tokenHash)
}

// DeleteServer removes a server.
func (s *Store) DeleteServer(ctx context.Context, id string) error {
	return s.exec1(ctx, `DELETE FROM servers WHERE id = $1`, id)
}

// Heartbeat is what a node reports (aggregate numbers only).
type Heartbeat struct {
	Version        string
	Peers          int
	ActivePeers    int
	ConnectedPeers int
	RxBytes        int64
	TxBytes        int64
	Load           int
	UptimeS        int64
}

// RecordHeartbeat stores a node's latest report.
func (s *Store) RecordHeartbeat(ctx context.Context, id string, hb Heartbeat) error {
	return s.exec1(ctx, `UPDATE servers SET last_heartbeat_at = now(), node_version = $2, peers = $3, active_peers = $4,
		connected_peers = $5, rx_bytes = $6, tx_bytes = $7, load = $8, uptime_s = $9 WHERE id = $1`,
		id, hb.Version, hb.Peers, hb.ActivePeers, hb.ConnectedPeers, hb.RxBytes, hb.TxBytes, hb.Load, hb.UptimeS)
}

// Favorites returns the IDs of a user's favourite servers.
func (s *Store) Favorites(ctx context.Context, userID string) (map[string]bool, error) {
	rows, err := s.pool.Query(ctx, `SELECT server_id FROM favorites WHERE user_id = $1`, userID)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	out := map[string]bool{}
	for rows.Next() {
		var id string
		if err := rows.Scan(&id); err != nil {
			return nil, err
		}
		out[id] = true
	}
	return out, rows.Err()
}

// SetFavorite adds or removes a favourite server.
func (s *Store) SetFavorite(ctx context.Context, userID, serverID string, on bool) error {
	if !on {
		_, err := s.pool.Exec(ctx, `DELETE FROM favorites WHERE user_id = $1 AND server_id = $2`, userID, serverID)
		return err
	}
	_, err := s.pool.Exec(ctx, `INSERT INTO favorites (user_id, server_id) VALUES ($1, $2) ON CONFLICT DO NOTHING`, userID, serverID)
	if mapErr(err) == ErrConflict {
		return nil
	}
	var pe *pgconn.PgError
	if errors.As(err, &pe) && pe.Code == "23503" {
		return ErrNotFound
	}
	return err
}
