package store

import (
	"context"
	"errors"
	"time"

	"github.com/jackc/pgx/v5/pgconn"
)

// effectiveStatusSQL computes the effective subscription status of the row
// aliased s (none, active, expired, canceled).
const effectiveStatusSQL = `CASE WHEN s.user_id IS NULL THEN 'none'
	WHEN s.status = 'canceled' THEN 'canceled'
	WHEN s.current_period_end IS NOT NULL AND s.current_period_end <= now() THEN 'expired'
	ELSE 'active' END`

// Plan is a subscription plan. A plan with a price and an interval can be
// for sale; plans without a price are only granted (by an administrator or
// a code).
type Plan struct {
	ID         string
	Name       string
	MaxDevices int
	PriceMinor *int   // smallest currency unit (øre), VAT included
	Currency   string // ISO 4217, lower case
	Interval   string // "month", "year" or ""
	ForSale    bool
	Sort       int
}

const planCols = `p.id, p.name, p.max_devices, p.price_minor, p.currency, coalesce(p.billing_interval, ''), p.for_sale, p.sort`

func planDest(p *Plan) []any {
	return []any{&p.ID, &p.Name, &p.MaxDevices, &p.PriceMinor, &p.Currency, &p.Interval, &p.ForSale, &p.Sort}
}

// Subscription is a user's subscription with its plan.
type Subscription struct {
	UserID           string
	Plan             Plan
	Status           string // effective: active, expired, canceled
	CurrentPeriodEnd *time.Time
	Source           string // manual, trial, code or stripe
	Note             string
	UpdatedAt        time.Time
	// Stripe, for source = stripe.
	StripeSubscriptionID string
	StripeStatus         string
	CancelAtPeriodEnd    bool
	RenewsAt             *time.Time
}

// Active reports whether the subscription currently grants access.
func (s *Subscription) Active() bool { return s != nil && s.Status == "active" }

// AutoRenews reports whether a payment provider renews it: an active
// Stripe subscription that is not set to stop at the end of its period.
func (s *Subscription) AutoRenews() bool {
	return s.Active() && s.Source == "stripe" && !s.CancelAtPeriodEnd
}

const subCols = `s.user_id, ` + planCols + `, ` + effectiveStatusSQL + `,
	s.current_period_end, s.source, s.note, s.updated_at,
	coalesce(s.stripe_subscription_id, ''), coalesce(s.stripe_status, ''), s.cancel_at_period_end, s.renews_at`

func subDest(x *Subscription) []any {
	d := []any{&x.UserID}
	d = append(d, planDest(&x.Plan)...)
	return append(d, &x.Status, &x.CurrentPeriodEnd, &x.Source, &x.Note, &x.UpdatedAt,
		&x.StripeSubscriptionID, &x.StripeStatus, &x.CancelAtPeriodEnd, &x.RenewsAt)
}

// SubscriptionFor returns the user's subscription, or nil if there is none.
func (s *Store) SubscriptionFor(ctx context.Context, userID string) (*Subscription, error) {
	var x Subscription
	err := s.pool.QueryRow(ctx, `SELECT `+subCols+`
		FROM subscriptions s JOIN plans p ON p.id = s.plan_id WHERE s.user_id = $1`, userID).Scan(subDest(&x)...)
	if err != nil {
		if err = mapErr(err); err == ErrNotFound {
			return nil, nil
		}
		return nil, err
	}
	return &x, nil
}

// SetSubscription creates or replaces a user's subscription. end nil means
// no end date. Stripe fields are kept, so a Stripe subscription that is
// still running can update the row again later.
func (s *Store) SetSubscription(ctx context.Context, userID, planID, status string, end *time.Time, source, note string) error {
	_, err := s.pool.Exec(ctx, `INSERT INTO subscriptions (user_id, plan_id, status, current_period_end, source, note)
		VALUES ($1, $2, $3, $4, $5, $6)
		ON CONFLICT (user_id) DO UPDATE SET plan_id = $2, status = $3, current_period_end = $4,
			source = $5, note = $6, updated_at = now()`, userID, planID, status, end, source, note)
	return mapErr(err)
}

// StripeState is what Stripe says about one subscription.
type StripeState struct {
	SubscriptionID    string
	PlanID            string
	Status            string // Stripe's status (active, past_due, canceled, ...)
	Active            bool   // whether it grants access
	AccessEnd         time.Time
	RenewsAt          time.Time
	CancelAtPeriodEnd bool
}

// ApplyStripeSubscription stores a Stripe subscription as the user's
// subscription. A subscription that no longer grants access only changes
// the row if the row belongs to it (or to no other Stripe subscription), so
// an old canceled subscription cannot end a newer one. It reports whether
// the row changed.
func (s *Store) ApplyStripeSubscription(ctx context.Context, userID string, st StripeState) (bool, error) {
	status := "canceled"
	if st.Active {
		status = "active"
	}
	var renews *time.Time
	if !st.RenewsAt.IsZero() {
		renews = &st.RenewsAt
	}
	end := st.AccessEnd
	q := `INSERT INTO subscriptions AS s (user_id, plan_id, status, current_period_end, source, note,
			stripe_subscription_id, stripe_status, cancel_at_period_end, renews_at)
		VALUES ($1, $2, $3, $4, 'stripe', '', $5, $6, $7, $8)
		ON CONFLICT (user_id) DO UPDATE SET plan_id = $2, status = $3, current_period_end = $4,
			source = 'stripe', note = '', stripe_subscription_id = $5, stripe_status = $6,
			cancel_at_period_end = $7, renews_at = $8, updated_at = now()`
	if !st.Active {
		// Ending: only the row of this subscription.
		q += ` WHERE s.stripe_subscription_id = $5 OR (s.stripe_subscription_id IS NULL AND s.source = 'stripe')`
	} else {
		// Starting or renewing: not over another, still active Stripe
		// subscription (a second purchase is refunded by hand).
		q += ` WHERE s.stripe_subscription_id IS NULL OR s.stripe_subscription_id = $5
			OR s.status <> 'active' OR s.current_period_end <= now()`
	}
	ct, err := s.pool.Exec(ctx, q, userID, st.PlanID, status, end, st.SubscriptionID, st.Status, st.CancelAtPeriodEnd, renews)
	if err != nil {
		return false, mapErr(err)
	}
	return ct.RowsAffected() > 0, nil
}

// ListPlans returns all plans, those for sale first.
func (s *Store) ListPlans(ctx context.Context) ([]Plan, error) {
	return s.queryPlans(ctx, `SELECT `+planCols+` FROM plans p ORDER BY p.for_sale DESC, p.sort, p.id`)
}

// PlansForSale returns the plans customers can buy, in display order.
func (s *Store) PlansForSale(ctx context.Context) ([]Plan, error) {
	return s.queryPlans(ctx, `SELECT `+planCols+` FROM plans p WHERE p.for_sale ORDER BY p.sort, p.id`)
}

func (s *Store) queryPlans(ctx context.Context, q string, args ...any) ([]Plan, error) {
	rows, err := s.pool.Query(ctx, q, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []Plan
	for rows.Next() {
		var p Plan
		if err := rows.Scan(planDest(&p)...); err != nil {
			return nil, err
		}
		out = append(out, p)
	}
	return out, rows.Err()
}

// PlanByID returns one plan.
func (s *Store) PlanByID(ctx context.Context, id string) (Plan, error) {
	var p Plan
	err := s.pool.QueryRow(ctx, `SELECT `+planCols+` FROM plans p WHERE p.id = $1`, id).Scan(planDest(&p)...)
	return p, mapErr(err)
}

// SavePlan creates or updates a plan.
func (s *Store) SavePlan(ctx context.Context, p Plan) error {
	var interval any
	if p.Interval != "" {
		interval = p.Interval
	}
	if p.Currency == "" {
		p.Currency = "dkk"
	}
	_, err := s.pool.Exec(ctx, `INSERT INTO plans (id, name, max_devices, price_minor, currency, billing_interval, for_sale, sort)
		VALUES ($1, $2, $3, $4, $5, $6, $7, $8)
		ON CONFLICT (id) DO UPDATE SET name = $2, max_devices = $3, price_minor = $4, currency = $5,
			billing_interval = $6, for_sale = $7, sort = $8, updated_at = now()`,
		p.ID, p.Name, p.MaxDevices, p.PriceMinor, p.Currency, interval, p.ForSale, p.Sort)
	return mapErr(err)
}

// ErrInUse is returned when deleting something that is still referenced.
var ErrInUse = errors.New("in use")

// DeletePlan deletes a plan no subscription or code uses.
func (s *Store) DeletePlan(ctx context.Context, id string) error {
	ct, err := s.pool.Exec(ctx, `DELETE FROM plans WHERE id = $1`, id)
	var pe *pgconn.PgError
	if errors.As(err, &pe) && pe.Code == "23503" {
		return ErrInUse
	}
	if err != nil {
		return err
	}
	if ct.RowsAffected() == 0 {
		return ErrNotFound
	}
	return nil
}

// SubscriptionRow is a subscription with its user's e-mail.
type SubscriptionRow struct {
	Subscription
	Email string
}

// ListSubscriptions lists subscriptions, newest change first.
func (s *Store) ListSubscriptions(ctx context.Context, limit, offset int) ([]SubscriptionRow, error) {
	rows, err := s.pool.Query(ctx, `SELECT u.email, `+subCols+`
		FROM subscriptions s JOIN plans p ON p.id = s.plan_id JOIN users u ON u.id = s.user_id
		ORDER BY s.updated_at DESC LIMIT $1 OFFSET $2`, limit, offset)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	var out []SubscriptionRow
	for rows.Next() {
		var x SubscriptionRow
		if err := rows.Scan(append([]any{&x.Email}, subDest(&x.Subscription)...)...); err != nil {
			return nil, err
		}
		out = append(out, x)
	}
	return out, rows.Err()
}
