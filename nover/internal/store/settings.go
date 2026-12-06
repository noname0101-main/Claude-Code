package store

import (
	"context"
	"strconv"
	"time"
)

// Settings are the values an administrator changes in the dashboard.
type Settings struct {
	// FreeAccess overrides NOVER_FREE_ACCESS when set.
	FreeAccess *bool
	// SalesOpen lets customers buy subscriptions in the customer panel.
	SalesOpen bool
	// The seller, shown in the terms and on receipts. Danish law requires
	// name, address and e-mail (and the CVR number, if there is one)
	// before a customer can buy.
	SellerName, SellerAddress, SellerCVR, SellerEmail string
	UpdatedAt                                         time.Time
}

// SellerComplete reports whether the seller details a sale needs are set.
func (s Settings) SellerComplete() bool {
	return s.SellerName != "" && s.SellerAddress != "" && s.SellerEmail != ""
}

// FreeAccessOr returns FreeAccess, or def when it is not set.
func (s Settings) FreeAccessOr(def bool) bool {
	if s.FreeAccess != nil {
		return *s.FreeAccess
	}
	return def
}

// Settings reads all settings.
func (s *Store) Settings(ctx context.Context) (Settings, error) {
	rows, err := s.pool.Query(ctx, `SELECT key, value, updated_at FROM settings`)
	if err != nil {
		return Settings{}, err
	}
	defer rows.Close()
	var out Settings
	for rows.Next() {
		var k, v string
		var at time.Time
		if err := rows.Scan(&k, &v, &at); err != nil {
			return Settings{}, err
		}
		if at.After(out.UpdatedAt) {
			out.UpdatedAt = at
		}
		switch k {
		case "free_access":
			if b, err := strconv.ParseBool(v); err == nil {
				out.FreeAccess = &b
			}
		case "sales_open":
			out.SalesOpen = v == "true"
		case "seller_name":
			out.SellerName = v
		case "seller_address":
			out.SellerAddress = v
		case "seller_cvr":
			out.SellerCVR = v
		case "seller_email":
			out.SellerEmail = v
		}
	}
	return out, rows.Err()
}

// SetSetting stores one setting; an empty value with clear deletes it
// (back to the default).
func (s *Store) SetSetting(ctx context.Context, key, value string, clear bool) error {
	if clear {
		_, err := s.pool.Exec(ctx, `DELETE FROM settings WHERE key = $1`, key)
		return err
	}
	_, err := s.pool.Exec(ctx, `INSERT INTO settings (key, value) VALUES ($1, $2)
		ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()
		WHERE settings.value IS DISTINCT FROM EXCLUDED.value`, key, value)
	return mapErr(err)
}

// SaveSeller stores the seller details in one transaction.
func (s *Store) SaveSeller(ctx context.Context, name, address, cvr, email string) error {
	tx, err := s.pool.Begin(ctx)
	if err != nil {
		return err
	}
	defer tx.Rollback(ctx)
	for k, v := range map[string]string{"seller_name": name, "seller_address": address, "seller_cvr": cvr, "seller_email": email} {
		if _, err := tx.Exec(ctx, `INSERT INTO settings (key, value) VALUES ($1, $2)
			ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_at = now()
			WHERE settings.value IS DISTINCT FROM EXCLUDED.value`, k, v); err != nil {
			return mapErr(err)
		}
	}
	return tx.Commit(ctx)
}
