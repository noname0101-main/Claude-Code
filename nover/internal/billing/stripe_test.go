package billing_test

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"testing"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/billing"
	"github.com/noname0101-main/Claude-Code/nover/internal/billing/billingtest"
)

func TestValidKey(t *testing.T) {
	for _, k := range []string{"sk_test_abcdefghijk", "sk_live_abcdefghijk", "rk_live_abcdefghijk"} {
		if !billing.ValidKey(k) {
			t.Errorf("%s refused", k)
		}
	}
	for _, k := range []string{"", "pk_test_abcdefghijk", "sk_test_", "sk_test_abc def ghijk", "whsec_abcdefghijkl"} {
		if billing.ValidKey(k) {
			t.Errorf("%q accepted", k)
		}
	}
}

func TestClientAgainstFake(t *testing.T) {
	f := billingtest.New()
	defer f.Close()
	c := f.Client()
	ctx := context.Background()
	if !c.TestMode() {
		t.Fatal("test key not seen as test mode")
	}
	acct, err := c.Account(ctx)
	if err != nil || acct.Country != "DK" || acct.DefaultCurrency != "dkk" {
		t.Fatalf("account: %+v %v", acct, err)
	}
	cus, err := c.CreateCustomer(ctx, "a@example.com", "user-1")
	if err != nil || f.Customers[cus].Get("metadata[nover_user_id]") != "user-1" {
		t.Fatalf("customer: %q %v", cus, err)
	}
	u, err := c.CreateCheckout(ctx, billing.Checkout{Customer: cus, UserID: "user-1", PlanID: "maaned", PlanName: "NOVER 1 måned",
		AmountMinor: 4900, Currency: "dkk", Interval: "month", SuccessURL: "https://x/ok", CancelURL: "https://x/no", Locale: "da"})
	if err != nil || u == "" {
		t.Fatalf("checkout: %q %v", u, err)
	}
	form := f.Checkouts[0]
	for k, want := range map[string]string{
		"mode": "subscription", "customer": cus, "line_items[0][price_data][unit_amount]": "4900",
		"line_items[0][price_data][currency]": "dkk", "line_items[0][price_data][recurring][interval]": "month",
		"line_items[0][price_data][product_data][name]": "NOVER 1 måned", "subscription_data[metadata][nover_plan_id]": "maaned",
		"subscription_data[metadata][nover_user_id]": "user-1", "locale": "da",
	} {
		if got := form.Get(k); got != want {
			t.Errorf("checkout %s = %q, want %q", k, got, want)
		}
	}
	if _, err := c.CreateCheckout(ctx, billing.Checkout{Interval: "week"}); err == nil {
		t.Fatal("weekly interval accepted")
	}
	if _, err := c.PortalSession(ctx, cus, "https://x/konto", "bpc_1"); err != nil || f.Portals[0].Get("configuration") != "bpc_1" {
		t.Fatalf("portal: %v", err)
	}

	now := time.Now().UTC().Truncate(time.Second)
	f.AddSubscription("sub_1", cus, "active", now, now.Add(30*24*time.Hour), map[string]string{"nover_plan_id": "maaned", "nover_user_id": "user-1"})
	s, err := c.GetSubscription(ctx, "sub_1")
	if err != nil || s.Status != "active" || s.Customer != cus || s.PlanID != "maaned" || !s.CurrentPeriodEnd.Equal(now.Add(30*24*time.Hour)) {
		t.Fatalf("subscription: %+v %v", s, err)
	}
	if _, err := c.GetSubscription(ctx, "sub_missing"); !billing.IsNotFound(err) {
		t.Fatalf("missing subscription: %v", err)
	}
	if _, err := c.GetSubscription(ctx, "../v1/account"); err == nil {
		t.Fatal("path in subscription id accepted")
	}
	if err := c.CancelSubscription(ctx, "sub_1"); err != nil || f.Subscriptions["sub_1"]["status"] != "canceled" {
		t.Fatalf("cancel: %v", err)
	}
	if err := c.CancelSubscription(ctx, "sub_gone"); err != nil {
		t.Fatalf("cancel missing: %v", err)
	}

	f.AddInvoice("in_1", cus, "sub_1", 4900, now)
	inv, err := c.GetInvoice(ctx, "in_1")
	if err != nil || inv.AmountPaid != 4900 || inv.Subscription != "sub_1" || !inv.PaidAt.Equal(now) {
		t.Fatalf("invoice: %+v %v", inv, err)
	}

	setup, err := c.SetUp(ctx, "https://api.example.com/v1/stripe/webhook", "https://api.example.com/konto/", "https://example.com/privatliv", "")
	if err != nil || setup.WebhookSecret != "whsec_fakesecret" || setup.PortalConfig == "" {
		t.Fatalf("setup: %+v %v", setup, err)
	}
	wh := f.Webhooks[0]
	if wh.Get("api_version") != billing.APIVersion || wh.Get("enabled_events[0]") != "checkout.session.completed" ||
		wh.Get("enabled_events[4]") != "invoice.paid" {
		t.Fatalf("webhook form: %v", wh)
	}
	if pc := f.PortalConfigs[0]; pc.Get("features[subscription_cancel][mode]") != "at_period_end" ||
		pc.Get("business_profile[terms_of_service_url]") != "" {
		t.Fatalf("portal config form: %v", pc)
	}

	f.FailNext = http.StatusInternalServerError
	_, err = c.Account(ctx)
	var se *billing.Error
	if !errors.As(err, &se) || se.Status != 500 {
		t.Fatalf("error answer: %v", err)
	}
}

// Newer API versions keep the period on the items and the subscription of
// an invoice under parent; both are read.
func TestNewerShapes(t *testing.T) {
	f := billingtest.New()
	defer f.Close()
	c := f.Client()
	f.AddSubscription("sub_2", "cus_1", "active", time.Unix(0, 0), time.Unix(0, 0), nil)
	f.SetSubscriptionField("sub_2", "current_period_start", nil)
	f.SetSubscriptionField("sub_2", "current_period_end", nil)
	f.SetSubscriptionField("sub_2", "customer", map[string]any{"id": "cus_1", "object": "customer"})
	f.SetSubscriptionField("sub_2", "items", map[string]any{"data": []any{map[string]any{
		"current_period_start": 1_800_000_000, "current_period_end": 1_802_592_000}}})
	s, err := c.GetSubscription(context.Background(), "sub_2")
	if err != nil || s.CurrentPeriodEnd.Unix() != 1_802_592_000 || s.Customer != "cus_1" {
		t.Fatalf("item period: %+v %v", s, err)
	}
	f.AddInvoice("in_2", "cus_1", "", 100, time.Unix(1_800_000_000, 0))
	f.Invoices["in_2"]["subscription"] = nil
	f.Invoices["in_2"]["parent"] = map[string]any{"subscription_details": map[string]any{"subscription": "sub_2"}}
	inv, err := c.GetInvoice(context.Background(), "in_2")
	if err != nil || inv.Subscription != "sub_2" {
		t.Fatalf("invoice parent: %+v %v", inv, err)
	}
}

func TestAccess(t *testing.T) {
	now := time.Unix(1_800_000_000, 0)
	day := 24 * time.Hour
	for _, c := range []struct {
		status     string
		start, end time.Time
		want       bool
	}{
		{"active", now.Add(-day), now.Add(29 * day), true},
		{"trialing", now.Add(-day), now.Add(day), true},
		{"active", now.Add(-33 * day), now.Add(-2 * day), true}, // within the grace
		{"active", now.Add(-40 * day), now.Add(-10 * day), false},
		{"past_due", now.Add(-day), now.Add(29 * day), true},
		{"past_due", now.Add(-5 * day), now.Add(25 * day), false},
		{"canceled", now.Add(-day), now.Add(29 * day), false},
		{"unpaid", now.Add(-day), now.Add(29 * day), false},
		{"incomplete", now, now.Add(30 * day), false},
	} {
		got, _ := billing.Access(billing.Subscription{Status: c.status, CurrentPeriodStart: c.start, CurrentPeriodEnd: c.end}, now)
		if got != c.want {
			t.Errorf("%s %v..%v: %v, want %v", c.status, c.start, c.end, got, c.want)
		}
	}
}

func TestVerifyWebhook(t *testing.T) {
	now := time.Unix(1_800_000_000, 0)
	body, sig := billingtest.Event("evt_1", "invoice.paid", map[string]any{"id": "in_1", "customer": "cus_1"}, "whsec_x", now)
	e, err := billing.VerifyWebhook(body, sig, "whsec_x", now.Add(time.Minute))
	if err != nil || e.ID != "evt_1" || e.Type != "invoice.paid" || e.ObjectID() != "in_1" || e.ObjectField("customer") != "cus_1" {
		t.Fatalf("valid event: %+v %v", e, err)
	}
	if _, err := billing.VerifyWebhook(body, sig, "whsec_other", now); !errors.Is(err, billing.ErrBadSignature) {
		t.Fatalf("wrong secret: %v", err)
	}
	if _, err := billing.VerifyWebhook(append(body, ' '), sig, "whsec_x", now); !errors.Is(err, billing.ErrBadSignature) {
		t.Fatalf("changed body: %v", err)
	}
	if _, err := billing.VerifyWebhook(body, sig, "whsec_x", now.Add(10*time.Minute)); !errors.Is(err, billing.ErrTooOld) {
		t.Fatalf("old event: %v", err)
	}
	if _, err := billing.VerifyWebhook(body, "", "whsec_x", now); !errors.Is(err, billing.ErrBadSignature) {
		t.Fatalf("no header: %v", err)
	}
	// Several v1 signatures (during secret rotation): one match is enough.
	if _, err := billing.VerifyWebhook(body, sig+",v1=00ff", "whsec_x", now); err != nil {
		t.Fatalf("extra signature: %v", err)
	}
	var probe map[string]any
	if json.Unmarshal(body, &probe) != nil {
		t.Fatal("event body not JSON")
	}
}
