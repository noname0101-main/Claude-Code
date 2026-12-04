package store

import (
	"context"
	"time"
)

// Audit records an administrator action.
func (s *Store) Audit(ctx context.Context, actorID, action, target, detail string) error {
	var actor any
	if actorID != "" {
		actor = actorID
	}
	_, err := s.pool.Exec(ctx, `INSERT INTO audit_log (actor_id, action, target, detail) VALUES ($1, $2, $3, $4)`,
		actor, action, target, detail)
	return err
}

// AuditEntry is one audit log record.
type AuditEntry struct {
	At     time.Time
	Actor  string // e-mail, or "" if the actor was deleted / the CLI
	Action string
	Target string
	Detail string
}

// ListAudit returns the newest audit entries.
func (s *Store) ListAudit(ctx context.Context, limit int) ([]AuditEntry, error) {
	rows, err := s.pool.Query(ctx, `SELECT a.at, coalesce(u.email, ''), a.action, a.target, a.detail
		FROM audit_log a LEFT JOIN users u ON u.id = a.actor_id ORDER BY a.id DESC LIMIT $1`, limit)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []AuditEntry
	for rows.Next() {
		var e AuditEntry
		if err := rows.Scan(&e.At, &e.Actor, &e.Action, &e.Target, &e.Detail); err != nil {
			return nil, err
		}
		out = append(out, e)
	}
	return out, rows.Err()
}

// Overview holds headline numbers for the admin dashboard.
type Overview struct {
	Users               int
	UsersLast7d         int
	ActiveSubscriptions int
	Devices             int
	Servers             int
	ServersOnline       int
	ConnectedPeers      int
}

// Overview computes the admin dashboard numbers.
func (s *Store) Overview(ctx context.Context) (Overview, error) {
	var o Overview
	err := s.pool.QueryRow(ctx, `SELECT
		(SELECT count(*) FROM users),
		(SELECT count(*) FROM users WHERE created_at > now() - interval '7 days'),
		(SELECT count(*) FROM subscriptions WHERE status = 'active' AND (current_period_end IS NULL OR current_period_end > now())),
		(SELECT count(*) FROM devices),
		(SELECT count(*) FROM servers WHERE admin_status <> 'disabled'),
		(SELECT count(*) FROM servers WHERE admin_status = 'active' AND last_heartbeat_at > now() - make_interval(secs => $1)),
		(SELECT coalesce(sum(connected_peers), 0) FROM servers WHERE admin_status = 'active' AND last_heartbeat_at > now() - make_interval(secs => $1))`,
		OnlineWindow.Seconds()).Scan(&o.Users, &o.UsersLast7d, &o.ActiveSubscriptions, &o.Devices, &o.Servers, &o.ServersOnline, &o.ConnectedPeers)
	return o, err
}
