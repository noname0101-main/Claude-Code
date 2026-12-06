package billing

import (
	"context"
	"errors"

	"github.com/noname0101-main/Claude-Code/nover/internal/store"
)

// ErrUnavailable means an account has a paid subscription that could not
// be canceled, because Stripe is not configured or did not answer.
var ErrUnavailable = errors.New("the paid subscription could not be canceled")

// CancelForUser ends the user's Stripe subscription at once, before the
// account is deleted, so that no one is charged for an account that is
// gone. Without a running Stripe subscription it does nothing. c may be
// nil when payments are not configured.
func CancelForUser(ctx context.Context, st *store.Store, c *Client, userID string) error {
	sub, err := st.SubscriptionFor(ctx, userID)
	if err != nil || sub == nil || sub.StripeSubscriptionID == "" {
		return err
	}
	if sub.StripeStatus == "canceled" || sub.StripeStatus == "incomplete_expired" {
		return nil
	}
	if c == nil {
		return ErrUnavailable
	}
	if err := c.CancelSubscription(ctx, sub.StripeSubscriptionID); err != nil {
		return errors.Join(ErrUnavailable, err)
	}
	return nil
}
