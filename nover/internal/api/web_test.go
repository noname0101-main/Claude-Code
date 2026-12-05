package api

import (
	"context"
	"io"
	"io/fs"
	"net/http"
	"net/http/cookiejar"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/billing"
	"github.com/noname0101-main/Claude-Code/nover/internal/billing/billingtest"
	"github.com/noname0101-main/Claude-Code/nover/internal/secret"
	"github.com/noname0101-main/Claude-Code/nover/internal/store"
)

// browser is a cookie-keeping client for the customer panel.
type browser struct {
	t    *testing.T
	h    *harness
	c    *http.Client
	csrf string
}

func newBrowser(h *harness) *browser {
	jar, _ := cookiejar.New(nil)
	return &browser{t: h.t, h: h, c: &http.Client{Jar: jar,
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}}
}

var csrfRE = regexp.MustCompile(`name="csrf" value="([^"]+)"`)

type page struct {
	status   int
	body     string
	location string
	header   http.Header
}

func (b *browser) send(req *http.Request) page {
	b.t.Helper()
	res, err := b.c.Do(req)
	if err != nil {
		b.t.Fatal(err)
	}
	defer res.Body.Close()
	raw, _ := io.ReadAll(res.Body)
	p := page{status: res.StatusCode, body: string(raw), location: res.Header.Get("Location"), header: res.Header}
	if m := csrfRE.FindStringSubmatch(p.body); m != nil {
		b.csrf = m[1]
	}
	return p
}

func (b *browser) get(path string) page {
	b.t.Helper()
	req, _ := http.NewRequest("GET", b.h.http.URL+path, nil)
	return b.send(req)
}

// post sends a form from the panel's own origin, with the CSRF token of
// the last page unless the form has one.
func (b *browser) post(path string, form url.Values) page {
	b.t.Helper()
	if form == nil {
		form = url.Values{}
	}
	if _, ok := form["csrf"]; !ok && b.csrf != "" {
		form.Set("csrf", b.csrf)
	}
	req, _ := http.NewRequest("POST", b.h.http.URL+path, strings.NewReader(form.Encode()))
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	req.Header.Set("Origin", b.h.http.URL)
	return b.send(req)
}

func (b *browser) want(p page, status int, contains ...string) {
	b.t.Helper()
	if p.status != status {
		b.t.Fatalf("status %d (location %q), want %d:\n%s", p.status, p.location, status, p.body)
	}
	for _, c := range contains {
		if !strings.Contains(p.body, c) {
			b.t.Fatalf("page lacks %q:\n%s", c, p.body)
		}
	}
}

func (b *browser) signup(email string) {
	b.t.Helper()
	b.get("/konto/opret")
	p := b.post("/konto/opret", url.Values{"email": {email}, "password": {"correct horse battery"}})
	if p.status != http.StatusSeeOther || p.location != "/konto/" {
		b.t.Fatalf("sign-up: %d %q %s", p.status, p.location, p.body)
	}
	b.get("/konto/")
}

func (s *Server) forgetSettings() {
	s.set.mu.Lock()
	s.set.at = time.Time{}
	s.set.mu.Unlock()
}

func openSales(t *testing.T, h *harness) {
	t.Helper()
	ctx := context.Background()
	if err := h.st.SaveSeller(ctx, "NOVER Test ApS", "Testvej 1, 1000 København K", "12345678", "kontakt@example.com"); err != nil {
		t.Fatal(err)
	}
	if err := h.st.SetSetting(ctx, "sales_open", "true", false); err != nil {
		t.Fatal(err)
	}
	h.api.forgetSettings()
}

func webHarness(t *testing.T, f *billingtest.Stripe) *harness {
	return newHarness(t, func(c *Config) {
		c.PublicURL = "http://konto.test"
		c.WebsiteURL = "https://example.com"
		c.TrialDays = 0
		if f != nil {
			c.Stripe = f.Client()
			c.StripeWebhookSecret = "whsec_test"
		}
	})
}

func TestKontoSignInAndForms(t *testing.T) {
	h := webHarness(t, nil)
	b := newBrowser(h)

	p := b.get("/konto/")
	if p.status != http.StatusSeeOther || p.location != "/konto/log-ind" {
		t.Fatalf("not signed in: %d %q", p.status, p.location)
	}
	p = b.get("/konto/enheder")
	if !strings.HasPrefix(p.location, "/konto/log-ind?videre=") {
		t.Fatalf("deep link: %q", p.location)
	}
	p = b.get("/konto/log-ind")
	b.want(p, 200, "Log ind", "Opret en konto")
	if csp := p.header.Get("Content-Security-Policy"); !strings.Contains(csp, "form-action 'self' https://checkout.stripe.com") {
		t.Fatalf("CSP: %q", csp)
	}

	// A post from another site is refused before anything else.
	req, _ := http.NewRequest("POST", h.http.URL+"/konto/log-ind", strings.NewReader("email=a%40example.com&password=x"))
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	req.Header.Set("Origin", "https://evil.example")
	b.want(b.send(req), http.StatusForbidden)

	b.signup("kunde@example.com")
	p = b.get("/konto/")
	b.want(p, 200, "Min konto", "kunde@example.com", "Intet aktivt abonnement", "ikke bekræftet")
	if b.csrf == "" {
		t.Fatal("no CSRF token on the page")
	}

	// Forms need the token.
	b.want(b.post("/konto/log-ud-overalt", url.Values{"csrf": {"wrong"}}), http.StatusForbidden)
	b.want(b.post("/konto/log-ud-overalt", nil), http.StatusSeeOther)

	// Verify the e-mail with the code that was sent at sign-up.
	code := h.mail.code(t, "kunde@example.com", 1)
	b.get("/konto/indstillinger")
	p = b.post("/konto/bekraeft", url.Values{"code": {code}})
	if p.status != http.StatusSeeOther || !strings.Contains(p.location, "ok=bekraeftet") {
		t.Fatalf("verify: %d %q %s", p.status, p.location, p.body)
	}
	b.want(b.get("/konto/indstillinger"), 200, "Bekræftet")

	// Wrong current password, then a real change.
	b.want(b.post("/konto/adgangskode", url.Values{"current": {"nope nope nope"}, "new": {"another long password"}}),
		http.StatusUnauthorized, "forkert")
	b.get("/konto/indstillinger")
	p = b.post("/konto/adgangskode", url.Values{"current": {"correct horse battery"}, "new": {"another long password"}})
	if p.status != http.StatusSeeOther {
		t.Fatalf("change password: %d %s", p.status, p.body)
	}

	// Data export.
	p = b.get("/konto/data")
	if p.status != 200 || !strings.Contains(p.body, `"email": "kunde@example.com"`) ||
		!strings.Contains(p.header.Get("Content-Disposition"), "attachment") {
		t.Fatalf("export: %d %s", p.status, p.body)
	}

	// Sign out, then wrong and right passwords.
	b.get("/konto/")
	p = b.post("/konto/log-ud", nil)
	if p.location != "/konto/log-ind?ok=ude" {
		t.Fatalf("logout: %q", p.location)
	}
	if p = b.get("/konto/"); p.status != http.StatusSeeOther {
		t.Fatal("still signed in after logout")
	}
	b.want(b.post("/konto/log-ind", url.Values{"email": {"kunde@example.com"}, "password": {"correct horse battery"}}),
		http.StatusUnauthorized, "Forkert e-mail eller adgangskode")
	p = b.post("/konto/log-ind", url.Values{"email": {"kunde@example.com"}, "password": {"another long password"},
		"videre": {"/konto/enheder"}})
	if p.status != http.StatusSeeOther || p.location != "/konto/enheder" {
		t.Fatalf("login: %d %q", p.status, p.location)
	}
	// An outside target after login is not followed.
	b2 := newBrowser(h)
	p = b2.post("/konto/log-ind", url.Values{"email": {"kunde@example.com"}, "password": {"another long password"},
		"videre": {"//evil.example/"}})
	if p.location != "/konto/" {
		t.Fatalf("open redirect: %q", p.location)
	}

	// Password reset through the panel.
	b3 := newBrowser(h)
	b3.want(b3.post("/konto/glemt", url.Values{"email": {"kunde@example.com"}}), 200, "Vælg ny adgangskode")
	reset := h.mail.code(t, "kunde@example.com", 2)
	p = b3.post("/konto/nulstil", url.Values{"email": {"kunde@example.com"}, "code": {reset}, "password": {"third long password"}})
	if p.status != http.StatusSeeOther || !strings.Contains(p.location, "nulstillet") {
		t.Fatalf("reset: %d %s", p.status, p.body)
	}
	// The reset signed every session out.
	if p = b.get("/konto/"); p.status != http.StatusSeeOther {
		t.Fatal("session survived a password reset")
	}
}

func TestKontoDevicesAndDelete(t *testing.T) {
	h := webHarness(t, nil)
	_, tok := h.register("dev@example.com", "correct horse battery")
	r := h.do("POST", "/v1/devices", tok, map[string]string{"name": "Laptop", "public_key": pubKey(t), "platform": "windows"})
	h.want(r, 201, "")
	devID := r.body["id"].(string)

	b := newBrowser(h)
	p := b.post("/konto/log-ind", url.Values{"email": {"dev@example.com"}, "password": {"correct horse battery"}})
	if p.status != http.StatusSeeOther {
		t.Fatalf("login: %d %s", p.status, p.body)
	}
	b.want(b.get("/konto/enheder"), 200, "Laptop", "Windows", "1 af 5")
	b.want(b.post("/konto/enheder/"+devID+"/navn", url.Values{"name": {"Arbejds-pc"}}), http.StatusSeeOther)
	b.want(b.get("/konto/enheder"), 200, "Arbejds-pc")
	b.want(b.post("/konto/enheder/00000000-0000-0000-0000-000000000000/slet", nil), http.StatusNotFound,
		"Enheden findes ikke", `href="/konto/"`)
	b.want(b.post("/konto/enheder/"+devID+"/navn", url.Values{"name": {""}}), http.StatusBadRequest, "1 til 64 tegn")
	b.want(b.get("/konto/koeb/findes-ikke"), http.StatusNotFound, "Abonnementet findes ikke", "<nav")
	b.want(b.post("/konto/enheder/"+devID+"/slet", url.Values{"csrf": {"forkert"}}), http.StatusForbidden, "Formularen er udløbet")
	b.get("/konto/enheder")
	b.want(b.post("/konto/enheder/"+devID+"/slet", nil), http.StatusSeeOther)
	b.want(b.get("/konto/enheder"), 200, "ingen enheder")

	// Deleting needs the password and the tick.
	b.get("/konto/indstillinger")
	b.want(b.post("/konto/slet", url.Values{"password": {"correct horse battery"}}), http.StatusBadRequest)
	b.get("/konto/indstillinger")
	b.want(b.post("/konto/slet", url.Values{"password": {"wrong password here"}, "confirm": {"ja"}}), http.StatusUnauthorized)
	b.get("/konto/indstillinger")
	p = b.post("/konto/slet", url.Values{"password": {"correct horse battery"}, "confirm": {"ja"}})
	if p.status != http.StatusSeeOther || !strings.Contains(p.location, "konto-slettet") {
		t.Fatalf("delete: %d %s", p.status, p.body)
	}
	if _, err := h.st.UserByEmail(context.Background(), "dev@example.com"); err != store.ErrNotFound {
		t.Fatalf("account still there: %v", err)
	}
}

func TestPublicPlansAndSalesSwitch(t *testing.T) {
	f := billingtest.New()
	defer f.Close()
	h := webHarness(t, f)
	r := h.do("GET", "/v1/public/plans", "", nil)
	h.want(r, 200, "")
	plans := r.body["plans"].([]any)
	if len(plans) != 2 || r.body["sales_open"] != false || r.body["test_mode"] != true {
		t.Fatalf("plans: %s", r.raw)
	}
	first := plans[0].(map[string]any)
	if first["id"] != "maaned" || first["price_minor"] != float64(4900) || first["interval"] != "month" {
		t.Fatalf("first plan: %v", first)
	}
	if year := plans[1].(map[string]any); year["monthly_minor"] != float64(44900/12) {
		t.Fatalf("year plan: %v", year)
	}
	if r.header.Get("Access-Control-Allow-Origin") != "*" {
		t.Fatal("no CORS header")
	}
	openSales(t, h)
	r = h.do("GET", "/v1/public/plans", "", nil)
	if r.body["sales_open"] != true {
		t.Fatalf("sales not open: %s", r.raw)
	}
	if r = h.do("GET", "/v1/public/info", "", nil); r.body["sales_open"] != true {
		t.Fatalf("info: %s", r.raw)
	}
	// Without the seller's details there are no sales, even when opened.
	if err := h.st.SaveSeller(context.Background(), "", "", "", ""); err != nil {
		t.Fatal(err)
	}
	h.api.forgetSettings()
	if r = h.do("GET", "/v1/public/plans", "", nil); r.body["sales_open"] != false {
		t.Fatalf("sales open without seller: %s", r.raw)
	}
}

func TestFreeAccessSetting(t *testing.T) {
	h := newHarness(t, func(c *Config) { c.FreeAccess = true; c.TrialDays = 0 })
	if r := h.do("GET", "/v1/public/info", "", nil); r.body["free_access"] != true {
		t.Fatalf("env default: %s", r.raw)
	}
	_, tok := h.register("free@example.com", "correct horse battery")
	if r := h.do("GET", "/v1/account", tok, nil); r.body["subscription"].(map[string]any)["status"] != "active" {
		t.Fatalf("free plan: %s", r.raw)
	}
	if err := h.st.SetSetting(context.Background(), "free_access", "false", false); err != nil {
		t.Fatal(err)
	}
	h.api.forgetSettings()
	if r := h.do("GET", "/v1/public/info", "", nil); r.body["free_access"] != false {
		t.Fatalf("setting off: %s", r.raw)
	}
	if r := h.do("GET", "/v1/account", tok, nil); r.body["subscription"].(map[string]any)["status"] != "none" {
		t.Fatalf("free plan after setting off: %s", r.raw)
	}
}

// TestKontoPurchase follows a purchase from the panel through Stripe
// Checkout (the fake), the return page, the webhooks of a renewal, a
// cancellation and the end, and the deletion of the account.
func TestKontoPurchase(t *testing.T) {
	f := billingtest.New()
	defer f.Close()
	h := webHarness(t, f)
	ctx := context.Background()
	b := newBrowser(h)
	b.signup("koeber@example.com")
	u, err := h.st.UserByEmail(ctx, "koeber@example.com")
	if err != nil {
		t.Fatal(err)
	}

	// Closed sales: the plans show but cannot be bought.
	b.want(b.get("/konto/"), 200, "NOVER 1 måned", "49 kr.", "449 kr.", "Svarer til 37,41 kr. om måneden", "ikke åbnet")
	b.want(b.post("/konto/koeb/maaned", url.Values{"vilkaar": {"ja"}, "start": {"ja"}}), http.StatusConflict)
	b.want(b.get("/konto/vilkaar"), 200, "Sælgeroplysningerne er ikke udfyldt")

	openSales(t, h)
	b.want(b.get("/konto/vilkaar"), 200, "NOVER Test ApS", "CVR 12345678", "Fortrydelsesformular", "49 kr. pr. måned")
	b.want(b.get("/konto/koeb/maaned"), 200, "Køb NOVER 1 måned", "I dag", "Testtilstand")
	b.want(b.get("/konto/koeb/findes-ikke"), http.StatusNotFound)
	b.want(b.post("/konto/koeb/maaned", url.Values{"vilkaar": {"ja"}}), http.StatusBadRequest, "begge flueben")
	b.get("/konto/koeb/maaned")
	p := b.post("/konto/koeb/maaned", url.Values{"vilkaar": {"ja"}, "start": {"ja"}})
	if p.status != http.StatusSeeOther || !strings.HasPrefix(p.location, "https://checkout.stripe.com/") {
		t.Fatalf("checkout: %d %q %s", p.status, p.location, p.body)
	}
	if len(f.Checkouts) != 1 || f.Checkouts[0].Get("subscription_data[trial_end]") != "" ||
		f.Checkouts[0].Get("success_url") != "http://konto.test/konto/betalt?session_id={CHECKOUT_SESSION_ID}" {
		t.Fatalf("checkout form: %v", f.Checkouts)
	}
	customer, _ := h.st.StripeCustomer(ctx, u.ID)
	if customer == "" || f.Customers[customer].Get("metadata[nover_user_id]") != u.ID {
		t.Fatalf("customer %q", customer)
	}
	session := strings.TrimPrefix(p.location, "https://checkout.stripe.com/c/pay/")
	now := time.Now().UTC().Truncate(time.Second)
	subID, invID := f.Complete(session, now)

	// Back from Stripe: access at once, before any webhook.
	p = b.get("/konto/betalt?session_id=" + session)
	if p.location != "/konto/?ok=betalt" {
		t.Fatalf("return: %q", p.location)
	}
	sub, _ := h.st.SubscriptionFor(ctx, u.ID)
	if !sub.Active() || sub.Source != "stripe" || sub.StripeSubscriptionID != subID || !sub.AutoRenews() {
		t.Fatalf("after checkout: %+v", sub)
	}
	b.want(b.get("/konto/?ok=betalt"), 200, "Tak for dit køb", "Fornyes", "Betaling: kort")
	// A second purchase is not offered while it renews.
	b.want(b.post("/konto/koeb/aar", url.Values{"vilkaar": {"ja"}, "start": {"ja"}}), http.StatusConflict, "fornyes automatisk")
	// Another customer's session id shows nothing.
	b.want(b.get("/konto/betalt?session_id=cs_test_unknown"), http.StatusSeeOther)

	// Webhooks: a bad signature, the invoice, the same event again.
	hook := func(id, typ string, obj map[string]any, secret string) resp {
		body, sig := billingtest.Event(id, typ, obj, secret, time.Now())
		return h.do("POST", "/v1/stripe/webhook", "", string(body), "Stripe-Signature", sig)
	}
	h.want(hook("evt_bad", "invoice.paid", f.Invoice(invID), "whsec_wrong"), 400, "bad_signature")
	h.want(hook("evt_1", "invoice.paid", f.Invoice(invID), "whsec_test"), 204, "")
	h.want(hook("evt_1", "invoice.paid", f.Invoice(invID), "whsec_test"), 204, "")
	pays, _ := h.st.PaymentsForUser(ctx, u.ID)
	if len(pays) != 1 || pays[0].AmountMinor != 4900 || pays[0].PlanID != "maaned" {
		t.Fatalf("payments: %+v", pays)
	}
	b.want(b.get("/konto/"), 200, "Betalinger", "NOVER 1 måned")

	// Canceled in the portal: runs to the end of the period.
	f.SetSubscriptionField(subID, "cancel_at_period_end", true)
	h.want(hook("evt_2", "customer.subscription.updated", f.Subscription(subID), "whsec_test"), 204, "")
	sub, _ = h.st.SubscriptionFor(ctx, u.ID)
	if !sub.Active() || !sub.CancelAtPeriodEnd || sub.AutoRenews() {
		t.Fatalf("canceling: %+v", sub)
	}
	b.want(b.get("/konto/"), 200, "Opsagt", "genoptage")
	// Portal opens for the customer.
	p = b.post("/konto/betaling", nil)
	if p.status != http.StatusSeeOther || !strings.HasPrefix(p.location, "https://billing.stripe.com/") {
		t.Fatalf("portal: %d %q", p.status, p.location)
	}
	// Ended.
	f.SetSubscriptionField(subID, "status", "canceled")
	h.want(hook("evt_3", "customer.subscription.deleted", f.Subscription(subID), "whsec_test"), 204, "")
	sub, _ = h.st.SubscriptionFor(ctx, u.ID)
	if sub.Active() {
		t.Fatalf("still active after the end: %+v", sub)
	}
	b.want(b.get("/konto/"), 200, "udløbet")
	// Events from live mode are not acted on by a test-mode server.
	body, _ := billingtest.Event("evt_live", "invoice.paid", f.Invoice(invID), "whsec_test", time.Now())
	body = []byte(strings.Replace(string(body), `"livemode":false`, `"livemode":true`, 1))
	sig := billing.Sign(body, "whsec_test", time.Now())
	h.want(h.do("POST", "/v1/stripe/webhook", "", string(body), "Stripe-Signature", sig), 204, "")
	if seen, _ := h.st.StripeEventSeen(ctx, "evt_live"); seen {
		t.Fatal("live event handled in test mode")
	}

	// Buy again, then delete the account: the subscription is canceled.
	b.get("/konto/koeb/aar")
	p = b.post("/konto/koeb/aar", url.Values{"vilkaar": {"ja"}, "start": {"ja"}})
	sub2, _ := f.Complete(strings.TrimPrefix(p.location, "https://checkout.stripe.com/c/pay/"), now)
	h.want(hook("evt_4", "customer.subscription.created", f.Subscription(sub2), "whsec_test"), 204, "")
	if sub, _ = h.st.SubscriptionFor(ctx, u.ID); !sub.Active() || sub.Plan.ID != "aar" {
		t.Fatalf("second purchase: %+v", sub)
	}
	b.get("/konto/indstillinger")
	p = b.post("/konto/slet", url.Values{"password": {"correct horse battery"}, "confirm": {"ja"}})
	if p.status != http.StatusSeeOther {
		t.Fatalf("delete: %d %s", p.status, p.body)
	}
	if f.Subscription(sub2)["status"] != "canceled" {
		t.Fatal("Stripe subscription not canceled when the account was deleted")
	}
	// The payment stays, without the account.
	all, _ := h.st.ListPayments(ctx, 10, 0)
	if len(all) != 1 || all[0].UserID != "" {
		t.Fatalf("payments after delete: %+v", all)
	}
}

// A customer with access from a code is first charged when it ends.
func TestKontoCodeThenPurchase(t *testing.T) {
	f := billingtest.New()
	defer f.Close()
	h := webHarness(t, f)
	ctx := context.Background()
	openSales(t, h)
	b := newBrowser(h)
	b.signup("kode@example.com")

	code, hash, hint, err := secret.NewRedeemCode()
	if err != nil {
		t.Fatal(err)
	}
	if _, err := h.st.CreateCodeBatch(ctx, "maaned", 30, "test", nil, "", []store.NewCode{{Hash: hash, Hint: hint}}); err != nil {
		t.Fatal(err)
	}
	b.want(b.post("/konto/kode", url.Values{"kode": {"AAAA-BBBB-CCCC-DDDD"}}), http.StatusBadRequest, "findes ikke")
	b.get("/konto/")
	p := b.post("/konto/kode", url.Values{"kode": {strings.ToLower(code)}})
	if p.location != "/konto/?ok=kode" {
		t.Fatalf("redeem: %d %q %s", p.status, p.location, p.body)
	}
	b.want(b.get("/konto/?ok=kode"), 200, "Koden er indløst", "Adgang til", "Indløste koder", hint)
	b.want(b.post("/konto/kode", url.Values{"kode": {code}}), http.StatusBadRequest, "er brugt")

	sub, _ := h.st.SubscriptionFor(ctx, b.userID(t, "kode@example.com"))
	b.want(b.get("/konto/koeb/maaned"), 200, dato(*sub.CurrentPeriodEnd), "Indtil da betaler du ikke")
	b.post("/konto/koeb/maaned", url.Values{"vilkaar": {"ja"}, "start": {"ja"}})
	if got := f.Checkouts[0].Get("subscription_data[trial_end]"); got != strconv.FormatInt(sub.CurrentPeriodEnd.Unix(), 10) {
		t.Fatalf("trial_end %q, want %d", got, sub.CurrentPeriodEnd.Unix())
	}
	sid := ""
	for id := range f.Sessions {
		sid = id
	}
	f.Complete(sid, time.Now())
	b.get("/konto/betalt?session_id=" + sid)
	b.want(b.get("/konto/"), 200, "Første betaling")
}

func (b *browser) userID(t *testing.T, email string) string {
	u, err := b.h.st.UserByEmail(context.Background(), email)
	if err != nil {
		t.Fatal(err)
	}
	return u.ID
}

func TestKronerAndDato(t *testing.T) {
	for in, want := range map[int64]string{4900: "49 kr.", 44900: "449 kr.", 3741: "37,41 kr.", 123456789: "1.234.567,89 kr.", 0: "0 kr."} {
		if got := kroner(in, "dkk"); got != want {
			t.Errorf("kroner(%d) = %q, want %q", in, got, want)
		}
	}
	if got := kroner(1000, "eur"); got != "10 EUR" {
		t.Errorf("eur: %q", got)
	}
	if got := dato(time.Date(2026, 12, 31, 23, 30, 0, 0, time.UTC)); got != "1. januar 2027" {
		t.Errorf("dato in Copenhagen time: %q", got)
	}
	for in, want := range map[string]string{"/konto/enheder": "/konto/enheder", "//evil": "/konto/", "https://x": "/konto/",
		"/konto/log-ind": "/konto/", "/admin/": "/konto/", "/konto/\\evil": "/konto/"} {
		if got := safeNext(in); got != want {
			t.Errorf("safeNext(%q) = %q", in, got)
		}
	}
}

// The panel's CSP allows no inline styles or scripts.
func TestKontoTemplatesHaveNoInlineStyles(t *testing.T) {
	names, err := fs.Glob(webTemplateFS, "web/templates/*.html")
	if err != nil {
		t.Fatal(err)
	}
	for _, n := range names {
		b, err := fs.ReadFile(webTemplateFS, n)
		if err != nil {
			t.Fatal(err)
		}
		if strings.Contains(string(b), "style=") || strings.Contains(string(b), "<style") || strings.Contains(string(b), "<script") {
			t.Errorf("%s has inline style or script, which the CSP blocks", n)
		}
	}
}
