package admin

import (
	"context"
	"io"
	"io/fs"
	"net/http"
	"net/http/cookiejar"
	"net/http/httptest"
	"net/url"
	"regexp"
	"strings"
	"testing"

	"github.com/noname0101-main/Claude-Code/nover/internal/core"
	"github.com/noname0101-main/Claude-Code/nover/internal/secret"
	"github.com/noname0101-main/Claude-Code/nover/internal/store"
	"github.com/noname0101-main/Claude-Code/nover/internal/testdb"
)

type client struct {
	t    *testing.T
	base string
	c    *http.Client
}

func (c *client) get(path string) (int, string) {
	c.t.Helper()
	res, err := c.c.Get(c.base + path)
	if err != nil {
		c.t.Fatal(err)
	}
	defer res.Body.Close()
	b, _ := io.ReadAll(res.Body)
	return res.StatusCode, string(b)
}

func (c *client) post(path string, form url.Values, origin string) (int, string) {
	c.t.Helper()
	req, _ := http.NewRequest("POST", c.base+path, strings.NewReader(form.Encode()))
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	if origin != "" {
		req.Header.Set("Origin", origin)
	}
	res, err := c.c.Do(req)
	if err != nil {
		c.t.Fatal(err)
	}
	defer res.Body.Close()
	b, _ := io.ReadAll(res.Body)
	return res.StatusCode, string(b)
}

var csrfRE = regexp.MustCompile(`name="csrf" value="([^"]+)"`)

func setup(t *testing.T) (*store.Store, *client, *client) {
	return setupWith(t, Config{Environment: "production", Version: "test", MailKind: "none"})
}

func setupWith(t *testing.T, cfg Config) (*store.Store, *client, *client) {
	st, _ := testdb.New(t)
	h, err := New(cfg, st)
	if err != nil {
		t.Fatal(err)
	}
	srv := httptest.NewServer(h)
	t.Cleanup(srv.Close)
	ctx := context.Background()
	hash, _ := secret.HashPassword(ctx, "admin password")
	if _, err := st.CreateUser(ctx, "root@example.com", hash, "admin"); err != nil {
		t.Fatal(err)
	}
	uhash, _ := secret.HashPassword(ctx, "user password")
	if _, err := st.CreateUser(ctx, "user@example.com", uhash, "user"); err != nil {
		t.Fatal(err)
	}
	mk := func() *client {
		jar, _ := cookiejar.New(nil)
		return &client{t, srv.URL, &http.Client{Jar: jar}}
	}
	return st, mk(), mk()
}

func TestAdminLoginAndCSRF(t *testing.T) {
	st, c, other := setup(t)
	// Not signed in: redirected to the login page.
	if code, body := c.get("/admin/users"); code != 200 || !strings.Contains(body, "Sign in with an administrator account") {
		t.Fatal(code)
	}
	// A normal user cannot sign in.
	if code, _ := c.post("/admin/login", url.Values{"email": {"user@example.com"}, "password": {"user password"}}, ""); code != 401 {
		t.Fatal("user signed in to admin:", code)
	}
	if code, _ := c.post("/admin/login", url.Values{"email": {"root@example.com"}, "password": {"wrong"}}, ""); code != 401 {
		t.Fatal(code)
	}
	// Cross-site login posts are refused.
	if code, _ := c.post("/admin/login", url.Values{"email": {"root@example.com"}, "password": {"admin password"}}, "https://evil.example"); code != 403 {
		t.Fatal("cross-site login:", code)
	}
	code, body := c.post("/admin/login", url.Values{"email": {"root@example.com"}, "password": {"admin password"}}, "")
	if code != 200 || !strings.Contains(body, "Overview") {
		t.Fatal(code, body)
	}
	for _, p := range []string{"/admin/", "/admin/users", "/admin/servers", "/admin/servers/new", "/admin/devices", "/admin/subscriptions", "/admin/audit"} {
		if code, body := c.get(p); code != 200 || !strings.Contains(body, "Sign out") {
			t.Fatalf("%s: %d", p, code)
		}
	}
	_, body = c.get("/admin/users")
	csrf := csrfRE.FindStringSubmatch(body)[1]
	u, _ := st.UserByEmail(context.Background(), "user@example.com")

	// A POST without the right token is refused and changes nothing.
	if code, _ := c.post("/admin/users/"+u.ID+"/disable", url.Values{"csrf": {"forged"}}, ""); code != 403 {
		t.Fatal("forged csrf:", code)
	}
	if code, _ := c.post("/admin/users/"+u.ID+"/disable", url.Values{"csrf": {csrf}}, "https://evil.example"); code != 403 {
		t.Fatal("cross-origin:", code)
	}
	// Another browser without the session cannot act either.
	if code, _ := other.post("/admin/users/"+u.ID+"/disable", url.Values{"csrf": {csrf}}, ""); code != 401 {
		t.Fatal("no session:", code)
	}
	if u2, _ := st.UserByID(context.Background(), u.ID); u2.DisabledAt != nil {
		t.Fatal("user disabled by a refused request")
	}

	// Grant a subscription, disable, verify.
	if code, body := c.post("/admin/users/"+u.ID+"/subscription", url.Values{"csrf": {csrf}, "plan": {"standard"}, "status": {"active"}, "end": {"2099-01-31"}, "note": {"support case"}}, ""); code != 200 || !strings.Contains(body, "Subscription updated") {
		t.Fatal(code, body)
	}
	sub, _ := st.SubscriptionFor(context.Background(), u.ID)
	if !sub.Active() || sub.Source != "manual" || sub.CurrentPeriodEnd.Format("2006-01-02") != "2099-01-31" {
		t.Fatalf("%+v", sub)
	}
	if code, _ := c.post("/admin/users/"+u.ID+"/subscription", url.Values{"csrf": {csrf}, "plan": {"nope"}, "status": {"active"}}, ""); code != 400 {
		t.Fatal("unknown plan accepted:", code)
	}
	c.post("/admin/users/"+u.ID+"/disable", url.Values{"csrf": {csrf}}, "")
	if u2, _ := st.UserByID(context.Background(), u.ID); u2.DisabledAt == nil {
		t.Fatal("not disabled")
	}
	c.post("/admin/users/"+u.ID+"/verify", url.Values{"csrf": {csrf}}, "")
	if code, body := c.get("/admin/audit"); code != 200 || !strings.Contains(body, "user.disable") || !strings.Contains(body, "user.subscription") {
		t.Fatal("audit log missing entries")
	}
	// Delete needs the e-mail typed in.
	if code, _ := c.post("/admin/users/"+u.ID+"/delete", url.Values{"csrf": {csrf}, "confirm": {"x"}}, ""); code != 400 {
		t.Fatal(code)
	}
	if code, _ := c.post("/admin/users/"+u.ID+"/delete", url.Values{"csrf": {csrf}, "confirm": {"user@example.com"}}, ""); code != 200 {
		t.Fatal(code)
	}
	if _, err := st.UserByID(context.Background(), u.ID); err != store.ErrNotFound {
		t.Fatal("not deleted")
	}

	// Sign out ends the session.
	c.post("/admin/logout", url.Values{"csrf": {csrf}}, "")
	if _, body := c.get("/admin/users"); !strings.Contains(body, "Sign in with an administrator account") {
		t.Fatal("still signed in")
	}
}

func TestAdminServers(t *testing.T) {
	st, c, _ := setup(t)
	c.post("/admin/login", url.Values{"email": {"root@example.com"}, "password": {"admin password"}}, "")
	_, body := c.get("/admin/servers/new")
	csrf := csrfRE.FindStringSubmatch(body)[1]
	k, _ := core.GeneratePrivateKey()
	form := url.Values{"csrf": {csrf}, "id": {"dk-cph-1"}, "country_code": {"dk"}, "country": {"Denmark"},
		"city": {"Copenhagen"}, "endpoint": {"dk-cph-1.example.net:51443"}, "public_key": {k.PublicKey().String()},
		"exit_ipv4": {"203.0.113.10"}, "dns": {"10.64.0.1"}, "admin_status": {"active"}}

	bad := url.Values{}
	for k, v := range form {
		bad[k] = v
	}
	bad.Set("exit_ipv4", "10.0.0.1")
	if code, body := c.post("/admin/servers", bad, ""); code != 400 || !strings.Contains(body, "exit_ipv4") {
		t.Fatal("private exit address accepted:", code)
	}
	bad.Set("exit_ipv4", "203.0.113.10")
	for _, ll := range [][2]string{{"55.68", ""}, {"", "12.57"}, {"95", "12.57"}, {"55.68", "-181"}, {"NaN", "1"}, {"north", "east"}} {
		bad.Set("latitude", ll[0])
		bad.Set("longitude", ll[1])
		if code, body := c.post("/admin/servers", bad, ""); code != 400 || !strings.Contains(body, "location:") {
			t.Fatal("bad location accepted:", ll, code)
		}
	}
	form.Set("latitude", "55.6761")
	form.Set("longitude", " 12.5683 ")
	code, body := c.post("/admin/servers", form, "")
	if code != 200 {
		t.Fatal(code, body)
	}
	tok := regexp.MustCompile(`nvn_[A-Za-z0-9_-]{43}`).FindString(body)
	if tok == "" {
		t.Fatal("token not shown")
	}
	srv, err := st.ServerByNodeToken(context.Background(), secret.HashToken(tok))
	if err != nil || srv.ID != "dk-cph-1" || srv.CountryCode != "DK" {
		t.Fatal(err, srv)
	}
	if srv.Location == nil || srv.Location.Latitude != 55.6761 || srv.Location.Longitude != 12.5683 {
		t.Fatal("location:", srv.Location)
	}
	if code, _ := c.post("/admin/servers", form, ""); code != 409 {
		t.Fatal("duplicate:", code)
	}
	form.Set("admin_status", "maintenance")
	form.Set("city", "København")
	form.Set("latitude", "")
	form.Set("longitude", "")
	if code, _ := c.post("/admin/servers/dk-cph-1", form, ""); code != 200 {
		t.Fatal(code)
	}
	if s, _ := st.ServerByID(context.Background(), "dk-cph-1"); s.AdminStatus != "maintenance" || s.City != "København" || s.Location != nil {
		t.Fatal(s)
	}
	_, body = c.post("/admin/servers/dk-cph-1/token", url.Values{"csrf": {csrf}}, "")
	tok2 := regexp.MustCompile(`nvn_[A-Za-z0-9_-]{43}`).FindString(body)
	if tok2 == "" || tok2 == tok {
		t.Fatal("token not rotated")
	}
	if _, err := st.ServerByNodeToken(context.Background(), secret.HashToken(tok)); err != store.ErrNotFound {
		t.Fatal("old token still valid")
	}
	if code, _ := c.post("/admin/servers/dk-cph-1/delete", url.Values{"csrf": {csrf}, "confirm": {"dk-cph-1"}}, ""); code != 200 {
		t.Fatal(code)
	}
	if _, err := st.ServerByID(context.Background(), "dk-cph-1"); err != store.ErrNotFound {
		t.Fatal("not deleted")
	}
}

func TestAdminHeaders(t *testing.T) {
	_, c, _ := setup(t)
	res, err := c.c.Get(c.base + "/admin/login")
	if err != nil {
		t.Fatal(err)
	}
	res.Body.Close()
	csp := res.Header.Get("Content-Security-Policy")
	if !strings.Contains(csp, "default-src 'none'") || strings.Contains(csp, "unsafe") {
		t.Fatal(csp)
	}
	if code, body := c.get("/admin/static/admin.css"); code != 200 || !strings.Contains(body, "--bg: #080808") {
		t.Fatal("css", code)
	}
}

// The CSP allows no inline styles, so a style="" attribute would be
// silently ignored by the browser.
func TestTemplatesHaveNoInlineStyles(t *testing.T) {
	names, err := fs.Glob(templateFS, "templates/*.html")
	if err != nil {
		t.Fatal(err)
	}
	for _, n := range names {
		b, err := fs.ReadFile(templateFS, n)
		if err != nil {
			t.Fatal(err)
		}
		if strings.Contains(string(b), "style=") || strings.Contains(string(b), "<style") || strings.Contains(string(b), "<script") {
			t.Errorf("%s has inline style or script, which the CSP blocks", n)
		}
	}
}
