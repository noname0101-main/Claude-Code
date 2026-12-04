package store

import (
	"context"
	"time"
)

// effectiveStatusSQL computes the effective subscription status of the row
// aliased s (none, active, expired, canceled).
const effectiveStatusSQL = `CASE WHEN s.user_id IS NULL THEN 'none'
	WHEN s.status = 'canceled' THEN 'canceled'
	WHEN s.current_period_end IS NOT NULL AND s.current_period_end <= now() THEN 'expired'
	ELSE 'active' END`

// Plan is a subscription plan.
type Plan struct {
	ID         string
	Name       string
	MaxDevices int
}

// Subscription is a user's subscription with its plan.
type Subscription struct {
	UserID           string
	Plan             Plan
	Status           string // effective: active, expired, canceled
	CurrentPeriodEnd *time.Time
	Source           string
	Note             string
	UpdatedAt        time.Time
}

// Active reports whether the subscription currently grants access.
func (s *Subscription) Active() bool { return s != nil && s.Status == "active" }

// SubscriptionFor returns the user's subscription, or nil if there is none.
func (s *Store) SubscriptionFor(ctx context.Context, userID string) (*Subscription, error) {
	var x Subscription
	err := s.pool.QueryRow(ctx, `SELECT s.user_id, p.id, p.name, p.max_devices, `+effectiveStatusSQL+`,
		s.current_period_end, s.source, s.note, s.updated_at
		FROM subscriptions s JOIN plans p ON p.id = s.plan_id WHERE s.user_id = $1`, userID).Scan(
		&x.UserID, &x.Plan.ID, &x.Plan.Name, &x.Plan.MaxDevices, &x.Status, &x.CurrentPeriodEnd, &x.Source, &x.Note, &x.UpdatedAt)
	if err != nil {
		if err = mapErr(err); err == ErrNotFound {
			return nil, nil
		}
		return nil, err
	}
	return &x, nil
}

// SetSubscription creates or replaces a user's subscription. end nil means
// no end date.
func (s *Store) SetSubscription(ctx context.Context, userID, planID, status string, end *time.Time, source, note string) error {
	_, err := s.pool.Exec(ctx, `INSERT INTO subscriptions (user_id, plan_id, status, current_period_end, source, note)
		VALUES ($1, $2, $3, $4, $5, $6)
		ON CONFLICT (user_id) DO UPDATE SET plan_id = $2, status = $3, current_period_end = $4,
			source = $5, note = $6, updated_at = now()`, userID, planID, status, end, source, note)
	return mapErr(err)
}

// ListPlans returns all plans.
func (s *Store) ListPlans(ctx context.Context) ([]Plan, error) {
	rows, err := s.pool.Query(ctx, `SELECT id, name, max_devices FROM plans ORDER BY max_devices, id`)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []Plan
	for rows.Next() {
		var p Plan
		if err := rows.Scan(&p.ID, &p.Name, &p.MaxDevices); err != nil {
			return nil, err
		}
		out = append(out, p)
	}
	return out, rows.Err()
}

// SubscriptionRow is a subscription with its user's e-mail.
type SubscriptionRow struct {
	Subscription
	Email string
}

// ListSubscriptions lists subscriptions, newest change first.
func (s *Store) ListSubscriptions(ctx context.Context, limit, offset int) ([]SubscriptionRow, error) {
	rows, err := s.pool.Query(ctx, `SELECT s.user_id, u.email, p.id, p.name, p.max_devices, `+effectiveStatusSQL+`,
		s.current_period_end, s.source, s.note, s.updated_at
		FROM subscriptions s JOIN plans p ON p.id = s.plan_id JOIN users u ON u.id = s.user_id
		ORDER BY s.updated_at DESC LIMIT $1 OFFSET $2`, limit, offset)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []SubscriptionRow
	for rows.Next() {
		var x SubscriptionRow
		if err := rows.Scan(&x.UserID, &x.Email, &x.Plan.ID, &x.Plan.Name, &x.Plan.MaxDevices, &x.Status,
			&x.CurrentPeriodEnd, &x.Source, &x.Note, &x.UpdatedAt); err != nil {
			return nil, err
		}
		out = append(out, x)
	}
	return out, rows.Err()
}
