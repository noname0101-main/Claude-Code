package store

import (
	"context"
	"errors"
	"time"

	"github.com/jackc/pgx/v5"
)

// ---------------------------------------------------------------- Stripe

// StripeCustomer returns the user's Stripe customer ID, or "".
func (s *Store) StripeCustomer(ctx context.Context, userID string) (string, error) {
	var id string
	err := s.pool.QueryRow(ctx, `SELECT customer_id FROM stripe_customers WHERE user_id = $1`, userID).Scan(&id)
	if err = mapErr(err); err == ErrNotFound {
		return "", nil
	}
	return id, err
}

// SetStripeCustomer links a Stripe customer to a user.
func (s *Store) SetStripeCustomer(ctx context.Context, userID, customerID string) error {
	_, err := s.pool.Exec(ctx, `INSERT INTO stripe_customers (user_id, customer_id) VALUES ($1, $2)
		ON CONFLICT (user_id) DO UPDATE SET customer_id = $2`, userID, customerID)
	return mapErr(err)
}

// UserByStripeCustomer returns the ID of the user a Stripe customer
// belongs to.
func (s *Store) UserByStripeCustomer(ctx context.Context, customerID string) (string, error) {
	var id string
	err := s.pool.QueryRow(ctx, `SELECT user_id FROM stripe_customers WHERE customer_id = $1`, customerID).Scan(&id)
	return id, mapErr(err)
}

// StripeEventSeen reports whether a webhook event was already handled.
func (s *Store) StripeEventSeen(ctx context.Context, id string) (bool, error) {
	var one int
	err := s.pool.QueryRow(ctx, `SELECT 1 FROM stripe_events WHERE id = $1`, id).Scan(&one)
	if err = mapErr(err); err == ErrNotFound {
		return false, nil
	}
	return err == nil, err
}

// MarkStripeEvent records a handled webhook event.
func (s *Store) MarkStripeEvent(ctx context.Context, id, typ string) error {
	_, err := s.pool.Exec(ctx, `INSERT INTO stripe_events (id, type) VALUES ($1, $2) ON CONFLICT DO NOTHING`, id, typ)
	return err
}

// ---------------------------------------------------------------- payments

// Payment is a paid invoice.
type Payment struct {
	ID              int64
	UserID          string // "" when the account was deleted
	Email           string
	StripeInvoiceID string
	PlanID          string
	PlanName        string
	AmountMinor     int64
	Currency        string
	PaidAt          time.Time
}

// AddPayment records a paid invoice once; it reports whether it was new.
func (s *Store) AddPayment(ctx context.Context, p Payment) (bool, error) {
	var user, plan any
	if p.UserID != "" {
		user = p.UserID
	}
	if p.PlanID != "" {
		plan = p.PlanID
	}
	ct, err := s.pool.Exec(ctx, `INSERT INTO payments (user_id, stripe_invoice_id, plan_id, amount_minor, currency, paid_at)
		VALUES ($1, $2, $3, $4, $5, $6) ON CONFLICT (stripe_invoice_id) DO NOTHING`,
		user, p.StripeInvoiceID, plan, p.AmountMinor, p.Currency, p.PaidAt)
	if err != nil {
		return false, mapErr(err)
	}
	return ct.RowsAffected() > 0, nil
}

const paymentCols = `p.id, coalesce(p.user_id::text, ''), coalesce(u.email, ''), p.stripe_invoice_id,
	coalesce(p.plan_id, ''), coalesce(pl.name, coalesce(p.plan_id, '')), p.amount_minor, p.currency, p.paid_at`

func (s *Store) queryPayments(ctx context.Context, where string, args ...any) ([]Payment, error) {
	rows, err := s.pool.Query(ctx, `SELECT `+paymentCols+` FROM payments p
		LEFT JOIN users u ON u.id = p.user_id LEFT JOIN plans pl ON pl.id = p.plan_id `+where, args...)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, func(r pgx.CollectableRow) (Payment, error) {
		var x Payment
		err := r.Scan(&x.ID, &x.UserID, &x.Email, &x.StripeInvoiceID, &x.PlanID, &x.PlanName, &x.AmountMinor, &x.Currency, &x.PaidAt)
		return x, err
	})
}

// ListPayments lists payments, newest first.
func (s *Store) ListPayments(ctx context.Context, limit, offset int) ([]Payment, error) {
	return s.queryPayments(ctx, `ORDER BY p.paid_at DESC, p.id DESC LIMIT $1 OFFSET $2`, limit, offset)
}

// PaymentsForUser lists one user's payments, newest first.
func (s *Store) PaymentsForUser(ctx context.Context, userID string) ([]Payment, error) {
	return s.queryPayments(ctx, `WHERE p.user_id = $1 ORDER BY p.paid_at DESC, p.id DESC LIMIT 500`, userID)
}

// Sales holds the numbers for the dashboard's sales overview. Amounts are
// in the smallest unit of Currency; payments in other currencies are left
// out of the sums.
type Sales struct {
	Currency       string
	ThisMonth      int64
	Last30Days     int64
	AllTime        int64
	Payments       int
	PayingActive   int   // active Stripe subscriptions
	CodeActive     int   // active subscriptions from codes
	MonthlyRevenue int64 // active Stripe subscriptions as a monthly amount
}

// SalesOverview computes the sales numbers for one currency.
func (s *Store) SalesOverview(ctx context.Context, currency string) (Sales, error) {
	x := Sales{Currency: currency}
	err := s.pool.QueryRow(ctx, `SELECT
		coalesce(sum(amount_minor) FILTER (WHERE paid_at >= date_trunc('month', now())), 0),
		coalesce(sum(amount_minor) FILTER (WHERE paid_at > now() - interval '30 days'), 0),
		coalesce(sum(amount_minor), 0),
		count(*)
		FROM payments WHERE currency = $1`, currency).Scan(&x.ThisMonth, &x.Last30Days, &x.AllTime, &x.Payments)
	if err != nil {
		return x, err
	}
	err = s.pool.QueryRow(ctx, `SELECT
		count(*) FILTER (WHERE s.source = 'stripe'),
		count(*) FILTER (WHERE s.source = 'code'),
		coalesce(sum(CASE WHEN p.billing_interval = 'year' THEN p.price_minor / 12.0 ELSE p.price_minor END)
			FILTER (WHERE s.source = 'stripe' AND NOT s.cancel_at_period_end AND p.currency = $1), 0)::bigint
		FROM subscriptions s JOIN plans p ON p.id = s.plan_id
		WHERE s.status = 'active' AND (s.current_period_end IS NULL OR s.current_period_end > now())`, currency).
		Scan(&x.PayingActive, &x.CodeActive, &x.MonthlyRevenue)
	return x, err
}

// ---------------------------------------------------------------- codes

// Errors from RedeemCode.
var (
	ErrCodeInvalid   = errors.New("code invalid, used or expired")
	ErrCodeAutoRenew = errors.New("an active Stripe subscription renews automatically")
	ErrCodeUnlimited = errors.New("the subscription has no end date")
)

// NewCode is one code of a new batch: its hash and its last characters.
type NewCode struct {
	Hash []byte
	Hint string
}

// CreateCodeBatch stores a batch of codes for days on a plan.
func (s *Store) CreateCodeBatch(ctx context.Context, planID string, days int, note string, expires *time.Time, createdBy string, codes []NewCode) (string, error) {
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return "", err
	}
	defer tx.Rollback(ctx)
	var by any
	if createdBy != "" {
		by = createdBy
	}
	var id string
	if err := tx.QueryRow(ctx, `INSERT INTO code_batches (plan_id, days, note, expires_at, created_by)
		VALUES ($1, $2, $3, $4, $5) RETURNING id`, planID, days, note, expires, by).Scan(&id); err != nil {
		return "", mapErr(err)
	}
	for _, c := range codes {
		if _, err := tx.Exec(ctx, `INSERT INTO codes (batch_id, code_hash, hint) VALUES ($1, $2, $3)`, id, c.Hash, c.Hint); err != nil {
			return "", mapErr(err)
		}
	}
	return id, tx.Commit(ctx)
}

// CodeBatch is a batch of codes with counts.
type CodeBatch struct {
	ID        string
	PlanID    string
	PlanName  string
	Days      int
	Note      string
	ExpiresAt *time.Time
	CreatedBy string // e-mail
	CreatedAt time.Time
	Total     int
	Redeemed  int
	Disabled  int
}

// Open is the number of codes that can still be redeemed (ignoring the
// batch's expiry).
func (b CodeBatch) Open() int { return b.Total - b.Redeemed - b.Disabled }

const batchCols = `b.id, b.plan_id, p.name, b.days, b.note, b.expires_at, coalesce(u.email, ''), b.created_at,
	count(c.id), count(c.redeemed_at), count(c.disabled_at) FILTER (WHERE c.redeemed_at IS NULL)`

func scanBatch(r pgx.Row) (CodeBatch, error) {
	var b CodeBatch
	err := r.Scan(&b.ID, &b.PlanID, &b.PlanName, &b.Days, &b.Note, &b.ExpiresAt, &b.CreatedBy, &b.CreatedAt,
		&b.Total, &b.Redeemed, &b.Disabled)
	return b, mapErr(err)
}

// ListCodeBatches lists batches, newest first.
func (s *Store) ListCodeBatches(ctx context.Context, limit int) ([]CodeBatch, error) {
	rows, err := s.pool.Query(ctx, `SELECT `+batchCols+` FROM code_batches b
		JOIN plans p ON p.id = b.plan_id LEFT JOIN users u ON u.id = b.created_by
		LEFT JOIN codes c ON c.batch_id = b.id
		GROUP BY b.id, p.name, u.email ORDER BY b.created_at DESC LIMIT $1`, limit)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, func(r pgx.CollectableRow) (CodeBatch, error) { return scanBatch(r) })
}

// CodeBatchByID returns one batch.
func (s *Store) CodeBatchByID(ctx context.Context, id string) (CodeBatch, error) {
	return scanBatch(s.pool.QueryRow(ctx, `SELECT `+batchCols+` FROM code_batches b
		JOIN plans p ON p.id = b.plan_id LEFT JOIN users u ON u.id = b.created_by
		LEFT JOIN codes c ON c.batch_id = b.id
		WHERE b.id = $1 GROUP BY b.id, p.name, u.email`, id))
}

// CodeRow is one code of a batch (never the code itself).
type CodeRow struct {
	ID         string
	Hint       string
	RedeemedBy string // e-mail, "" if not redeemed or the account is gone
	RedeemedAt *time.Time
	DisabledAt *time.Time
}

// BatchCodes lists the codes of a batch.
func (s *Store) BatchCodes(ctx context.Context, batchID string) ([]CodeRow, error) {
	rows, err := s.pool.Query(ctx, `SELECT c.id, c.hint, coalesce(u.email, ''), c.redeemed_at, c.disabled_at
		FROM codes c LEFT JOIN users u ON u.id = c.redeemed_by WHERE c.batch_id = $1
		ORDER BY c.redeemed_at NULLS LAST, c.hint`, batchID)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, func(r pgx.CollectableRow) (CodeRow, error) {
		var c CodeRow
		err := r.Scan(&c.ID, &c.Hint, &c.RedeemedBy, &c.RedeemedAt, &c.DisabledAt)
		return c, err
	})
}

// DisableCodes disables the codes of a batch that are not redeemed yet:
// one code (codeID) or all of them (codeID "").
func (s *Store) DisableCodes(ctx context.Context, batchID, codeID string) (int, error) {
	q := `UPDATE codes SET disabled_at = now() WHERE batch_id = $1 AND redeemed_at IS NULL AND disabled_at IS NULL`
	args := []any{batchID}
	if codeID != "" {
		q += ` AND id = $2`
		args = append(args, codeID)
	}
	ct, err := s.pool.Exec(ctx, q, args...)
	if err != nil {
		return 0, mapErr(err)
	}
	return int(ct.RowsAffected()), nil
}

// Redemption is the result of a redeemed code.
type Redemption struct {
	PlanName string
	Days     int
	End      time.Time
}

// RedeemCode adds the code's days to the user's subscription: from its end
// while it is active, otherwise from now. Codes cannot be added to a Stripe
// subscription that is still running or to one without an end date.
func (s *Store) RedeemCode(ctx context.Context, userID string, codeHash []byte) (Redemption, error) {
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return Redemption{}, err
	}
	defer tx.Rollback(ctx)
	var codeID, planID, planName string
	var days int
	err = tx.QueryRow(ctx, `SELECT c.id, b.plan_id, p.name, b.days FROM codes c
		JOIN code_batches b ON b.id = c.batch_id JOIN plans p ON p.id = b.plan_id
		WHERE c.code_hash = $1 AND c.redeemed_at IS NULL AND c.disabled_at IS NULL
		  AND (b.expires_at IS NULL OR b.expires_at > now())
		FOR UPDATE OF c`, codeHash).Scan(&codeID, &planID, &planName, &days)
	if err != nil {
		if mapErr(err) == ErrNotFound {
			return Redemption{}, ErrCodeInvalid
		}
		return Redemption{}, err
	}
	var source, status string
	var end *time.Time
	err = tx.QueryRow(ctx, `SELECT s.source, `+effectiveStatusSQL+`, s.current_period_end
		FROM subscriptions s WHERE s.user_id = $1 FOR UPDATE`, userID).Scan(&source, &status, &end)
	if err != nil && mapErr(err) != ErrNotFound {
		return Redemption{}, err
	}
	base := time.Now()
	if status == "active" {
		switch {
		case source == "stripe":
			return Redemption{}, ErrCodeAutoRenew
		case end == nil:
			return Redemption{}, ErrCodeUnlimited
		case end.After(base):
			base = *end
		}
	}
	newEnd := base.Add(time.Duration(days) * 24 * time.Hour).UTC().Truncate(time.Second)
	if _, err := tx.Exec(ctx, `INSERT INTO subscriptions (user_id, plan_id, status, current_period_end, source, note)
		VALUES ($1, $2, 'active', $3, 'code', '')
		ON CONFLICT (user_id) DO UPDATE SET plan_id = $2, status = 'active', current_period_end = $3,
			source = 'code', note = '', stripe_subscription_id = NULL, stripe_status = NULL,
			cancel_at_period_end = false, renews_at = NULL, updated_at = now()`, userID, planID, newEnd); err != nil {
		return Redemption{}, mapErr(err)
	}
	if _, err := tx.Exec(ctx, `UPDATE codes SET redeemed_by = $2, redeemed_at = now() WHERE id = $1`, codeID, userID); err != nil {
		return Redemption{}, err
	}
	return Redemption{PlanName: planName, Days: days, End: newEnd}, tx.Commit(ctx)
}

// RedeemedCode is a code a user redeemed.
type RedeemedCode struct {
	Hint       string
	PlanName   string
	Days       int
	RedeemedAt time.Time
}

// CodesRedeemedBy lists the codes a user redeemed, newest first.
func (s *Store) CodesRedeemedBy(ctx context.Context, userID string) ([]RedeemedCode, error) {
	rows, err := s.pool.Query(ctx, `SELECT c.hint, p.name, b.days, c.redeemed_at FROM codes c
		JOIN code_batches b ON b.id = c.batch_id JOIN plans p ON p.id = b.plan_id
		WHERE c.redeemed_by = $1 ORDER BY c.redeemed_at DESC LIMIT 500`, userID)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, func(r pgx.CollectableRow) (RedeemedCode, error) {
		var c RedeemedCode
		err := r.Scan(&c.Hint, &c.PlanName, &c.Days, &c.RedeemedAt)
		return c, err
	})
}

// ---------------------------------------------------------------- TOTP

// TOTP returns the user's two-step secret (nil if none) and the last time
// step a code was accepted for.
func (s *Store) TOTP(ctx context.Context, userID string) ([]byte, int64, error) {
	var secret []byte
	var last *int64
	err := s.pool.QueryRow(ctx, `SELECT totp_secret, totp_last_step FROM users WHERE id = $1`, userID).Scan(&secret, &last)
	if err != nil {
		return nil, 0, mapErr(err)
	}
	if last == nil {
		return secret, -1, nil
	}
	return secret, *last, nil
}

// SetTOTP stores (or with nil removes) the user's two-step secret.
func (s *Store) SetTOTP(ctx context.Context, userID string, secret []byte) error {
	return s.exec1(ctx, `UPDATE users SET totp_secret = $2, totp_last_step = NULL, updated_at = now() WHERE id = $1`, userID, secret)
}

// UseTOTPStep records that a code for step was accepted, unless a code
// for this or a later step was accepted before (replay). It reports
// whether the step was new.
func (s *Store) UseTOTPStep(ctx context.Context, userID string, step int64) (bool, error) {
	ct, err := s.pool.Exec(ctx, `UPDATE users SET totp_last_step = $2
		WHERE id = $1 AND totp_secret IS NOT NULL AND (totp_last_step IS NULL OR totp_last_step < $2)`, userID, step)
	if err != nil {
		return false, err
	}
	return ct.RowsAffected() == 1, nil
}
