package admin

import (
	"context"
	"net/url"
	"regexp"
	"strings"
	"testing"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/secret"
	"github.com/noname0101-main/Claude-Code/nover/internal/store"
	"github.com/noname0101-main/Claude-Code/nover/internal/totp"
)

func signIn(t *testing.T, c *client) string {
	t.Helper()
	if code, body := c.post("/admin/login", url.Values{"email": {"root@example.com"}, "password": {"admin password"}}, ""); code != 200 {
		t.Fatal("sign in:", code, body)
	}
	_, body := c.get("/admin/settings")
	m := csrfRE.FindStringSubmatch(body)
	if m == nil {
		t.Fatal("no csrf token")
	}
	return m[1]
}

func TestAdminTOTP(t *testing.T) {
	st, c, other := setupWith(t, Config{Environment: "production", Version: "test", MailKind: "none", RequireTOTP: true})
	ctx := context.Background()
	login := url.Values{"email": {"root@example.com"}, "password": {"admin password"}}

	// A public dashboard refuses administrators without two-step sign-in.
	if code, body := c.post("/admin/login", login, ""); code != 401 || !strings.Contains(body, "admin-2fa") {
		t.Fatal("signed in without TOTP:", code)
	}
	root, _ := st.UserByEmail(ctx, "root@example.com")
	key, _ := totp.NewSecret()
	if err := st.SetTOTP(ctx, root.ID, key); err != nil {
		t.Fatal(err)
	}
	tokenRE := regexp.MustCompile(`name="token" value="([^"]+)"`)
	start := func(cl *client) string {
		t.Helper()
		code, body := cl.post("/admin/login", login, "")
		m := tokenRE.FindStringSubmatch(body)
		if code != 200 || m == nil || !strings.Contains(body, "Two-step sign-in") {
			t.Fatal("no code step:", code)
		}
		// The password alone gives no session.
		if _, body := cl.get("/admin/users"); !strings.Contains(body, "Sign in with an administrator account") {
			t.Fatal("signed in after the password alone")
		}
		return m[1]
	}
	tok := start(c)
	if code, _ := c.post("/admin/login/code", url.Values{"token": {tok}, "code": {"000000"}}, ""); code != 401 {
		t.Fatal("wrong code accepted:", code)
	}
	if code, _ := c.post("/admin/login/code", url.Values{"token": {"made-up"}, "code": {totp.Code(key, totp.Step(time.Now()))}}, ""); code != 401 {
		t.Fatal("unknown token accepted:", code)
	}
	if code, _ := c.post("/admin/login/code", url.Values{"token": {tok}, "code": {totp.Code(key, totp.Step(time.Now()))}}, "https://evil.example"); code != 403 {
		t.Fatal("cross-site code accepted:", code)
	}
	now := totp.Code(key, totp.Step(time.Now()))
	if code, body := c.post("/admin/login/code", url.Values{"token": {tok}, "code": {now}}, ""); code != 200 || !strings.Contains(body, "Overview") {
		t.Fatal("right code refused:", code)
	}
	// The same code cannot be used twice, not even from another browser.
	tok2 := start(other)
	if code, _ := other.post("/admin/login/code", url.Values{"token": {tok2}, "code": {now}}, ""); code != 401 {
		t.Fatal("code replayed:", code)
	}
	// A used token cannot be used again.
	if code, _ := c.post("/admin/login/code", url.Values{"token": {tok}, "code": {now}}, ""); code != 401 {
		t.Fatal("token reused:", code)
	}
	// Too many wrong codes end the attempt.
	tok3 := start(other)
	for range 5 {
		other.post("/admin/login/code", url.Values{"token": {tok3}, "code": {"111111"}}, "")
	}
	if _, body := other.post("/admin/login/code", url.Values{"token": {tok3}, "code": {"111111"}}, ""); !strings.Contains(body, "Start again") {
		t.Fatal("attempt not ended after wrong codes")
	}
	// Turning TOTP off ends the dashboard sessions of a public dashboard.
	if err := st.SetTOTP(ctx, root.ID, nil); err != nil {
		t.Fatal(err)
	}
	if _, body := c.get("/admin/users"); !strings.Contains(body, "Sign in with an administrator account") {
		t.Fatal("session still works without TOTP")
	}
}

func TestAdminPlans(t *testing.T) {
	st, c, _ := setup(t)
	ctx := context.Background()
	csrf := signIn(t, c)
	if code, body := c.get("/admin/plans"); code != 200 || !strings.Contains(body, "DKK 49.00") || !strings.Contains(body, "DKK 449.00") {
		t.Fatal("plans page:", code, body)
	}
	form := url.Values{"csrf": {csrf}, "id": {"kvartal"}, "name": {"NOVER 3 måneder"}, "price": {"129,50"},
		"interval": {"month"}, "max_devices": {"5"}, "sort": {"15"}}
	bad := func(field, value, want string) {
		t.Helper()
		f := url.Values{}
		for k, v := range form {
			f[k] = v
		}
		f.Set(field, value)
		if code, body := c.post("/admin/plans", f, ""); code != 400 || !strings.Contains(body, want) {
			t.Fatalf("%s=%q accepted: %d", field, value, code)
		}
	}
	bad("id", "Kvartal!", "ID:")
	bad("name", "", "name:")
	bad("price", "12.345", "price:")
	bad("price", "0,50", "price:")
	bad("max_devices", "0", "devices:")
	bad("interval", "week", "billing period")
	f := url.Values{}
	for k, v := range form {
		f[k] = v
	}
	f.Set("for_sale", "on")
	f.Set("interval", "")
	if code, body := c.post("/admin/plans", f, ""); code != 400 || !strings.Contains(body, "needs a price and a billing period") {
		t.Fatal("plan for sale without period:", code)
	}
	if code, _ := c.post("/admin/plans", form, ""); code != 200 {
		t.Fatal(code)
	}
	p, err := st.PlanByID(ctx, "kvartal")
	if err != nil || p.PriceMinor == nil || *p.PriceMinor != 12950 || p.ForSale || p.Sort != 15 {
		t.Fatalf("%+v %v", p, err)
	}
	if code, _ := c.post("/admin/plans", form, ""); code != 409 {
		t.Fatal("duplicate plan:", code)
	}
	// Editing keeps the ID from the URL.
	form.Set("id", "something-else")
	form.Set("for_sale", "on")
	form.Set("price", "139")
	if code, _ := c.post("/admin/plans/kvartal", form, ""); code != 200 {
		t.Fatal(code)
	}
	if p, _ := st.PlanByID(ctx, "kvartal"); !p.ForSale || *p.PriceMinor != 13900 {
		t.Fatalf("%+v", p)
	}
	if _, err := st.PlanByID(ctx, "something-else"); err != store.ErrNotFound {
		t.Fatal("plan ID changed by the form")
	}
	if code, body := c.get("/admin/plans/kvartal"); code != 200 || !strings.Contains(body, `value="139"`) {
		t.Fatal("edit form:", code)
	}
	// A plan in use cannot be deleted; an unused one can.
	u, _ := st.UserByEmail(ctx, "user@example.com")
	end := time.Now().Add(24 * time.Hour)
	if err := st.SetSubscription(ctx, u.ID, "kvartal", "active", &end, "manual", ""); err != nil {
		t.Fatal(err)
	}
	if code, _ := c.post("/admin/plans/kvartal/delete", url.Values{"csrf": {csrf}}, ""); code != 409 {
		t.Fatal("plan in use deleted:", code)
	}
	if err := st.SetSubscription(ctx, u.ID, "standard", "active", &end, "manual", ""); err != nil {
		t.Fatal(err)
	}
	if code, _ := c.post("/admin/plans/kvartal/delete", url.Values{"csrf": {csrf}}, ""); code != 200 {
		t.Fatal(code)
	}
	if _, err := st.PlanByID(ctx, "kvartal"); err != store.ErrNotFound {
		t.Fatal("not deleted")
	}
}

func TestAdminCodes(t *testing.T) {
	st, c, _ := setup(t)
	ctx := context.Background()
	csrf := signIn(t, c)
	form := url.Values{"csrf": {csrf}, "plan": {"standard"}, "days": {"30"}, "count": {"3"}, "note": {"test batch"}}
	for field, value := range map[string]string{"plan": "nope", "days": "0", "count": "501", "expires": "2001-01-01"} {
		f := url.Values{}
		for k, v := range form {
			f[k] = v
		}
		f.Set(field, value)
		if code, _ := c.post("/admin/codes", f, ""); code != 400 {
			t.Fatalf("%s=%s accepted: %d", field, value, code)
		}
	}
	code, body := c.post("/admin/codes", form, "")
	if code != 200 || !strings.Contains(body, "Copy the codes now") {
		t.Fatal(code)
	}
	codes := regexp.MustCompile(`[A-Z2-9]{4}-[A-Z2-9]{4}-[A-Z2-9]{4}-[A-Z2-9]{4}`).FindAllString(body, -1)
	if len(codes) != 3 {
		t.Fatal("codes shown:", codes)
	}
	batchID := regexp.MustCompile(`/admin/codes/([0-9a-f-]{36})`).FindStringSubmatch(body)[1]
	u, _ := st.UserByEmail(ctx, "user@example.com")
	if _, err := st.RedeemCode(ctx, u.ID, secret.HashRedeemCode(codes[0])); err != nil {
		t.Fatal(err)
	}
	if code, body := c.get("/admin/codes/" + batchID); code != 200 || !strings.Contains(body, "1 redeemed, 2 open") || !strings.Contains(body, "user@example.com") {
		t.Fatal("batch page:", code)
	}
	// Plain codes are never shown again.
	if _, body := c.get("/admin/codes/" + batchID); strings.Contains(body, codes[1]) {
		t.Fatal("code shown again")
	}
	if code, body := c.get("/admin/codes"); code != 200 || !strings.Contains(body, "test batch") || !strings.Contains(body, "1 / 3") {
		t.Fatal("codes page:", code)
	}
	if code, _ := c.post("/admin/codes/"+batchID+"/disable", url.Values{"csrf": {csrf}}, ""); code != 200 {
		t.Fatal(code)
	}
	if _, err := st.RedeemCode(ctx, u.ID, secret.HashRedeemCode(codes[1])); err == nil {
		t.Fatal("disabled code redeemed")
	}
	if _, body := c.get("/admin/codes/" + batchID); !strings.Contains(body, "1 redeemed, 0 open, 2 disabled") {
		t.Fatal("batch not disabled")
	}
	if _, body := c.get("/admin/users/" + u.ID); !strings.Contains(body, "…"+codes[0][len(codes[0])-4:]) {
		t.Fatal("redeemed code missing on the user page")
	}
}

func TestAdminSettingsAndPayments(t *testing.T) {
	st, c, _ := setupWith(t, Config{Environment: "production", Version: "test", MailKind: "none", FreeAccess: true,
		StripeSetupHint: "sudo nover-api stripe-setup"})
	ctx := context.Background()
	csrf := signIn(t, c)
	if _, body := c.get("/admin/"); !strings.Contains(body, "Free access is on") {
		t.Fatal("free access banner missing")
	}
	if _, body := c.get("/admin/settings"); !strings.Contains(body, "sudo nover-api stripe-setup") || !strings.Contains(body, "NOVER_FREE_ACCESS is on") {
		t.Fatal("settings page")
	}
	// Free access: off overrides the server default, default restores it.
	c.post("/admin/settings/access", url.Values{"csrf": {csrf}, "free_access": {"off"}}, "")
	if set, _ := st.Settings(ctx); set.FreeAccessOr(true) {
		t.Fatal("free access not off")
	}
	if _, body := c.get("/admin/"); strings.Contains(body, "Free access is on") {
		t.Fatal("banner still shown")
	}
	c.post("/admin/settings/access", url.Values{"csrf": {csrf}, "free_access": {"default"}}, "")
	if set, _ := st.Settings(ctx); set.FreeAccess != nil {
		t.Fatal("not back to the default")
	}
	if code, _ := c.post("/admin/settings/access", url.Values{"csrf": {csrf}, "free_access": {"maybe"}}, ""); code != 400 {
		t.Fatal(code)
	}
	// Sales cannot open without Stripe, and the seller is validated.
	if code, body := c.post("/admin/settings/sales", url.Values{"csrf": {csrf}, "sales_open": {"on"}}, ""); code != 400 || !strings.Contains(body, "not set up") {
		t.Fatal("sales opened without Stripe:", code)
	}
	if code, _ := c.post("/admin/settings/seller", url.Values{"csrf": {csrf}, "name": {"NOVER"}, "cvr": {"123"}}, ""); code != 400 {
		t.Fatal("bad CVR accepted:", code)
	}
	if code, _ := c.post("/admin/settings/seller", url.Values{"csrf": {csrf}, "name": {"NOVER ApS"}, "address": {"Gade 1\n1000  København K"},
		"cvr": {"1234 5678"}, "email": {"Kontakt@Example.com"}}, ""); code != 200 {
		t.Fatal(code)
	}
	set, _ := st.Settings(ctx)
	if !set.SellerComplete() || set.SellerAddress != "Gade 1, 1000 København K" || set.SellerCVR != "12345678" || set.SellerEmail != "kontakt@example.com" {
		t.Fatalf("%+v", set)
	}
	if code, _ := c.post("/admin/settings/nope", url.Values{"csrf": {csrf}}, ""); code != 404 {
		t.Fatal(code)
	}
	if _, body := c.get("/admin/audit"); !strings.Contains(body, "settings.seller") || !strings.Contains(body, "settings.access") {
		t.Fatal("settings not audited")
	}

	// Payments.
	u, _ := st.UserByEmail(ctx, "user@example.com")
	if _, err := st.AddPayment(ctx, store.Payment{UserID: u.ID, StripeInvoiceID: "in_test1", PlanID: "maaned",
		AmountMinor: 4900, Currency: "dkk", PaidAt: time.Now()}); err != nil {
		t.Fatal(err)
	}
	code, body := c.get("/admin/payments")
	if code != 200 || !strings.Contains(body, "in_test1") || !strings.Contains(body, "DKK 49.00") || !strings.Contains(body, "user@example.com") {
		t.Fatal("payments page:", code)
	}
	if _, body := c.get("/admin/users/" + u.ID); !strings.Contains(body, "DKK 49.00") {
		t.Fatal("payment missing on the user page")
	}
	if _, body := c.get("/admin/"); !strings.Contains(body, "DKK 49.00") {
		t.Fatal("sales missing on the overview")
	}
}

func TestParseKroner(t *testing.T) {
	for in, want := range map[string]int{"49": 4900, "49,5": 4950, "49,50": 4950, "449.00": 44900, " 49 kr": 4900, "1000000": 100000000} {
		if got, err := parseKroner(in); err != nil || got != want {
			t.Errorf("%q: %d %v", in, got, err)
		}
	}
	for _, in := range []string{"", "abc", "1,234", "-5", "49,5,0", "1000001"} {
		if _, err := parseKroner(in); err == nil {
			t.Errorf("%q accepted", in)
		}
	}
}
