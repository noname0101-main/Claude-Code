package store

import (
	"context"
	"crypto/subtle"
	"fmt"
	"time"

	"github.com/jackc/pgx/v5"
)

// User is an account.
type User struct {
	ID              string
	Email           string
	PasswordHash    string
	Role            string
	EmailVerifiedAt *time.Time
	DisabledAt      *time.Time
	CreatedAt       time.Time
	TOTP            bool // two-step sign-in is set up
}

const userCols = `id, email, password_hash, role, email_verified_at, disabled_at, created_at, totp_secret IS NOT NULL`

func scanUser(row pgx.Row) (User, error) {
	var u User
	err := row.Scan(&u.ID, &u.Email, &u.PasswordHash, &u.Role, &u.EmailVerifiedAt, &u.DisabledAt, &u.CreatedAt, &u.TOTP)
	return u, mapErr(err)
}

// CreateUser creates an account. The e-mail must already be normalised.
func (s *Store) CreateUser(ctx context.Context, email, passwordHash, role string) (User, error) {
	return scanUser(s.pool.QueryRow(ctx,
		`INSERT INTO users (email, password_hash, role) VALUES ($1, $2, $3) RETURNING `+userCols,
		email, passwordHash, role))
}

// UserByEmail looks an account up by normalised e-mail.
func (s *Store) UserByEmail(ctx context.Context, email string) (User, error) {
	return scanUser(s.pool.QueryRow(ctx, `SELECT `+userCols+` FROM users WHERE email = $1`, email))
}

// UserByID looks an account up by ID.
func (s *Store) UserByID(ctx context.Context, id string) (User, error) {
	return scanUser(s.pool.QueryRow(ctx, `SELECT `+userCols+` FROM users WHERE id = $1`, id))
}

// SetPassword replaces the password hash.
func (s *Store) SetPassword(ctx context.Context, userID, hash string) error {
	return s.exec1(ctx, `UPDATE users SET password_hash = $2, updated_at = now() WHERE id = $1`, userID, hash)
}

// SetEmailVerified marks the e-mail address as verified.
func (s *Store) SetEmailVerified(ctx context.Context, userID string) error {
	return s.exec1(ctx, `UPDATE users SET email_verified_at = coalesce(email_verified_at, now()), updated_at = now() WHERE id = $1`, userID)
}

// SetDisabled disables or re-enables an account. Disabling also signs it
// out everywhere.
func (s *Store) SetDisabled(ctx context.Context, userID string, disabled bool) error {
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback(ctx)
	ct, err := tx.Exec(ctx, `UPDATE users SET disabled_at = CASE WHEN $2 THEN coalesce(disabled_at, now()) END, updated_at = now() WHERE id = $1`, userID, disabled)
	if err != nil {
		return err
	}
	if ct.RowsAffected() == 0 {
		return ErrNotFound
	}
	if disabled {
		if _, err := tx.Exec(ctx, `DELETE FROM sessions WHERE user_id = $1`, userID); err != nil {
			return err
		}
	}
	return tx.Commit(ctx)
}

// SetRole changes an account's role.
func (s *Store) SetRole(ctx context.Context, userID, role string) error {
	return s.exec1(ctx, `UPDATE users SET role = $2, updated_at = now() WHERE id = $1`, userID, role)
}

// DeleteUser deletes an account and everything that belongs to it.
func (s *Store) DeleteUser(ctx context.Context, userID string) error {
	return s.exec1(ctx, `DELETE FROM users WHERE id = $1`, userID)
}

// UserRow is a user with summary data for administration.
type UserRow struct {
	User
	SubStatus string // effective status
	PlanName  string
	Devices   int
}

// ListUsers lists accounts whose e-mail contains q (case-insensitive).
func (s *Store) ListUsers(ctx context.Context, q string, limit, offset int) ([]UserRow, int, error) {
	pattern := "%" + likeEscape(q) + "%"
	var total int
	if err := s.pool.QueryRow(ctx, `SELECT count(*) FROM users WHERE email LIKE $1`, pattern).Scan(&total); err != nil {
		return nil, 0, err
	}
	rows, err := s.pool.Query(ctx, `
		SELECT u.id, u.email, u.password_hash, u.role, u.email_verified_at, u.disabled_at, u.created_at,
		       u.totp_secret IS NOT NULL, `+effectiveStatusSQL+`, coalesce(p.name, ''),
		       (SELECT count(*) FROM devices d WHERE d.user_id = u.id)
		FROM users u
		LEFT JOIN subscriptions s ON s.user_id = u.id
		LEFT JOIN plans p ON p.id = s.plan_id
		WHERE u.email LIKE $1
		ORDER BY u.created_at DESC LIMIT $2 OFFSET $3`, pattern, limit, offset)
	if err != nil {
		return nil, 0, err
	}
	defer rows.Close()
	var out []UserRow
	for rows.Next() {
		var r UserRow
		if err := rows.Scan(&r.ID, &r.Email, &r.PasswordHash, &r.Role, &r.EmailVerifiedAt, &r.DisabledAt,
			&r.CreatedAt, &r.TOTP, &r.SubStatus, &r.PlanName, &r.Devices); err != nil {
			return nil, 0, err
		}
		r.PasswordHash = ""
		out = append(out, r)
	}
	return out, total, rows.Err()
}

func likeEscape(s string) string {
	r := make([]rune, 0, len(s))
	for _, c := range s {
		if c == '%' || c == '_' || c == '\\' {
			r = append(r, '\\')
		}
		r = append(r, c)
	}
	return string(r)
}

func (s *Store) exec1(ctx context.Context, sql string, args ...any) error {
	ct, err := s.pool.Exec(ctx, sql, args...)
	if err != nil {
		return mapErr(err)
	}
	if ct.RowsAffected() == 0 {
		return ErrNotFound
	}
	return nil
}

// ---------------------------------------------------------------- sessions

// Session is a signed-in client.
type Session struct {
	ID         string
	UserID     string
	Kind       string
	ClientName string
	CreatedAt  time.Time
	LastUsedAt time.Time
	ExpiresAt  time.Time
}

const sessionCols = `id, user_id, kind, client_name, created_at, last_used_at, expires_at`

func scanSession(row pgx.Row) (Session, error) {
	var x Session
	err := row.Scan(&x.ID, &x.UserID, &x.Kind, &x.ClientName, &x.CreatedAt, &x.LastUsedAt, &x.ExpiresAt)
	return x, mapErr(err)
}

// CreateSession stores a new session for the token hash.
func (s *Store) CreateSession(ctx context.Context, userID, kind, clientName string, tokenHash []byte, expires time.Time) (Session, error) {
	return scanSession(s.pool.QueryRow(ctx, `INSERT INTO sessions (user_id, token_hash, kind, client_name, expires_at)
		VALUES ($1, $2, $3, $4, $5) RETURNING `+sessionCols, userID, tokenHash, kind, clientName, expires))
}

// SessionByToken returns a valid session and its (enabled) user. Sessions
// idle for longer than idle are treated as expired.
func (s *Store) SessionByToken(ctx context.Context, tokenHash []byte, kind string, idle time.Duration) (Session, User, error) {
	var x Session
	var u User
	err := s.pool.QueryRow(ctx, `
		SELECT s.id, s.user_id, s.kind, s.client_name, s.created_at, s.last_used_at, s.expires_at,
		       u.id, u.email, u.password_hash, u.role, u.email_verified_at, u.disabled_at, u.created_at,
		       u.totp_secret IS NOT NULL
		FROM sessions s JOIN users u ON u.id = s.user_id
		WHERE s.token_hash = $1 AND s.kind = $2 AND s.expires_at > now()
		  AND s.last_used_at > now() - make_interval(secs => $3) AND u.disabled_at IS NULL`,
		tokenHash, kind, idle.Seconds()).Scan(
		&x.ID, &x.UserID, &x.Kind, &x.ClientName, &x.CreatedAt, &x.LastUsedAt, &x.ExpiresAt,
		&u.ID, &u.Email, &u.PasswordHash, &u.Role, &u.EmailVerifiedAt, &u.DisabledAt, &u.CreatedAt, &u.TOTP)
	if err != nil {
		return Session{}, User{}, mapErr(err)
	}
	if time.Since(x.LastUsedAt) > time.Hour {
		_, _ = s.pool.Exec(ctx, `UPDATE sessions SET last_used_at = now() WHERE id = $1`, x.ID)
	}
	return x, u, nil
}

// ListSessions lists a user's sessions of one kind.
func (s *Store) ListSessions(ctx context.Context, userID, kind string) ([]Session, error) {
	rows, err := s.pool.Query(ctx, `SELECT `+sessionCols+` FROM sessions
		WHERE user_id = $1 AND kind = $2 AND expires_at > now() ORDER BY last_used_at DESC`, userID, kind)
	if err != nil {
		return nil, err
	}
	return pgx.CollectRows(rows, func(r pgx.CollectableRow) (Session, error) { return scanSession(r) })
}

// DeleteSession deletes one of a user's sessions.
func (s *Store) DeleteSession(ctx context.Context, userID, sessionID string) error {
	return s.exec1(ctx, `DELETE FROM sessions WHERE id = $1 AND user_id = $2`, sessionID, userID)
}

// DeleteSessions deletes all of a user's sessions except keepID (may be "").
func (s *Store) DeleteSessions(ctx context.Context, userID, keepID string) error {
	if keepID == "" {
		_, err := s.pool.Exec(ctx, `DELETE FROM sessions WHERE user_id = $1`, userID)
		return err
	}
	_, err := s.pool.Exec(ctx, `DELETE FROM sessions WHERE user_id = $1 AND id <> $2`, userID, keepID)
	return err
}

// DeleteSessionsOfKind deletes all of a user's sessions of one kind
// ("app", "admin" or "web").
func (s *Store) DeleteSessionsOfKind(ctx context.Context, userID, kind string) error {
	_, err := s.pool.Exec(ctx, `DELETE FROM sessions WHERE user_id = $1 AND kind = $2`, userID, kind)
	return err
}

// PruneExpired deletes expired sessions and e-mail codes.
func (s *Store) PruneExpired(ctx context.Context, idle time.Duration) error {
	if idle < time.Hour {
		return fmt.Errorf("store: refusing to prune sessions idle for only %v", idle)
	}
	if _, err := s.pool.Exec(ctx, `DELETE FROM sessions WHERE expires_at <= now() OR last_used_at <= now() - make_interval(secs => $1)`, idle.Seconds()); err != nil {
		return err
	}
	if _, err := s.pool.Exec(ctx, `DELETE FROM stripe_events WHERE received_at <= now() - interval '30 days'`); err != nil {
		return err
	}
	_, err := s.pool.Exec(ctx, `DELETE FROM email_codes WHERE expires_at <= now() - interval '1 day'`)
	return err
}

// ----------------------------------------------------------------- e-mail codes

// MaxCodeAttempts is how many wrong guesses invalidate a code.
const MaxCodeAttempts = 5

// CreateCode stores a new one-time code, invalidating older ones for the
// same purpose.
func (s *Store) CreateCode(ctx context.Context, userID, purpose string, codeHash []byte, ttl time.Duration) error {
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback(ctx)
	if _, err := tx.Exec(ctx, `UPDATE email_codes SET used_at = now() WHERE user_id = $1 AND purpose = $2 AND used_at IS NULL`, userID, purpose); err != nil {
		return err
	}
	if _, err := tx.Exec(ctx, `INSERT INTO email_codes (user_id, purpose, code_hash, expires_at)
		VALUES ($1, $2, $3, now() + make_interval(secs => $4))`, userID, purpose, codeHash, ttl.Seconds()); err != nil {
		return err
	}
	return tx.Commit(ctx)
}

// ConsumeCode checks a code. A correct code is used up; a wrong guess
// counts towards MaxCodeAttempts, after which the code is invalid.
func (s *Store) ConsumeCode(ctx context.Context, userID, purpose string, codeHash []byte) (bool, error) {
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return false, err
	}
	defer tx.Rollback(ctx)
	var id string
	var stored []byte
	var attempts int
	err = tx.QueryRow(ctx, `SELECT id, code_hash, attempts FROM email_codes
		WHERE user_id = $1 AND purpose = $2 AND used_at IS NULL AND expires_at > now()
		ORDER BY created_at DESC LIMIT 1 FOR UPDATE`, userID, purpose).Scan(&id, &stored, &attempts)
	if err != nil {
		if mapErr(err) == ErrNotFound {
			return false, nil
		}
		return false, err
	}
	if subtle.ConstantTimeCompare(stored, codeHash) == 1 {
		if _, err := tx.Exec(ctx, `UPDATE email_codes SET used_at = now() WHERE id = $1`, id); err != nil {
			return false, err
		}
		return true, tx.Commit(ctx)
	}
	attempts++
	if attempts >= MaxCodeAttempts {
		_, err = tx.Exec(ctx, `UPDATE email_codes SET attempts = $2, used_at = now() WHERE id = $1`, id, attempts)
	} else {
		_, err = tx.Exec(ctx, `UPDATE email_codes SET attempts = $2 WHERE id = $1`, id, attempts)
	}
	if err != nil {
		return false, err
	}
	return false, tx.Commit(ctx)
}
