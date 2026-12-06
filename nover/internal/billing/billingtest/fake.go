// Package billingtest is a small stand-in for the parts of Stripe's API
// that package billing uses, for tests.
package billingtest

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"sync"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/billing"
)

// Key is the secret key the fake accepts; LiveKey is a live-mode one it
// accepts too.
const (
	Key     = "sk_test_fakefakefakefake"
	LiveKey = "sk_live_fakefakefakefake"
)

// Stripe is a fake Stripe API.
type Stripe struct {
	*httptest.Server
	mu        sync.Mutex
	n         int
	Customers map[string]url.Values // id -> form
	Checkouts []url.Values
	// Sessions are the Checkout sessions made, by id; Complete finishes one.
	Sessions      map[string]map[string]any
	Portals       []url.Values
	Subscriptions map[string]map[string]any // id -> JSON object
	Invoices      map[string]map[string]any
	Webhooks      []url.Values
	// Endpoints are the webhook endpoints that exist, id -> URL.
	Endpoints     map[string]string
	PortalConfigs []url.Values
	Canceled      []string
	// FailNext makes the next request answer with this HTTP status.
	FailNext int
}

// New starts a fake Stripe.
func New() *Stripe {
	f := &Stripe{Customers: map[string]url.Values{}, Subscriptions: map[string]map[string]any{},
		Invoices: map[string]map[string]any{}, Sessions: map[string]map[string]any{},
		Endpoints: map[string]string{}}
	f.Server = httptest.NewServer(http.HandlerFunc(f.serve))
	return f
}

// Client returns a billing client for the fake.
func (f *Stripe) Client() *billing.Client {
	c, err := billing.New(Key)
	if err != nil {
		panic(err)
	}
	return c.WithBaseURL(f.URL)
}

// AddSubscription stores a subscription the fake returns.
func (f *Stripe) AddSubscription(id, customer, status string, start, end time.Time, meta map[string]string) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.Subscriptions[id] = map[string]any{"id": id, "object": "subscription", "customer": customer, "status": status,
		"current_period_start": start.Unix(), "current_period_end": end.Unix(), "cancel_at_period_end": false,
		"metadata": meta}
}

// SetSubscriptionField changes one field of a stored subscription.
func (f *Stripe) SetSubscriptionField(id, field string, v any) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.Subscriptions[id][field] = v
}

// AddInvoice stores a paid invoice the fake returns.
func (f *Stripe) AddInvoice(id, customer, subscription string, amount int64, paid time.Time) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.Invoices[id] = map[string]any{"id": id, "object": "invoice", "customer": customer, "subscription": subscription,
		"status": "paid", "currency": "dkk", "amount_paid": amount, "created": paid.Unix(),
		"status_transitions": map[string]any{"paid_at": paid.Unix()}}
}

// Complete pays Checkout session id as a customer would: it makes an
// active subscription (trialing when the first charge was put off) and,
// unless the charge was put off, a paid invoice. It returns the ids.
func (f *Stripe) Complete(id string, now time.Time) (sub, invoice string) {
	f.mu.Lock()
	cs := f.Sessions[id]
	form := cs["form"].(url.Values)
	f.mu.Unlock()
	meta := map[string]string{"nover_user_id": form.Get("subscription_data[metadata][nover_user_id]"),
		"nover_plan_id": form.Get("subscription_data[metadata][nover_plan_id]")}
	end := now.AddDate(0, 1, 0)
	if form.Get("line_items[0][price_data][recurring][interval]") == "year" {
		end = now.AddDate(1, 0, 0)
	}
	status := "active"
	if te := form.Get("subscription_data[trial_end]"); te != "" {
		var unix int64
		fmt.Sscan(te, &unix)
		end, status = time.Unix(unix, 0), "trialing"
	}
	f.mu.Lock()
	sub = f.next("sub_")
	f.mu.Unlock()
	f.AddSubscription(sub, form.Get("customer"), status, now, end, meta)
	if status == "active" {
		f.mu.Lock()
		invoice = f.next("in_")
		f.mu.Unlock()
		var amount int64
		fmt.Sscan(form.Get("line_items[0][price_data][unit_amount]"), &amount)
		f.AddInvoice(invoice, form.Get("customer"), sub, amount, now)
	}
	f.mu.Lock()
	cs["subscription"], cs["status"] = sub, "complete"
	f.mu.Unlock()
	return sub, invoice
}

// Subscription returns a copy of a stored subscription object.
func (f *Stripe) Subscription(id string) map[string]any {
	f.mu.Lock()
	defer f.mu.Unlock()
	out := map[string]any{}
	for k, v := range f.Subscriptions[id] {
		out[k] = v
	}
	return out
}

// Invoice returns a copy of a stored invoice object.
func (f *Stripe) Invoice(id string) map[string]any {
	f.mu.Lock()
	defer f.mu.Unlock()
	out := map[string]any{}
	for k, v := range f.Invoices[id] {
		out[k] = v
	}
	return out
}

func (f *Stripe) next(prefix string) string {
	f.n++
	return fmt.Sprintf("%s%04d", prefix, f.n)
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(v)
}

func stripeError(w http.ResponseWriter, status int, code, msg string) {
	writeJSON(w, status, map[string]any{"error": map[string]string{"type": "invalid_request_error", "code": code, "message": msg}})
}

func (f *Stripe) serve(w http.ResponseWriter, r *http.Request) {
	if a := r.Header.Get("Authorization"); a != "Bearer "+Key && a != "Bearer "+LiveKey {
		stripeError(w, http.StatusUnauthorized, "", "Invalid API Key provided")
		return
	}
	if r.Header.Get("Stripe-Version") != billing.APIVersion {
		stripeError(w, http.StatusBadRequest, "", "unexpected Stripe-Version")
		return
	}
	_ = r.ParseForm()
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.FailNext != 0 {
		status := f.FailNext
		f.FailNext = 0
		stripeError(w, status, "api_error", "fake failure")
		return
	}
	path := r.URL.Path
	switch {
	case r.Method == http.MethodGet && path == "/v1/account":
		writeJSON(w, 200, map[string]any{"id": "acct_fake", "country": "DK", "default_currency": "dkk",
			"charges_enabled": true, "settings": map[string]any{"dashboard": map[string]any{"display_name": "Fake"}}})
	case r.Method == http.MethodPost && path == "/v1/customers":
		id := f.next("cus_")
		f.Customers[id] = r.PostForm
		writeJSON(w, 200, map[string]any{"id": id, "object": "customer"})
	case r.Method == http.MethodPost && path == "/v1/checkout/sessions":
		f.Checkouts = append(f.Checkouts, r.PostForm)
		id := f.next("cs_test_")
		f.Sessions[id] = map[string]any{"id": id, "object": "checkout.session", "customer": r.PostForm.Get("customer"),
			"subscription": nil, "status": "open", "form": r.PostForm}
		writeJSON(w, 200, map[string]any{"id": id, "url": "https://checkout.stripe.com/c/pay/" + id})
	case r.Method == http.MethodGet && strings.HasPrefix(path, "/v1/checkout/sessions/"):
		cs, ok := f.Sessions[strings.TrimPrefix(path, "/v1/checkout/sessions/")]
		if !ok {
			stripeError(w, 404, "resource_missing", "No such checkout.session")
			return
		}
		out := map[string]any{}
		for k, v := range cs {
			if k != "form" {
				out[k] = v
			}
		}
		writeJSON(w, 200, out)
	case r.Method == http.MethodPost && path == "/v1/billing_portal/sessions":
		f.Portals = append(f.Portals, r.PostForm)
		writeJSON(w, 200, map[string]any{"id": f.next("bps_"), "url": "https://billing.stripe.com/p/session/test"})
	case r.Method == http.MethodPost && path == "/v1/webhook_endpoints":
		f.Webhooks = append(f.Webhooks, r.PostForm)
		id := f.next("we_")
		f.Endpoints[id] = r.PostForm.Get("url")
		writeJSON(w, 200, map[string]any{"id": id, "secret": "whsec_fakesecret"})
	case r.Method == http.MethodGet && path == "/v1/webhook_endpoints":
		list := []map[string]any{}
		for id, u := range f.Endpoints {
			list = append(list, map[string]any{"id": id, "url": u})
		}
		writeJSON(w, 200, map[string]any{"object": "list", "data": list, "has_more": false})
	case r.Method == http.MethodDelete && strings.HasPrefix(path, "/v1/webhook_endpoints/"):
		id := strings.TrimPrefix(path, "/v1/webhook_endpoints/")
		if _, ok := f.Endpoints[id]; !ok {
			stripeError(w, 404, "resource_missing", "No such webhook endpoint")
			return
		}
		delete(f.Endpoints, id)
		writeJSON(w, 200, map[string]any{"id": id, "deleted": true})
	case r.Method == http.MethodPost && path == "/v1/billing_portal/configurations":
		f.PortalConfigs = append(f.PortalConfigs, r.PostForm)
		writeJSON(w, 200, map[string]any{"id": f.next("bpc_")})
	case strings.HasPrefix(path, "/v1/subscriptions/"):
		id := strings.TrimPrefix(path, "/v1/subscriptions/")
		sub, ok := f.Subscriptions[id]
		if !ok {
			stripeError(w, 404, "resource_missing", "No such subscription")
			return
		}
		if r.Method == http.MethodDelete {
			sub["status"] = "canceled"
			f.Canceled = append(f.Canceled, id)
		}
		writeJSON(w, 200, sub)
	case r.Method == http.MethodGet && strings.HasPrefix(path, "/v1/invoices/"):
		inv, ok := f.Invoices[strings.TrimPrefix(path, "/v1/invoices/")]
		if !ok {
			stripeError(w, 404, "resource_missing", "No such invoice")
			return
		}
		writeJSON(w, 200, inv)
	default:
		stripeError(w, 404, "", "unknown endpoint "+r.Method+" "+path)
	}
}

// Event returns a webhook body and its Stripe-Signature header for an
// event about object (which must have an "id").
func Event(id, typ string, object map[string]any, secret string, t time.Time) ([]byte, string) {
	body, _ := json.Marshal(map[string]any{"id": id, "object": "event", "type": typ, "livemode": false,
		"api_version": billing.APIVersion, "data": map[string]any{"object": object}})
	return body, billing.Sign(body, secret, t)
}
