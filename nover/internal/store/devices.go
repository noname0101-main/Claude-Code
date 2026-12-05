package store

import (
	"context"
	"net/netip"
	"strconv"
	"time"

	"github.com/jackc/pgx/v5"
)

// Device is a registered client device.
type Device struct {
	ID        string
	UserID    string
	Name      string
	Platform  string
	PublicKey string
	IPIndex   int64
	CreatedAt time.Time
}

const deviceCols = `id, user_id, name, platform, public_key, ip_index, created_at`

func scanDevice(row pgx.Row) (Device, error) {
	var d Device
	err := row.Scan(&d.ID, &d.UserID, &d.Name, &d.Platform, &d.PublicKey, &d.IPIndex, &d.CreatedAt)
	return d, mapErr(err)
}

// AddressPools are the tunnel address pools devices are numbered in.
type AddressPools struct {
	IPv4 netip.Prefix // e.g. 10.64.0.0/10
	IPv6 netip.Prefix // e.g. fd6e:6f76:6572::/64
}

// DefaultPools is the default tunnel addressing. Index 1 is the node.
var DefaultPools = AddressPools{
	IPv4: netip.MustParsePrefix("10.64.0.0/10"),
	IPv6: netip.MustParsePrefix("fd6e:6f76:6572::/64"),
}

// Addrs returns the tunnel addresses for an address index.
func (p AddressPools) Addrs(index int64) (netip.Addr, netip.Addr) {
	b4 := p.IPv4.Masked().Addr().As4()
	v := uint32(b4[0])<<24 | uint32(b4[1])<<16 | uint32(b4[2])<<8 | uint32(b4[3])
	v += uint32(index)
	ip4 := netip.AddrFrom4([4]byte{byte(v >> 24), byte(v >> 16), byte(v >> 8), byte(v)})
	b6 := p.IPv6.Masked().Addr().As16()
	x := uint64(index)
	for i := 15; i >= 8 && x > 0; i-- {
		sum := uint64(b6[i]) + x&0xff
		b6[i] = byte(sum)
		x = x>>8 + sum>>8
	}
	return ip4, netip.AddrFrom16(b6)
}

// Capacity is the number of usable device indexes in the IPv4 pool.
func (p AddressPools) Capacity() int64 { return int64(1)<<(32-p.IPv4.Bits()) - 2 }

// ListDevices lists a user's devices.
func (s *Store) ListDevices(ctx context.Context, userID string) ([]Device, error) {
	rows, err := s.pool.Query(ctx, `SELECT `+deviceCols+` FROM devices WHERE user_id = $1 ORDER BY created_at`, userID)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, func(r pgx.CollectableRow) (Device, error) { return scanDevice(r) })
}

// CountDevices counts a user's devices.
func (s *Store) CountDevices(ctx context.Context, userID string) (int, error) {
	var n int
	err := s.pool.QueryRow(ctx, `SELECT count(*) FROM devices WHERE user_id = $1`, userID).Scan(&n)
	return n, err
}

// CreateDevice registers a device unless the user already has maxDevices.
// The check and the insert are atomic (the user row is locked).
func (s *Store) CreateDevice(ctx context.Context, userID, name, platform, publicKey string, maxDevices int) (Device, error) {
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return Device{}, err
	}
	defer tx.Rollback(ctx)
	var n int
	if err := tx.QueryRow(ctx, `SELECT 1 FROM users WHERE id = $1 FOR UPDATE`, userID).Scan(&n); err != nil {
		return Device{}, mapErr(err)
	}
	if err := tx.QueryRow(ctx, `SELECT count(*) FROM devices WHERE user_id = $1`, userID).Scan(&n); err != nil {
		return Device{}, err
	}
	if n >= maxDevices {
		return Device{}, ErrDeviceLimit
	}
	d, err := scanDevice(tx.QueryRow(ctx, `INSERT INTO devices (user_id, name, platform, public_key)
		VALUES ($1, $2, $3, $4) RETURNING `+deviceCols, userID, name, platform, publicKey))
	if err != nil {
		return Device{}, err
	}
	return d, tx.Commit(ctx)
}

// DeviceForUser returns one of a user's devices.
func (s *Store) DeviceForUser(ctx context.Context, userID, id string) (Device, error) {
	return scanDevice(s.pool.QueryRow(ctx, `SELECT `+deviceCols+` FROM devices WHERE id = $1 AND user_id = $2`, id, userID))
}

// RenameDevice renames one of a user's devices.
func (s *Store) RenameDevice(ctx context.Context, userID, id, name string) (Device, error) {
	return scanDevice(s.pool.QueryRow(ctx, `UPDATE devices SET name = $3, updated_at = now()
		WHERE id = $1 AND user_id = $2 RETURNING `+deviceCols, id, userID, name))
}

// SetDeviceKey replaces a device's public key.
func (s *Store) SetDeviceKey(ctx context.Context, userID, id, publicKey string) (Device, error) {
	return scanDevice(s.pool.QueryRow(ctx, `UPDATE devices SET public_key = $3, updated_at = now()
		WHERE id = $1 AND user_id = $2 RETURNING `+deviceCols, id, userID, publicKey))
}

// DeleteDevice deletes one of a user's devices. An empty userID deletes the
// device regardless of owner (administration).
func (s *Store) DeleteDevice(ctx context.Context, userID, id string) error {
	if userID == "" {
		return s.exec1(ctx, `DELETE FROM devices WHERE id = $1`, id)
	}
	return s.exec1(ctx, `DELETE FROM devices WHERE id = $1 AND user_id = $2`, id, userID)
}

// DeviceRow is a device with its owner's e-mail (administration).
type DeviceRow struct {
	Device
	Email string
}

// ListAllDevices lists devices whose owner e-mail or name contains q.
func (s *Store) ListAllDevices(ctx context.Context, q string, limit, offset int) ([]DeviceRow, int, error) {
	pattern := "%" + likeEscape(q) + "%"
	var total int
	if err := s.pool.QueryRow(ctx, `SELECT count(*) FROM devices d JOIN users u ON u.id = d.user_id
		WHERE u.email LIKE $1 OR lower(d.name) LIKE lower($1)`, pattern).Scan(&total); err != nil {
		return nil, 0, err
	}
	rows, err := s.pool.Query(ctx, `SELECT d.id, d.user_id, d.name, d.platform, d.public_key, d.ip_index, d.created_at, u.email
		FROM devices d JOIN users u ON u.id = d.user_id
		WHERE u.email LIKE $1 OR lower(d.name) LIKE lower($1)
		ORDER BY d.created_at DESC LIMIT $2 OFFSET $3`, pattern, limit, offset)
	if err != nil {
		return nil, 0, err
	}
	defer rows.Close()
	var out []DeviceRow
	for rows.Next() {
		var d DeviceRow
		if err := rows.Scan(&d.ID, &d.UserID, &d.Name, &d.Platform, &d.PublicKey, &d.IPIndex, &d.CreatedAt, &d.Email); err != nil {
			return nil, 0, err
		}
		out = append(out, d)
	}
	return out, total, rows.Err()
}

// PeerEntry is a device a node must accept.
type PeerEntry struct {
	PublicKey string
	IPIndex   int64
}

// PeerSet returns the version tag and the devices of every enabled account
// with an active subscription (with freeAccess, of every enabled account)
// and, with requireVerified, a verified e-mail address, read in one
// consistent snapshot.
func (s *Store) PeerSet(ctx context.Context, requireVerified, freeAccess bool) (string, []PeerEntry, error) {
	tx, err := s.pool.BeginTx(ctx, pgx.TxOptions{IsoLevel: pgx.RepeatableRead, AccessMode: pgx.ReadOnly})
	if err != nil {
		return "", nil, err
	}
	defer tx.Rollback(ctx)
	version, err := peerSetVersion(ctx, tx)
	if err != nil {
		return "", nil, err
	}
	rows, err := tx.Query(ctx, `SELECT d.public_key, d.ip_index FROM devices d
		JOIN users u ON u.id = d.user_id AND u.disabled_at IS NULL
			AND (NOT $1::boolean OR u.email_verified_at IS NOT NULL)
		LEFT JOIN subscriptions s ON s.user_id = d.user_id
		WHERE $2::boolean OR (s.status = 'active'
			AND (s.current_period_end IS NULL OR s.current_period_end > now()))
		ORDER BY d.ip_index`, requireVerified, freeAccess)
	if err != nil {
		return "", nil, err
	}
	defer rows.Close()
	var out []PeerEntry
	for rows.Next() {
		var p PeerEntry
		if err := rows.Scan(&p.PublicKey, &p.IPIndex); err != nil {
			return "", nil, err
		}
		out = append(out, p)
	}
	return version, out, rows.Err()
}

// PeerSetVersion returns the current version tag of the peer set. It also
// changes when a subscription runs out (which updates no row).
func (s *Store) PeerSetVersion(ctx context.Context) (string, error) {
	return peerSetVersion(ctx, s.pool)
}

type querier interface {
	QueryRow(ctx context.Context, sql string, args ...any) pgx.Row
}

func peerSetVersion(ctx context.Context, q querier) (string, error) {
	var v, expired int64
	err := q.QueryRow(ctx, `SELECT (SELECT version FROM peerset_state WHERE id = 1),
		(SELECT count(*) FROM subscriptions WHERE status = 'active' AND current_period_end <= now())`).Scan(&v, &expired)
	if err != nil {
		return "", err
	}
	return formatVersion(v, expired), nil
}

func formatVersion(v, expired int64) string {
	return "v" + strconv.FormatInt(v, 10) + "." + strconv.FormatInt(expired, 10)
}
