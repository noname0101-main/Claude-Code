// Package billing talks to Stripe: it starts Checkout for a subscription,
// opens the customer portal, reads subscriptions and invoices, cancels a
// subscription and verifies webhook signatures. It uses Stripe's REST API
// directly (form-encoded requests, JSON answers), pinned to one API
// version so that the shapes read here do not change under us.
package billing

import (
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"
)

// APIVersion is the Stripe API version every request (and the webhook
// endpoint made by SetUp) uses.
const APIVersion = "2024-06-20"

// Events are the webhook events NOVER handles.
var Events = []string{
	"checkout.session.completed",
	"customer.subscription.created",
	"customer.subscription.updated",
	"customer.subscription.deleted",
	"invoice.paid",
}

// Client is a Stripe API client for one secret key.
type Client struct {
	key  string
	base string
	http *http.Client
}

// New returns a client for a secret (sk_...) or restricted (rk_...) key.
func New(secretKey string) (*Client, error) {
	if !ValidKey(secretKey) {
		return nil, errors.New("not a Stripe secret key (sk_live_..., sk_test_..., rk_live_... or rk_test_...)")
	}
	return &Client{key: secretKey, base: "https://api.stripe.com", http: &http.Client{Timeout: 20 * time.Second}}, nil
}

// ValidKey reports whether s looks like a Stripe secret or restricted key.
func ValidKey(s string) bool {
	for _, p := range []string{"sk_live_", "sk_test_", "rk_live_", "rk_test_"} {
		if strings.HasPrefix(s, p) && len(s) > len(p)+10 && !strings.ContainsAny(s, " \t\r\n") {
			return true
		}
	}
	return false
}

// TestMode reports whether the key is a test-mode key.
func (c *Client) TestMode() bool { return strings.Contains(c.key[:8], "_test_") }

// WithBaseURL points the client at another server (tests).
func (c *Client) WithBaseURL(u string) *Client {
	cc := *c
	cc.base = strings.TrimRight(u, "/")
	return &cc
}

// Error is an error answer from Stripe.
type Error struct {
	Status  int
	Type    string `json:"type"`
	Code    string `json:"code"`
	Message string `json:"message"`
}

func (e *Error) Error() string {
	msg := e.Message
	if msg == "" {
		msg = http.StatusText(e.Status)
	}
	return fmt.Sprintf("stripe: %s (HTTP %d %s)", msg, e.Status, e.Code)
}

// IsNotFound reports whether err is Stripe's "no such object".
func IsNotFound(err error) bool {
	var e *Error
	return errors.As(err, &e) && (e.Status == http.StatusNotFound || e.Code == "resource_missing")
}

func (c *Client) do(ctx context.Context, method, path string, form url.Values, idempotencyKey string, out any) error {
	var body io.Reader
	if form != nil {
		body = strings.NewReader(form.Encode())
	}
	req, err := http.NewRequestWithContext(ctx, method, c.base+path, body)
	if err != nil {
		return err
	}
	req.Header.Set("Authorization", "Bearer "+c.key)
	req.Header.Set("Stripe-Version", APIVersion)
	req.Header.Set("User-Agent", "NOVER/1 (+server)")
	if form != nil {
		req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	}
	if idempotencyKey != "" {
		req.Header.Set("Idempotency-Key", idempotencyKey)
	}
	res, err := c.http.Do(req)
	if err != nil {
		return fmt.Errorf("stripe: %w", err)
	}
	defer res.Body.Close()
	data, err := io.ReadAll(io.LimitReader(res.Body, 4<<20))
	if err != nil {
		return fmt.Errorf("stripe: %w", err)
	}
	if res.StatusCode >= 300 {
		var e struct {
			Error Error `json:"error"`
		}
		_ = json.Unmarshal(data, &e)
		e.Error.Status = res.StatusCode
		return &e.Error
	}
	if out == nil {
		return nil
	}
	if err := json.Unmarshal(data, out); err != nil {
		return fmt.Errorf("stripe: unexpected answer: %w", err)
	}
	return nil
}

// ---------------------------------------------------------------- account

// Account is the Stripe account a key belongs to.
type Account struct {
	ID              string `json:"id"`
	Country         string `json:"country"`
	DefaultCurrency string `json:"default_currency"`
	ChargesEnabled  bool   `json:"charges_enabled"`
	Settings        struct {
		Dashboard struct {
			DisplayName string `json:"display_name"`
		} `json:"dashboard"`
	} `json:"settings"`
}

// Account returns the key's account (and so checks that the key works).
func (c *Client) Account(ctx context.Context) (Account, error) {
	var a Account
	return a, c.do(ctx, http.MethodGet, "/v1/account", nil, "", &a)
}

// ---------------------------------------------------------------- customers

// CreateCustomer creates the Stripe customer for a NOVER account. The
// idempotency key makes a retry return the same customer.
func (c *Client) CreateCustomer(ctx context.Context, email, userID string) (string, error) {
	f := url.Values{}
	f.Set("email", email)
	f.Set("metadata[nover_user_id]", userID)
	var out struct {
		ID string `json:"id"`
	}
	if err := c.do(ctx, http.MethodPost, "/v1/customers", f, "nover-customer-"+userID, &out); err != nil {
		return "", err
	}
	return out.ID, nil
}

// ---------------------------------------------------------------- checkout

// Checkout describes a subscription purchase.
type Checkout struct {
	Customer    string
	UserID      string
	PlanID      string
	PlanName    string
	AmountMinor int
	Currency    string // lower case, e.g. "dkk"
	Interval    string // "month" or "year"
	SuccessURL  string
	CancelURL   string
	Locale      string // e.g. "da"
	// FirstCharge, when set, puts off the first charge until then (at
	// least MinFirstChargeDelay away): for a customer whose access from a
	// code runs until that time.
	FirstCharge time.Time
}

// MinFirstChargeDelay is how far ahead Stripe requires a deferred first
// charge to be.
const MinFirstChargeDelay = 48 * time.Hour

// CreateCheckout starts a Stripe Checkout session for a subscription with
// the plan's current price and returns the URL to send the customer to.
func (c *Client) CreateCheckout(ctx context.Context, p Checkout) (string, error) {
	if p.Interval != "month" && p.Interval != "year" {
		return "", errors.New("billing: interval must be month or year")
	}
	f := url.Values{}
	f.Set("mode", "subscription")
	f.Set("customer", p.Customer)
	f.Set("client_reference_id", p.UserID)
	f.Set("line_items[0][quantity]", "1")
	f.Set("line_items[0][price_data][currency]", p.Currency)
	f.Set("line_items[0][price_data][unit_amount]", strconv.Itoa(p.AmountMinor))
	f.Set("line_items[0][price_data][recurring][interval]", p.Interval)
	f.Set("line_items[0][price_data][product_data][name]", p.PlanName)
	f.Set("line_items[0][price_data][product_data][metadata][nover_plan_id]", p.PlanID)
	f.Set("metadata[nover_user_id]", p.UserID)
	f.Set("metadata[nover_plan_id]", p.PlanID)
	f.Set("subscription_data[metadata][nover_user_id]", p.UserID)
	f.Set("subscription_data[metadata][nover_plan_id]", p.PlanID)
	f.Set("success_url", p.SuccessURL)
	f.Set("cancel_url", p.CancelURL)
	if p.Locale != "" {
		f.Set("locale", p.Locale)
	}
	if !p.FirstCharge.IsZero() {
		if time.Until(p.FirstCharge) < MinFirstChargeDelay {
			return "", errors.New("billing: the first charge must be at least 48 hours away")
		}
		f.Set("subscription_data[trial_end]", strconv.FormatInt(p.FirstCharge.Unix(), 10))
	}
	var out struct {
		URL string `json:"url"`
	}
	if err := c.do(ctx, http.MethodPost, "/v1/checkout/sessions", f, "", &out); err != nil {
		return "", err
	}
	if out.URL == "" {
		return "", errors.New("stripe: Checkout returned no URL")
	}
	return out.URL, nil
}

// CheckoutResult is what a finished Checkout session made.
type CheckoutResult struct {
	Customer     string
	Subscription string
	Complete     bool
}

// CheckoutSession reads a Checkout session (the customer comes back with
// its ID, so access can be shown before the webhook arrives).
func (c *Client) CheckoutSession(ctx context.Context, id string) (CheckoutResult, error) {
	if !validID(id, "cs_") {
		return CheckoutResult{}, errors.New("billing: bad checkout session id")
	}
	var r struct {
		Customer     json.RawMessage `json:"customer"`
		Subscription json.RawMessage `json:"subscription"`
		Status       string          `json:"status"`
	}
	if err := c.do(ctx, http.MethodGet, "/v1/checkout/sessions/"+id, nil, "", &r); err != nil {
		return CheckoutResult{}, err
	}
	return CheckoutResult{Customer: objectID(r.Customer), Subscription: objectID(r.Subscription),
		Complete: r.Status == "complete"}, nil
}

// PortalSession opens Stripe's customer portal (payment method, invoices,
// cancel) and returns its URL. configuration may be "" for the account's
// default portal configuration.
func (c *Client) PortalSession(ctx context.Context, customer, returnURL, configuration string) (string, error) {
	f := url.Values{}
	f.Set("customer", customer)
	f.Set("return_url", returnURL)
	f.Set("locale", "da")
	if configuration != "" {
		f.Set("configuration", configuration)
	}
	var out struct {
		URL string `json:"url"`
	}
	if err := c.do(ctx, http.MethodPost, "/v1/billing_portal/sessions", f, "", &out); err != nil {
		return "", err
	}
	return out.URL, nil
}

// ---------------------------------------------------------------- subscriptions

// Subscription is the part of a Stripe subscription NOVER uses.
type Subscription struct {
	ID                 string
	Customer           string
	Status             string // incomplete, incomplete_expired, trialing, active, past_due, canceled, unpaid, paused
	CurrentPeriodStart time.Time
	CurrentPeriodEnd   time.Time
	CancelAtPeriodEnd  bool
	UserID             string // metadata nover_user_id
	PlanID             string // metadata nover_plan_id
}

type rawSubscription struct {
	ID                 string            `json:"id"`
	Customer           json.RawMessage   `json:"customer"`
	Status             string            `json:"status"`
	CurrentPeriodStart int64             `json:"current_period_start"`
	CurrentPeriodEnd   int64             `json:"current_period_end"`
	CancelAtPeriodEnd  bool              `json:"cancel_at_period_end"`
	Metadata           map[string]string `json:"metadata"`
	Items              struct {
		Data []struct {
			CurrentPeriodStart int64 `json:"current_period_start"`
			CurrentPeriodEnd   int64 `json:"current_period_end"`
		} `json:"data"`
	} `json:"items"`
}

// objectID reads a field that is an ID or an expanded object with an id.
func objectID(raw json.RawMessage) string {
	var s string
	if json.Unmarshal(raw, &s) == nil {
		return s
	}
	var o struct {
		ID string `json:"id"`
	}
	_ = json.Unmarshal(raw, &o)
	return o.ID
}

func (r rawSubscription) parse() Subscription {
	start, end := r.CurrentPeriodStart, r.CurrentPeriodEnd
	// API versions from 2025-03-31 keep the period on the items only.
	if end == 0 && len(r.Items.Data) > 0 {
		start, end = r.Items.Data[0].CurrentPeriodStart, r.Items.Data[0].CurrentPeriodEnd
	}
	s := Subscription{ID: r.ID, Customer: objectID(r.Customer), Status: r.Status, CancelAtPeriodEnd: r.CancelAtPeriodEnd,
		UserID: r.Metadata["nover_user_id"], PlanID: r.Metadata["nover_plan_id"]}
	if start > 0 {
		s.CurrentPeriodStart = time.Unix(start, 0).UTC()
	}
	if end > 0 {
		s.CurrentPeriodEnd = time.Unix(end, 0).UTC()
	}
	return s
}

// GetSubscription reads a subscription.
func (c *Client) GetSubscription(ctx context.Context, id string) (Subscription, error) {
	if !validID(id, "sub_") {
		return Subscription{}, errors.New("billing: bad subscription id")
	}
	var r rawSubscription
	if err := c.do(ctx, http.MethodGet, "/v1/subscriptions/"+id, nil, "", &r); err != nil {
		return Subscription{}, err
	}
	return r.parse(), nil
}

// CancelSubscription ends a subscription at once. A subscription that is
// already gone counts as canceled.
func (c *Client) CancelSubscription(ctx context.Context, id string) error {
	if !validID(id, "sub_") {
		return errors.New("billing: bad subscription id")
	}
	err := c.do(ctx, http.MethodDelete, "/v1/subscriptions/"+id, nil, "", nil)
	var e *Error
	if IsNotFound(err) || errors.As(err, &e) && strings.Contains(e.Message, "canceled") {
		return nil
	}
	return err
}

// RenewalGrace is how long access lasts past the end of a paid period, so
// a renewal that Stripe charges a little late does not cut anyone off.
const RenewalGrace = 3 * 24 * time.Hour

// Access says whether a Stripe subscription gives access now, and until
// when. Active and trialing subscriptions do until the end of the period
// (plus RenewalGrace). A past_due one (a renewal that failed and is being
// retried) does for RenewalGrace from the start of the unpaid period. All
// other states give no access.
func Access(s Subscription, now time.Time) (active bool, until time.Time) {
	switch s.Status {
	case "active", "trialing":
		until = s.CurrentPeriodEnd.Add(RenewalGrace)
	case "past_due":
		until = s.CurrentPeriodStart.Add(RenewalGrace)
	default:
		return false, time.Time{}
	}
	return until.After(now), until
}

// ---------------------------------------------------------------- invoices

// Invoice is the part of a Stripe invoice NOVER records.
type Invoice struct {
	ID           string
	Customer     string
	Subscription string
	Status       string
	Currency     string
	AmountPaid   int64
	PaidAt       time.Time
}

// GetInvoice reads an invoice.
func (c *Client) GetInvoice(ctx context.Context, id string) (Invoice, error) {
	if !validID(id, "in_") {
		return Invoice{}, errors.New("billing: bad invoice id")
	}
	var r struct {
		ID                string          `json:"id"`
		Customer          json.RawMessage `json:"customer"`
		Subscription      json.RawMessage `json:"subscription"`
		Status            string          `json:"status"`
		Currency          string          `json:"currency"`
		AmountPaid        int64           `json:"amount_paid"`
		Created           int64           `json:"created"`
		StatusTransitions struct {
			PaidAt int64 `json:"paid_at"`
		} `json:"status_transitions"`
		Parent struct {
			SubscriptionDetails struct {
				Subscription json.RawMessage `json:"subscription"`
			} `json:"subscription_details"`
		} `json:"parent"`
	}
	if err := c.do(ctx, http.MethodGet, "/v1/invoices/"+id, nil, "", &r); err != nil {
		return Invoice{}, err
	}
	inv := Invoice{ID: r.ID, Customer: objectID(r.Customer), Subscription: objectID(r.Subscription),
		Status: r.Status, Currency: r.Currency, AmountPaid: r.AmountPaid}
	if inv.Subscription == "" { // API versions from 2025-03-31
		inv.Subscription = objectID(r.Parent.SubscriptionDetails.Subscription)
	}
	paid := r.StatusTransitions.PaidAt
	if paid == 0 {
		paid = r.Created
	}
	inv.PaidAt = time.Unix(paid, 0).UTC()
	return inv, nil
}

// ---------------------------------------------------------------- setup

// Setup is what SetUp made in the Stripe account.
type Setup struct {
	WebhookID     string
	WebhookSecret string
	PortalConfig  string
}

// SetUp creates the webhook endpoint for webhookURL (with Events and
// APIVersion) and a customer portal configuration that lets customers
// change their card, see invoices and cancel at the end of the period.
func (c *Client) SetUp(ctx context.Context, webhookURL, returnURL, privacyURL, termsURL string) (Setup, error) {
	f := url.Values{}
	f.Set("url", webhookURL)
	f.Set("api_version", APIVersion)
	f.Set("description", "NOVER API")
	for i, e := range Events {
		f.Set(fmt.Sprintf("enabled_events[%d]", i), e)
	}
	var wh struct {
		ID     string `json:"id"`
		Secret string `json:"secret"`
	}
	if err := c.do(ctx, http.MethodPost, "/v1/webhook_endpoints", f, "", &wh); err != nil {
		return Setup{}, fmt.Errorf("webhook endpoint: %w", err)
	}
	if !strings.HasPrefix(wh.Secret, "whsec_") {
		return Setup{}, errors.New("stripe: the webhook endpoint came back without a signing secret")
	}
	p := url.Values{}
	p.Set("features[invoice_history][enabled]", "true")
	p.Set("features[payment_method_update][enabled]", "true")
	p.Set("features[subscription_cancel][enabled]", "true")
	p.Set("features[subscription_cancel][mode]", "at_period_end")
	p.Set("default_return_url", returnURL)
	if privacyURL != "" {
		p.Set("business_profile[privacy_policy_url]", privacyURL)
	}
	if termsURL != "" {
		p.Set("business_profile[terms_of_service_url]", termsURL)
	}
	var pc struct {
		ID string `json:"id"`
	}
	if err := c.do(ctx, http.MethodPost, "/v1/billing_portal/configurations", p, "", &pc); err != nil {
		return Setup{WebhookID: wh.ID, WebhookSecret: wh.Secret}, fmt.Errorf("customer portal: %w", err)
	}
	return Setup{WebhookID: wh.ID, WebhookSecret: wh.Secret, PortalConfig: pc.ID}, nil
}

// WebhookEndpoint is an address Stripe sends events to.
type WebhookEndpoint struct {
	ID  string `json:"id"`
	URL string `json:"url"`
}

// WebhookEndpoints lists the account's webhook endpoints.
func (c *Client) WebhookEndpoints(ctx context.Context) ([]WebhookEndpoint, error) {
	var out []WebhookEndpoint
	after := ""
	for range 20 { // at most 2000 endpoints; Stripe allows 16
		path := "/v1/webhook_endpoints?limit=100"
		if after != "" {
			path += "&starting_after=" + url.QueryEscape(after)
		}
		var page struct {
			Data    []WebhookEndpoint `json:"data"`
			HasMore bool              `json:"has_more"`
		}
		if err := c.do(ctx, http.MethodGet, path, nil, "", &page); err != nil {
			return nil, err
		}
		out = append(out, page.Data...)
		if !page.HasMore || len(page.Data) == 0 {
			break
		}
		after = page.Data[len(page.Data)-1].ID
	}
	return out, nil
}

// DeleteWebhookEndpoint deletes a webhook endpoint.
func (c *Client) DeleteWebhookEndpoint(ctx context.Context, id string) error {
	if !validID(id, "we_") {
		return errors.New("billing: bad webhook endpoint id")
	}
	return c.do(ctx, http.MethodDelete, "/v1/webhook_endpoints/"+id, nil, "", nil)
}

// ---------------------------------------------------------------- webhooks

// Event is a webhook event.
type Event struct {
	ID       string `json:"id"`
	Type     string `json:"type"`
	Livemode bool   `json:"livemode"`
	Data     struct {
		Object json.RawMessage `json:"object"`
	} `json:"data"`
}

// ObjectID returns the id of the event's object.
func (e Event) ObjectID() string {
	var o struct {
		ID string `json:"id"`
	}
	_ = json.Unmarshal(e.Data.Object, &o)
	return o.ID
}

// ObjectField returns a top-level field of the event's object that is an
// ID (or an expanded object with one).
func (e Event) ObjectField(name string) string {
	var o map[string]json.RawMessage
	if json.Unmarshal(e.Data.Object, &o) != nil {
		return ""
	}
	return objectID(o[name])
}

// Errors from VerifyWebhook.
var (
	ErrBadSignature = errors.New("stripe webhook: signature does not match")
	ErrTooOld       = errors.New("stripe webhook: timestamp outside the tolerance")
)

// SignatureTolerance is how old a signed webhook may be.
const SignatureTolerance = 5 * time.Minute

// VerifyWebhook checks the Stripe-Signature header (t=TIMESTAMP,v1=HMAC)
// over the raw body with the endpoint's signing secret and decodes the
// event.
func VerifyWebhook(payload []byte, header, secret string, now time.Time) (Event, error) {
	var ts int64
	var sigs [][]byte
	for _, part := range strings.Split(header, ",") {
		k, v, ok := strings.Cut(strings.TrimSpace(part), "=")
		if !ok {
			continue
		}
		switch k {
		case "t":
			ts, _ = strconv.ParseInt(v, 10, 64)
		case "v1":
			if b, err := hex.DecodeString(v); err == nil {
				sigs = append(sigs, b)
			}
		}
	}
	if ts == 0 || len(sigs) == 0 || secret == "" {
		return Event{}, ErrBadSignature
	}
	m := hmac.New(sha256.New, []byte(secret))
	m.Write([]byte(strconv.FormatInt(ts, 10)))
	m.Write([]byte("."))
	m.Write(payload)
	want := m.Sum(nil)
	match := false
	for _, s := range sigs {
		if hmac.Equal(s, want) {
			match = true
		}
	}
	if !match {
		return Event{}, ErrBadSignature
	}
	if d := now.Sub(time.Unix(ts, 0)); d > SignatureTolerance || d < -SignatureTolerance {
		return Event{}, ErrTooOld
	}
	var e Event
	if err := json.Unmarshal(payload, &e); err != nil || e.ID == "" || e.Type == "" {
		return Event{}, errors.New("stripe webhook: not an event")
	}
	return e, nil
}

// Sign returns a Stripe-Signature header for payload (tests and tools).
func Sign(payload []byte, secret string, t time.Time) string {
	m := hmac.New(sha256.New, []byte(secret))
	fmt.Fprintf(m, "%d.", t.Unix())
	m.Write(payload)
	return fmt.Sprintf("t=%d,v1=%s", t.Unix(), hex.EncodeToString(m.Sum(nil)))
}

func validID(id, prefix string) bool {
	if !strings.HasPrefix(id, prefix) || len(id) > 255 || len(id) <= len(prefix) {
		return false
	}
	for _, c := range id[len(prefix):] {
		if !(c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '_') {
			return false
		}
	}
	return true
}
