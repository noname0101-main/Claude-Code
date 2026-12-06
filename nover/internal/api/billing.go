package api

import (
	"context"
	"errors"
	"io"
	"net/http"
	"sync"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/billing"
	"github.com/noname0101-main/Claude-Code/nover/internal/store"
)

// ---------------------------------------------------------------- settings

// settingsCache keeps the dashboard settings for a few seconds, so that
// public endpoints do not reach the database on every request.
type settingsCache struct {
	mu  sync.Mutex
	at  time.Time
	val store.Settings
}

const settingsTTL = 5 * time.Second

// settings returns the dashboard settings, at most settingsTTL old.
func (s *Server) settings(ctx context.Context) (store.Settings, error) {
	c := &s.set
	c.mu.Lock()
	defer c.mu.Unlock()
	if !c.at.IsZero() && time.Since(c.at) < settingsTTL {
		return c.val, nil
	}
	v, err := s.st.Settings(ctx)
	if err != nil {
		return store.Settings{}, err
	}
	c.val, c.at = v, time.Now()
	return v, nil
}

// freeAccess reports whether accounts without a subscription get the free
// plan: the dashboard setting, or NOVER_FREE_ACCESS when it has none.
func (s *Server) freeAccess(ctx context.Context) (bool, error) {
	set, err := s.settings(ctx)
	if err != nil {
		return false, err
	}
	return set.FreeAccessOr(s.cfg.FreeAccess), nil
}

// salesState says whether customers can buy, and if not, why.
type salesState struct {
	Open     bool   // customers can buy now
	Reason   string // why not, for the panel ("" when open)
	TestMode bool   // Stripe test keys: no real money moves
}

func (s *Server) sales(set store.Settings) salesState {
	st := salesState{TestMode: s.cfg.Stripe != nil && s.cfg.Stripe.TestMode()}
	switch {
	case s.cfg.Stripe == nil:
		st.Reason = "Kortbetaling er ikke sat op endnu."
	case !set.SellerComplete():
		st.Reason = "Salget er ikke åbnet endnu."
	case !set.SalesOpen:
		st.Reason = "Salget er ikke åbnet endnu."
	default:
		st.Open = true
	}
	return st
}

// ---------------------------------------------------------------- public plans

type publicPlanJSON struct {
	ID          string `json:"id"`
	Name        string `json:"name"`
	PriceMinor  int    `json:"price_minor"`
	Currency    string `json:"currency"`
	Interval    string `json:"interval"`
	MaxDevices  int    `json:"max_devices"`
	MonthlyFrom int    `json:"monthly_minor"` // price per month, rounded down
}

// publicPlans tells the website what can be bought and for how much. Plans
// are listed even when sales are closed (with sales_open false), so the
// site can show prices without offering to sell.
func (s *Server) publicPlans(w http.ResponseWriter, r *http.Request) {
	plans, err := s.st.PlansForSale(r.Context())
	if err != nil {
		s.internal(w, r, err)
		return
	}
	set, err := s.settings(r.Context())
	if err != nil {
		s.internal(w, r, err)
		return
	}
	out := make([]publicPlanJSON, 0, len(plans))
	for _, p := range plans {
		if p.PriceMinor == nil {
			continue
		}
		months := 1
		if p.Interval == "year" {
			months = 12
		}
		out = append(out, publicPlanJSON{ID: p.ID, Name: p.Name, PriceMinor: *p.PriceMinor, Currency: p.Currency,
			Interval: p.Interval, MaxDevices: p.MaxDevices, MonthlyFrom: *p.PriceMinor / months})
	}
	sales := s.sales(set)
	h := w.Header()
	h.Set("Access-Control-Allow-Origin", "*")
	h.Set("Cache-Control", "public, max-age=60")
	writeJSON(w, http.StatusOK, map[string]any{
		"plans":      out,
		"sales_open": sales.Open,
		"test_mode":  sales.TestMode,
		"buy_url":    s.cfg.PublicURL + "/konto/",
	})
}

// ---------------------------------------------------------------- Stripe

// syncStripeSubscription reads a subscription from Stripe and stores what
// it means for access. Stripe is asked every time, so events that arrive
// late or out of order cannot leave an old state behind.
func (s *Server) syncStripeSubscription(ctx context.Context, subID string) error {
	sub, err := s.cfg.Stripe.GetSubscription(ctx, subID)
	if billing.IsNotFound(err) {
		s.log.Warn("stripe: subscription not found", "subscription", subID)
		return nil
	}
	if err != nil {
		return err
	}
	userID, err := s.st.UserByStripeCustomer(ctx, sub.Customer)
	if errors.Is(err, store.ErrNotFound) {
		// The account was deleted (and its subscription canceled then).
		s.log.Warn("stripe: subscription of an unknown customer", "subscription", sub.ID)
		return nil
	}
	if err != nil {
		return err
	}
	if sub.UserID != "" && sub.UserID != userID {
		s.log.Error("stripe: subscription metadata names another user", "subscription", sub.ID)
		return nil
	}
	if sub.PlanID == "" {
		s.log.Warn("stripe: subscription without a NOVER plan, not made by NOVER", "subscription", sub.ID)
		return nil
	}
	active, until := billing.Access(sub, time.Now())
	changed, err := s.st.ApplyStripeSubscription(ctx, userID, store.StripeState{SubscriptionID: sub.ID,
		PlanID: sub.PlanID, Status: sub.Status, Active: active, AccessEnd: until, RenewsAt: sub.CurrentPeriodEnd,
		CancelAtPeriodEnd: sub.CancelAtPeriodEnd})
	if errors.Is(err, store.ErrNotFound) {
		s.log.Error("stripe: subscription for a plan that no longer exists", "subscription", sub.ID, "plan", sub.PlanID)
		return nil
	}
	if err != nil {
		return err
	}
	if !changed && active {
		// A second paid subscription while another is running (two
		// purchases at once). Leave it to an administrator to refund.
		s.log.Warn("stripe: second active subscription for one account", "subscription", sub.ID)
		_ = s.st.Audit(ctx, "", "stripe.duplicate", userID, sub.ID)
	}
	return nil
}

// recordInvoice stores a paid invoice for the dashboard and makes sure the
// subscription it paid for is up to date.
func (s *Server) recordInvoice(ctx context.Context, invoiceID string) error {
	inv, err := s.cfg.Stripe.GetInvoice(ctx, invoiceID)
	if err != nil {
		return err
	}
	if inv.Status != "paid" {
		return nil
	}
	userID, err := s.st.UserByStripeCustomer(ctx, inv.Customer)
	if err != nil && !errors.Is(err, store.ErrNotFound) {
		return err
	}
	planID := ""
	if inv.Subscription != "" {
		if sub, err := s.cfg.Stripe.GetSubscription(ctx, inv.Subscription); err == nil {
			planID = sub.PlanID
		} else if !billing.IsNotFound(err) {
			return err
		}
	}
	if _, err := s.st.AddPayment(ctx, store.Payment{UserID: userID, StripeInvoiceID: inv.ID, PlanID: planID,
		AmountMinor: inv.AmountPaid, Currency: inv.Currency, PaidAt: inv.PaidAt}); err != nil {
		return err
	}
	if inv.Subscription != "" {
		return s.syncStripeSubscription(ctx, inv.Subscription)
	}
	return nil
}

// stripeWebhook receives Stripe's events. Each is checked against the
// signing secret, handled once, and answered with an error only when it
// should be sent again.
func (s *Server) stripeWebhook(w http.ResponseWriter, r *http.Request) {
	if s.cfg.Stripe == nil || s.cfg.StripeWebhookSecret == "" {
		writeError(w, http.StatusNotFound, "not_found", "Payments are not configured.")
		return
	}
	body, err := io.ReadAll(r.Body)
	if err != nil {
		writeError(w, http.StatusRequestEntityTooLarge, "bad_request", "Request body too large.")
		return
	}
	ev, err := billing.VerifyWebhook(body, r.Header.Get("Stripe-Signature"), s.cfg.StripeWebhookSecret, time.Now())
	if err != nil {
		s.log.Warn("stripe: webhook refused", "err", err)
		writeError(w, http.StatusBadRequest, "bad_signature", "Invalid signature.")
		return
	}
	if ev.Livemode == s.cfg.Stripe.TestMode() {
		// An event from the other mode (test vs live): not ours to act on.
		w.WriteHeader(http.StatusNoContent)
		return
	}
	ctx := r.Context()
	if seen, err := s.st.StripeEventSeen(ctx, ev.ID); err != nil {
		s.internal(w, r, err)
		return
	} else if seen {
		w.WriteHeader(http.StatusNoContent)
		return
	}
	switch ev.Type {
	case "checkout.session.completed":
		if sub := ev.ObjectField("subscription"); sub != "" {
			err = s.syncStripeSubscription(ctx, sub)
		}
	case "customer.subscription.created", "customer.subscription.updated", "customer.subscription.deleted":
		err = s.syncStripeSubscription(ctx, ev.ObjectID())
	case "invoice.paid":
		err = s.recordInvoice(ctx, ev.ObjectID())
	}
	if err != nil {
		s.log.Error("stripe: event failed; Stripe sends it again", "event", ev.ID, "type", ev.Type, "err", err)
		writeError(w, http.StatusInternalServerError, "internal", "Event not handled.")
		return
	}
	if err := s.st.MarkStripeEvent(ctx, ev.ID, ev.Type); err != nil {
		s.internal(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}
