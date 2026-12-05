package api

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"io"
	"net/http"
	"net/http/httptest"
	"net/netip"
	"regexp"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/core"
	"github.com/noname0101-main/Claude-Code/nover/internal/secret"
	"github.com/noname0101-main/Claude-Code/nover/internal/store"
	"github.com/noname0101-main/Claude-Code/nover/internal/testdb"
)

// memMailer records sent mail.
type memMailer struct {
	mu   sync.Mutex
	msgs []mailMsg
}

type mailMsg struct{ to, subject, body string }

func (m *memMailer) Send(_ context.Context, to, subject, body string) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	m.msgs = append(m.msgs, mailMsg{to, subject, body})
	return nil
}

func (m *memMailer) Kind() string { return "memory" }

var codeRE = regexp.MustCompile(`code: ([A-Z0-9]{5}-[A-Z0-9]{5})`)

// code waits for the n-th mail to addr and returns the code in it.
func (m *memMailer) code(t *testing.T, to string, n int) string {
	t.Helper()
	deadline := time.Now().Add(10 * time.Second)
	for time.Now().Before(deadline) {
		m.mu.Lock()
		seen := 0
		for _, msg := range m.msgs {
			if msg.to == to {
				seen++
				if seen == n {
					m.mu.Unlock()
					c := codeRE.FindStringSubmatch(msg.body)
					if c == nil {
						t.Fatalf("no code in mail: %q", msg.body)
					}
					return c[1]
				}
			}
		}
		m.mu.Unlock()
		time.Sleep(20 * time.Millisecond)
	}
	t.Fatalf("mail %d to %s not sent", n, to)
	return ""
}

type harness struct {
	t    *testing.T
	st   *store.Store
	api  *Server
	http *httptest.Server
	mail *memMailer
}

func newHarness(t *testing.T, mutate func(*Config)) *harness {
	t.Helper()
	st, _ := testdb.New(t)
	m := &memMailer{}
	cfg := Config{Environment: "development", PublicURL: "https://api.nover.test/", AllowRegistration: true,
		TrialDays: 7, Version: "test", Mailer: m, DefaultDNS: []string{"10.64.0.1"}}
	if mutate != nil {
		mutate(&cfg)
	}
	srv := New(cfg, st)
	hs := httptest.NewServer(srv.Handler())
	t.Cleanup(func() {
		hs.Close()
		srv.Close()
	})
	return &harness{t, st, srv, hs, m}
}

type resp struct {
	status int
	header http.Header
	body   map[string]any
	raw    string
}

func (r resp) errCode() string {
	e, _ := r.body["error"].(map[string]any)
	c, _ := e["code"].(string)
	return c
}

func (h *harness) do(method, path, token string, body any, hdr ...string) resp {
	h.t.Helper()
	var rd io.Reader
	switch b := body.(type) {
	case nil:
	case string:
		rd = strings.NewReader(b)
	default:
		j, _ := json.Marshal(b)
		rd = bytes.NewReader(j)
	}
	req, _ := http.NewRequest(method, h.http.URL+path, rd)
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	for i := 0; i+1 < len(hdr); i += 2 {
		req.Header.Set(hdr[i], hdr[i+1])
	}
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		h.t.Fatal(err)
	}
	defer res.Body.Close()
	raw, _ := io.ReadAll(res.Body)
	out := resp{status: res.StatusCode, header: res.Header, raw: string(raw)}
	if len(raw) > 0 {
		_ = json.Unmarshal(raw, &out.body)
	}
	return out
}

func (h *harness) want(r resp, status int, code string) {
	h.t.Helper()
	if r.status != status || code != "" && r.errCode() != code {
		h.t.Fatalf("got %d %s, want %d %s", r.status, r.raw, status, code)
	}
}

// register creates an account and returns its user ID and session token.
func (h *harness) register(email, password string) (string, string) {
	h.t.Helper()
	r := h.do("POST", "/v1/auth/register", "", map[string]string{"email": email, "password": password, "client_name": "test"})
	h.want(r, 201, "")
	u := r.body["user"].(map[string]any)
	return u["id"].(string), r.body["session"].(map[string]any)["token"].(string)
}

func pubKey(t *testing.T) string {
	k, err := core.GeneratePrivateKey()
	if err != nil {
		t.Fatal(err)
	}
	return k.PublicKey().String()
}

func TestHealthAndHeaders(t *testing.T) {
	h := newHarness(t, nil)
	r := h.do("GET", "/v1/health", "", nil)
	h.want(r, 200, "")
	if r.body["status"] != "ok" || r.body["version"] != "test" {
		t.Fatal(r.raw)
	}
	for _, k := range []string{"X-Content-Type-Options", "X-Frame-Options", "Content-Security-Policy", "Cache-Control"} {
		if r.header.Get(k) == "" {
			t.Errorf("missing %s", k)
		}
	}
	h.want(h.do("GET", "/v1/nope", "", nil), 404, "not_found")
	h.want(h.do("GET", "/v1/account", "", nil), 401, "unauthorized")
	h.want(h.do("GET", "/v1/account", "nvs_garbage", nil), 401, "unauthorized")
	h.want(h.do("GET", "/v1/account", "nvs_"+strings.Repeat("A", 43), nil), 401, "unauthorized")
}

func TestRegisterLoginSessions(t *testing.T) {
	h := newHarness(t, nil)
	h.want(h.do("POST", "/v1/auth/register", "", map[string]string{"email": "nope", "password": "long enough pw"}), 400, "bad_request")
	h.want(h.do("POST", "/v1/auth/register", "", map[string]string{"email": "a@example.com", "password": "short"}), 400, "weak_password")
	h.want(h.do("POST", "/v1/auth/register", "", `{"email":"a@example.com"} {}`), 400, "bad_request")
	h.want(h.do("POST", "/v1/auth/register", "", `{"email":"`+strings.Repeat("a", 70<<10)+`"}`), 413, "bad_request")

	_, tok := h.register("Alice@Example.com", "correct horse battery")
	h.want(h.do("POST", "/v1/auth/register", "", map[string]string{"email": "alice@example.com", "password": "another password"}), 409, "email_taken")

	acct := h.do("GET", "/v1/account", tok, nil)
	h.want(acct, 200, "")
	if acct.body["user"].(map[string]any)["email"] != "alice@example.com" {
		t.Fatal("e-mail not normalised:", acct.raw)
	}
	sub := acct.body["subscription"].(map[string]any)
	if sub["status"] != "active" || acct.body["limits"].(map[string]any)["max_devices"] != 5.0 {
		t.Fatal("trial subscription missing:", acct.raw)
	}
	if acct.body["user"].(map[string]any)["email_verified"] != false {
		t.Fatal("new account verified")
	}

	h.want(h.do("POST", "/v1/auth/login", "", map[string]string{"email": "alice@example.com", "password": "wrong password!"}), 401, "invalid_credentials")
	h.want(h.do("POST", "/v1/auth/login", "", map[string]string{"email": "nobody@example.com", "password": "wrong password!"}), 401, "invalid_credentials")
	login := h.do("POST", "/v1/auth/login", "", map[string]string{"email": " ALICE@example.com ", "password": "correct horse battery", "client_name": "Pixel"})
	h.want(login, 200, "")
	tok2 := login.body["session"].(map[string]any)["token"].(string)
	if !strings.HasPrefix(tok2, "nvs_") || tok2 == tok {
		t.Fatal("bad token", tok2)
	}

	ss := h.do("GET", "/v1/account/sessions", tok, nil)
	h.want(ss, 200, "")
	list := ss.body["sessions"].([]any)
	if len(list) != 2 {
		t.Fatalf("%d sessions", len(list))
	}
	var other string
	for _, x := range list {
		m := x.(map[string]any)
		if m["current"] == false {
			other = m["id"].(string)
			if m["client_name"] != "Pixel" {
				t.Fatal("client name", m)
			}
		}
	}
	h.want(h.do("DELETE", "/v1/account/sessions/"+other, tok, nil), 204, "")
	h.want(h.do("GET", "/v1/account", tok2, nil), 401, "unauthorized")
	h.want(h.do("DELETE", "/v1/account/sessions/"+other, tok, nil), 404, "not_found")
	h.want(h.do("DELETE", "/v1/account/sessions/x", tok, nil), 404, "not_found")

	// E-mail verification with the mailed code.
	code := h.mail.code(t, "alice@example.com", 1)
	h.want(h.do("POST", "/v1/account/verify-email/confirm", tok, map[string]string{"code": "AAAAA-AAAAA"}), 400, "invalid_code")
	h.want(h.do("POST", "/v1/account/verify-email/confirm", tok, map[string]string{"code": strings.ToLower(code)}), 204, "")
	if h.do("GET", "/v1/account", tok, nil).body["user"].(map[string]any)["email_verified"] != true {
		t.Fatal("not verified")
	}
	h.want(h.do("POST", "/v1/account/verify-email/confirm", tok, map[string]string{"code": code}), 400, "invalid_code")

	// Password change signs out the other sessions only.
	tok3 := h.do("POST", "/v1/auth/login", "", map[string]string{"email": "alice@example.com", "password": "correct horse battery"}).body["session"].(map[string]any)["token"].(string)
	h.want(h.do("POST", "/v1/account/password", tok, map[string]string{"current_password": "nope nope nope", "new_password": "new secret phrase"}), 401, "invalid_credentials")
	h.want(h.do("POST", "/v1/account/password", tok, map[string]string{"current_password": "correct horse battery", "new_password": "alice@example.com"}), 400, "weak_password")
	h.want(h.do("POST", "/v1/account/password", tok, map[string]string{"current_password": "correct horse battery", "new_password": "new secret phrase"}), 204, "")
	h.want(h.do("GET", "/v1/account", tok3, nil), 401, "unauthorized")
	h.want(h.do("GET", "/v1/account", tok, nil), 200, "")

	h.want(h.do("POST", "/v1/auth/logout", tok, nil), 204, "")
	h.want(h.do("GET", "/v1/account", tok, nil), 401, "unauthorized")

	// Passwords are stored as argon2id hashes only.
	u, err := h.st.UserByEmail(context.Background(), "alice@example.com")
	if err != nil || !strings.HasPrefix(u.PasswordHash, "$argon2id$") || strings.Contains(u.PasswordHash, "new secret") {
		t.Fatalf("stored hash %q", u.PasswordHash)
	}
}

func TestPasswordReset(t *testing.T) {
	h := newHarness(t, nil)
	_, tok := h.register("bob@example.com", "first password!")
	h.mail.code(t, "bob@example.com", 1) // verification mail

	// Unknown accounts get the same answer and no mail.
	h.want(h.do("POST", "/v1/auth/password-reset/request", "", map[string]string{"email": "ghost@example.com"}), 202, "")
	h.want(h.do("POST", "/v1/auth/password-reset/request", "", map[string]string{"email": "bob@example.com"}), 202, "")
	code := h.mail.code(t, "bob@example.com", 2)
	h.mail.mu.Lock()
	for _, m := range h.mail.msgs {
		if m.to == "ghost@example.com" {
			t.Error("mail sent to unknown account")
		}
	}
	h.mail.mu.Unlock()

	h.want(h.do("POST", "/v1/auth/password-reset/confirm", "", map[string]string{"email": "bob@example.com", "code": code, "new_password": "short"}), 400, "weak_password")
	h.want(h.do("POST", "/v1/auth/password-reset/confirm", "", map[string]string{"email": "bob@example.com", "code": "WRONG-CODE1", "new_password": "second password!"}), 400, "invalid_code")
	h.want(h.do("POST", "/v1/auth/password-reset/confirm", "", map[string]string{"email": "bob@example.com", "code": code, "new_password": "second password!"}), 204, "")
	h.want(h.do("GET", "/v1/account", tok, nil), 401, "unauthorized")
	h.want(h.do("POST", "/v1/auth/login", "", map[string]string{"email": "bob@example.com", "password": "first password!"}), 401, "invalid_credentials")
	h.want(h.do("POST", "/v1/auth/login", "", map[string]string{"email": "bob@example.com", "password": "second password!"}), 200, "")
	h.want(h.do("POST", "/v1/auth/password-reset/confirm", "", map[string]string{"email": "bob@example.com", "code": code, "new_password": "third password!"}), 400, "invalid_code")
}

func TestLoginRateLimit(t *testing.T) {
	h := newHarness(t, nil)
	h.register("carol@example.com", "right password")
	var last resp
	for range 12 {
		last = h.do("POST", "/v1/auth/login", "", map[string]string{"email": "carol@example.com", "password": "wrong password"})
		if last.status == 429 {
			break
		}
	}
	h.want(last, 429, "rate_limited")
	if last.header.Get("Retry-After") == "" {
		t.Fatal("no Retry-After")
	}
}

func TestClosedRegistrationAndDeleteAccount(t *testing.T) {
	h := newHarness(t, func(c *Config) { c.AllowRegistration = false })
	h.want(h.do("POST", "/v1/auth/register", "", map[string]string{"email": "d@example.com", "password": "long password"}), 403, "forbidden")

	h2 := newHarness(t, nil)
	_, tok := h2.register("dave@example.com", "dave password")
	h2.want(h2.do("POST", "/v1/devices", tok, map[string]string{"name": "PC", "platform": "windows", "public_key": pubKey(t)}), 201, "")
	h2.want(h2.do("DELETE", "/v1/account", tok, map[string]string{"password": "wrong password"}), 401, "invalid_credentials")
	h2.want(h2.do("DELETE", "/v1/account", tok, map[string]string{"password": "dave password"}), 204, "")
	h2.want(h2.do("GET", "/v1/account", tok, nil), 401, "unauthorized")
	h2.want(h2.do("POST", "/v1/auth/login", "", map[string]string{"email": "dave@example.com", "password": "dave password"}), 401, "invalid_credentials")
}

func addServer(t *testing.T, st *store.Store, id, cc string, exit string, online bool, load int) string {
	t.Helper()
	tok, hash, err := secret.NewToken(secret.NodePrefix)
	if err != nil {
		t.Fatal(err)
	}
	ip := netip.MustParseAddr(exit)
	ctx := context.Background()
	if _, err := st.CreateServer(ctx, store.ServerInput{ID: id, CountryCode: cc, Country: cc, City: "City",
		Endpoint: id + ".nover.test:51443", PublicKey: pubKey(t), ExitIPv4: &ip, AdminStatus: "active"}, hash); err != nil {
		t.Fatal(err)
	}
	if online {
		if err := st.RecordHeartbeat(ctx, id, store.Heartbeat{Version: "t", Load: load}); err != nil {
			t.Fatal(err)
		}
	}
	return tok
}

func TestDevicesAndTunnelConfig(t *testing.T) {
	h := newHarness(t, nil)
	_, tok := h.register("erin@example.com", "erin password")
	key := pubKey(t)

	bad := []map[string]string{
		{"name": "", "platform": "windows", "public_key": key},
		{"name": strings.Repeat("x", 65), "platform": "windows", "public_key": key},
		{"name": "PC", "platform": "amiga", "public_key": key},
		{"name": "PC", "platform": "windows", "public_key": "not a key"},
		{"name": "PC", "platform": "windows", "public_key": base64.StdEncoding.EncodeToString(make([]byte, 32))},
		{"name": "PC", "platform": "windows", "public_key": base64.StdEncoding.EncodeToString(append([]byte{1}, make([]byte, 31)...))},
	}
	for i, b := range bad {
		if r := h.do("POST", "/v1/devices", tok, b); r.status != 400 {
			t.Errorf("case %d: %d %s", i, r.status, r.raw)
		}
	}
	r := h.do("POST", "/v1/devices", tok, map[string]string{"name": " My PC ", "platform": "windows", "public_key": key})
	h.want(r, 201, "")
	dev := r.body
	if dev["name"] != "My PC" || dev["ipv4"] != "10.64.0.2" || dev["ipv6"] != "fd6e:6f76:6572::2" {
		t.Fatal(r.raw)
	}
	id := dev["id"].(string)
	h.want(h.do("POST", "/v1/devices", tok, map[string]string{"name": "dup", "platform": "android", "public_key": key}), 409, "conflict")
	for i := 0; i < 4; i++ {
		h.want(h.do("POST", "/v1/devices", tok, map[string]string{"name": "d", "platform": "android", "public_key": pubKey(t)}), 201, "")
	}
	h.want(h.do("POST", "/v1/devices", tok, map[string]string{"name": "d", "platform": "android", "public_key": pubKey(t)}), 403, "device_limit")

	h.want(h.do("PATCH", "/v1/devices/"+id, tok, map[string]string{"name": "Desktop"}), 200, "")
	newKey := pubKey(t)
	rk := h.do("PUT", "/v1/devices/"+id+"/key", tok, map[string]string{"public_key": newKey})
	h.want(rk, 200, "")
	if rk.body["public_key"] != newKey || rk.body["name"] != "Desktop" {
		t.Fatal(rk.raw)
	}

	// Other users cannot see or change the device.
	_, tok2 := h.register("frank@example.com", "frank password")
	h.want(h.do("PATCH", "/v1/devices/"+id, tok2, map[string]string{"name": "mine"}), 404, "not_found")
	h.want(h.do("DELETE", "/v1/devices/"+id, tok2, nil), 404, "not_found")
	h.want(h.do("GET", "/v1/devices/"+id+"/config?server_id=x", tok2, nil), 404, "not_found")
	if n := len(h.do("GET", "/v1/devices", tok2, nil).body["devices"].([]any)); n != 0 {
		t.Fatal("frank sees", n, "devices")
	}

	// Tunnel configuration.
	h.want(h.do("GET", "/v1/devices/"+id+"/config?server_id=nope", tok, nil), 404, "not_found")
	addServer(t, h.st, "de-fra-1", "DE", "198.51.100.1", false, 0)
	h.want(h.do("GET", "/v1/devices/"+id+"/config?server_id=de-fra-1", tok, nil), 503, "server_unavailable")
	addServer(t, h.st, "dk-cph-1", "DK", "198.51.100.2", true, 10)
	cfg := h.do("GET", "/v1/devices/"+id+"/config?server_id=dk-cph-1", tok, nil)
	h.want(cfg, 200, "")
	addrs := cfg.body["addresses"].([]any)
	if addrs[0] != "10.64.0.2/32" || addrs[1] != "fd6e:6f76:6572::2/128" || cfg.body["mtu"] != 1420.0 ||
		cfg.body["check_url"] != "https://api.nover.test/v1/connection/check" ||
		cfg.body["dns"].([]any)[0] != "10.64.0.1" || cfg.body["server"].(map[string]any)["id"] != "dk-cph-1" {
		t.Fatal(cfg.raw)
	}

	// No subscription: no configuration.
	u, _ := h.st.UserByEmail(context.Background(), "erin@example.com")
	h.st.SetSubscription(context.Background(), u.ID, "standard", "canceled", nil, "manual", "")
	h.want(h.do("GET", "/v1/devices/"+id+"/config?server_id=dk-cph-1", tok, nil), 403, "no_subscription")
	// Without a subscription the default limit applies.
	if lim := h.do("GET", "/v1/account", tok, nil).body["limits"].(map[string]any)["max_devices"]; lim != 5.0 {
		t.Fatal(lim)
	}

	h.want(h.do("DELETE", "/v1/devices/"+id, tok, nil), 204, "")
	h.want(h.do("DELETE", "/v1/devices/"+id, tok, nil), 404, "not_found")
}

func TestRequireVerifiedEmail(t *testing.T) {
	h := newHarness(t, func(c *Config) { c.RequireVerifiedEmail = true })
	_, tok := h.register("gina@example.com", "gina password")
	id := h.do("POST", "/v1/devices", tok, map[string]string{"name": "P", "platform": "linux", "public_key": pubKey(t)}).body["id"].(string)
	addServer(t, h.st, "se-sto-1", "SE", "198.51.100.3", true, 1)
	h.want(h.do("GET", "/v1/devices/"+id+"/config?server_id=se-sto-1", tok, nil), 403, "email_not_verified")
	code := h.mail.code(t, "gina@example.com", 1)
	h.want(h.do("POST", "/v1/account/verify-email/confirm", tok, map[string]string{"code": code}), 204, "")
	h.want(h.do("GET", "/v1/devices/"+id+"/config?server_id=se-sto-1", tok, nil), 200, "")
}

func TestServersListAndFavorites(t *testing.T) {
	h := newHarness(t, nil)
	_, tok := h.register("hank@example.com", "hank password")
	addServer(t, h.st, "dk-cph-1", "DK", "198.51.100.1", true, 40)
	addServer(t, h.st, "dk-cph-2", "DK", "198.51.100.2", true, 20)
	addServer(t, h.st, "de-fra-1", "DE", "198.51.100.3", true, 30)
	addServer(t, h.st, "nl-ams-1", "NL", "198.51.100.4", false, 0)
	ctx := context.Background()
	dis := netip.MustParseAddr("198.51.100.5")
	h.st.CreateServer(ctx, store.ServerInput{ID: "us-nyc-1", CountryCode: "US", Country: "US", City: "NYC",
		Endpoint: "x:1", PublicKey: pubKey(t), ExitIPv4: &dis, AdminStatus: "disabled"}, nil)
	cph, _ := h.st.ServerByID(ctx, "dk-cph-1")
	if _, err := h.st.UpdateServer(ctx, store.ServerInput{ID: cph.ID, CountryCode: cph.CountryCode, Country: cph.Country,
		City: cph.City, Endpoint: cph.Endpoint, PublicKey: cph.PublicKey, ExitIPv4: cph.ExitIPv4, DNS: cph.DNS,
		AdminStatus: cph.AdminStatus, Location: &store.Location{Latitude: 55.6761, Longitude: 12.5683}}); err != nil {
		t.Fatal(err)
	}

	h.want(h.do("PUT", "/v1/servers/dk-cph-1/favorite", tok, nil), 204, "")
	h.want(h.do("PUT", "/v1/servers/dk-cph-1/favorite", tok, nil), 204, "")
	h.want(h.do("PUT", "/v1/servers/us-nyc-1/favorite", tok, nil), 404, "not_found")
	h.want(h.do("PUT", "/v1/servers/zz-1/favorite", tok, nil), 404, "not_found")

	r := h.do("GET", "/v1/servers", tok, nil)
	h.want(r, 200, "")
	got := map[string]map[string]any{}
	for _, x := range r.body["servers"].([]any) {
		m := x.(map[string]any)
		got[m["id"].(string)] = m
	}
	if len(got) != 4 || got["us-nyc-1"] != nil {
		t.Fatal("disabled server listed or servers missing:", r.raw)
	}
	if got["nl-ams-1"]["status"] != "offline" || got["nl-ams-1"]["load"] != nil || got["nl-ams-1"]["recommended"] == true {
		t.Fatal("offline server:", got["nl-ams-1"])
	}
	if got["dk-cph-2"]["recommended"] != true || got["dk-cph-1"]["recommended"] != false || got["de-fra-1"]["recommended"] != true {
		t.Fatal("recommendation:", r.raw)
	}
	if got["dk-cph-1"]["favorite"] != true || got["dk-cph-2"]["favorite"] != false {
		t.Fatal("favorites:", r.raw)
	}
	// Location as entered; null (not 0,0) when not entered.
	if got["dk-cph-1"]["latitude"] != 55.6761 || got["dk-cph-1"]["longitude"] != 12.5683 {
		t.Fatal("location:", got["dk-cph-1"])
	}
	if v, ok := got["dk-cph-2"]["latitude"]; !ok || v != nil || got["dk-cph-2"]["longitude"] != nil {
		t.Fatal("missing location must be null:", got["dk-cph-2"])
	}
	h.want(h.do("DELETE", "/v1/servers/dk-cph-1/favorite", tok, nil), 204, "")
	if r := h.do("GET", "/v1/servers", tok, nil); strings.Contains(r.raw, `"favorite":true`) {
		t.Fatal("favorite not removed")
	}
}

func TestPublicServers(t *testing.T) {
	h := newHarness(t, nil)
	ctx := context.Background()
	addServer(t, h.st, "fr-gra-1", "FR", "198.51.100.1", true, 40)
	addServer(t, h.st, "nl-ams-1", "NL", "198.51.100.2", false, 0)
	dis := netip.MustParseAddr("198.51.100.5")
	h.st.CreateServer(ctx, store.ServerInput{ID: "us-nyc-1", CountryCode: "US", Country: "US", City: "NYC",
		Endpoint: "x:1", PublicKey: pubKey(t), ExitIPv4: &dis, AdminStatus: "disabled"}, nil)
	gra, _ := h.st.ServerByID(ctx, "fr-gra-1")
	if _, err := h.st.UpdateServer(ctx, store.ServerInput{ID: gra.ID, CountryCode: gra.CountryCode, Country: gra.Country,
		City: gra.City, Endpoint: gra.Endpoint, PublicKey: gra.PublicKey, ExitIPv4: gra.ExitIPv4, DNS: gra.DNS,
		AdminStatus: gra.AdminStatus, Location: &store.Location{Latitude: 50.9869, Longitude: 2.1281}}); err != nil {
		t.Fatal(err)
	}

	// No sign-in needed; any origin may read it.
	r := h.do("GET", "/v1/public/servers", "", nil, "Origin", "https://novervpn.example")
	h.want(r, 200, "")
	if r.header.Get("Access-Control-Allow-Origin") != "*" || r.header.Get("Cache-Control") != "public, max-age=15" {
		t.Fatal("headers:", r.header)
	}
	// Only location and status: nothing that helps connect or that the
	// signed-in list keeps for users.
	for _, k := range []string{"endpoint", "public_key", "load", "recommended", "favorite", "198.51.100"} {
		if strings.Contains(r.raw, k) {
			t.Fatalf("public list contains %q: %s", k, r.raw)
		}
	}
	got := map[string]map[string]any{}
	for _, x := range r.body["servers"].([]any) {
		m := x.(map[string]any)
		got[m["id"].(string)] = m
	}
	if len(got) != 2 || got["us-nyc-1"] != nil {
		t.Fatal("disabled server listed or servers missing:", r.raw)
	}
	if got["fr-gra-1"]["status"] != "online" || got["fr-gra-1"]["latitude"] != 50.9869 || got["fr-gra-1"]["longitude"] != 2.1281 {
		t.Fatal("fr-gra-1:", got["fr-gra-1"])
	}
	if got["nl-ams-1"]["status"] != "offline" || got["nl-ams-1"]["latitude"] != nil {
		t.Fatal("nl-ams-1:", got["nl-ams-1"])
	}

	// The answer is reused for a while, then rebuilt.
	addServer(t, h.st, "de-fra-1", "DE", "198.51.100.3", true, 10)
	if r := h.do("GET", "/v1/public/servers", "", nil); strings.Contains(r.raw, "de-fra-1") {
		t.Fatal("answer not reused:", r.raw)
	}
	h.api.public.mu.Lock()
	h.api.public.at = time.Now().Add(-publicServersTTL)
	h.api.public.mu.Unlock()
	if r := h.do("GET", "/v1/public/servers", "", nil); !strings.Contains(r.raw, "de-fra-1") {
		t.Fatal("answer not rebuilt:", r.raw)
	}
}

func TestRecommend(t *testing.T) {
	l := func(v int) *int { return &v }
	list := []serverJSON{
		{ID: "a", CountryCode: "X", Status: "online"},
		{ID: "b", CountryCode: "X", Status: "online", Load: l(50)},
		{ID: "c", CountryCode: "Y", Status: "maintenance", Load: l(1)},
		{ID: "d", CountryCode: "Y", Status: "online", Load: l(60)},
		{ID: "e", CountryCode: "Z", Status: "online"},
	}
	recommend(list)
	want := map[string]bool{"b": true, "d": true, "e": true}
	for _, s := range list {
		if s.Recommended != want[s.ID] {
			t.Errorf("%s recommended=%v", s.ID, s.Recommended)
		}
	}
}

func TestFreeAccess(t *testing.T) {
	h := newHarness(t, func(c *Config) { c.FreeAccess, c.TrialDays = true, 0 })
	ctx := context.Background()
	nodeTok := addServer(t, h.st, "dk-cph-1", "DK", "198.51.100.1", true, 0)

	r := h.do("GET", "/v1/public/info", "", nil)
	h.want(r, 200, "")
	if r.body["free_access"] != true || r.body["registration"] != true ||
		r.header.Get("Access-Control-Allow-Origin") != "*" || r.header.Get("Cache-Control") != "public, max-age=60" {
		t.Fatal(r.raw, r.header)
	}

	// A new account has the free plan and can connect at once.
	uid, tok := h.register("kim@example.com", "kim password!")
	acc := h.do("GET", "/v1/account", tok, nil)
	sub := acc.body["subscription"].(map[string]any)
	if sub["status"] != "active" || sub["plan"].(map[string]any)["id"] != FreePlanID ||
		sub["plan"].(map[string]any)["name"] != FreePlanName || sub["current_period_end"] != nil ||
		acc.body["limits"].(map[string]any)["max_devices"] != 5.0 {
		t.Fatal(acc.raw)
	}
	if s, _ := h.st.SubscriptionFor(ctx, uid); s != nil {
		t.Fatal("free access wrote a subscription:", s)
	}
	key := pubKey(t)
	dev := h.do("POST", "/v1/devices", tok, map[string]string{"name": "K", "platform": "android", "public_key": key})
	h.want(dev, 201, "")
	devID := dev.body["id"].(string)
	h.want(h.do("GET", "/v1/devices/"+devID+"/config?server_id=dk-cph-1", tok, nil), 200, "")
	peers := h.do("GET", "/v1/node/peers", nodeTok, nil)
	if n := len(peers.body["peers"].([]any)); n != 1 || !strings.Contains(peers.header.Get("ETag"), "-free") {
		t.Fatal(n, peers.header.Get("ETag"))
	}

	// A canceled subscription falls back to the free plan; an active one wins.
	h.st.SetSubscription(ctx, uid, "standard", "canceled", nil, "manual", "")
	h.want(h.do("GET", "/v1/devices/"+devID+"/config?server_id=dk-cph-1", tok, nil), 200, "")
	h.st.SetSubscription(ctx, uid, "standard", "active", nil, "manual", "")
	if p := h.do("GET", "/v1/account", tok, nil).body["subscription"].(map[string]any)["plan"].(map[string]any); p["id"] != "standard" {
		t.Fatal(p)
	}
	h.st.SetSubscription(ctx, uid, "standard", "canceled", nil, "manual", "")

	// The same database with free access off: no access, and the node's
	// ETag changes so it fetches the smaller set.
	off := New(Config{Environment: "development", PublicURL: "https://api.nover.test/", AllowRegistration: true,
		DefaultDNS: []string{"10.64.0.1"}}, h.st)
	hs := httptest.NewServer(off.Handler())
	t.Cleanup(func() {
		hs.Close()
		off.Close()
	})
	h2 := &harness{t, h.st, off, hs, h.mail}
	h2.want(h2.do("GET", "/v1/devices/"+devID+"/config?server_id=dk-cph-1", tok, nil), 403, "no_subscription")
	if r := h2.do("GET", "/v1/public/info", "", nil); r.body["free_access"] != false {
		t.Fatal(r.raw)
	}
	r = h2.do("GET", "/v1/node/peers", nodeTok, nil, "If-None-Match", peers.header.Get("ETag"))
	if r.status != 200 || len(r.body["peers"].([]any)) != 0 {
		t.Fatal(r.status, r.raw)
	}
}

func TestNodeAPI(t *testing.T) {
	h := newHarness(t, nil)
	nodeTok := addServer(t, h.st, "dk-cph-1", "DK", "198.51.100.1", false, 0)
	h.want(h.do("GET", "/v1/node/peers", "", nil), 401, "unauthorized")
	h.want(h.do("GET", "/v1/node/peers", "nvn_"+strings.Repeat("x", 43), nil), 401, "unauthorized")
	_, userTok := h.register("ivy@example.com", "ivy password!")
	h.want(h.do("GET", "/v1/node/peers", userTok, nil), 401, "unauthorized")

	r := h.do("GET", "/v1/node/peers", nodeTok, nil)
	h.want(r, 200, "")
	etag := r.header.Get("ETag")
	if etag == "" || len(r.body["peers"].([]any)) != 0 {
		t.Fatal(r.raw)
	}
	h.want(h.do("GET", "/v1/node/peers", nodeTok, nil, "If-None-Match", etag), 304, "")

	key := pubKey(t)
	h.want(h.do("POST", "/v1/devices", userTok, map[string]string{"name": "P", "platform": "linux", "public_key": key}), 201, "")
	r = h.do("GET", "/v1/node/peers", nodeTok, nil, "If-None-Match", etag)
	h.want(r, 200, "")
	peers := r.body["peers"].([]any)
	if len(peers) != 1 || r.header.Get("ETag") == etag {
		t.Fatal(r.raw)
	}
	p := peers[0].(map[string]any)
	if p["public_key"] != key || p["allowed_ips"].([]any)[0] != "10.64.0.2/32" || p["allowed_ips"].([]any)[1] != "fd6e:6f76:6572::2/128" {
		t.Fatal(p)
	}

	h.want(h.do("POST", "/v1/node/heartbeat", nodeTok, map[string]any{"load": 101}), 400, "bad_request")
	h.want(h.do("POST", "/v1/node/heartbeat", nodeTok, map[string]any{"peers": -1}), 400, "bad_request")
	h.want(h.do("POST", "/v1/node/heartbeat", nodeTok, map[string]any{"version": "1.0", "peers": 1, "active_peers": 1,
		"connected_peers": 1, "rx_bytes": 10, "tx_bytes": 20, "load": 7, "uptime_s": 99}), 204, "")
	srv, _ := h.st.ServerByID(context.Background(), "dk-cph-1")
	if !srv.Online(time.Now()) || *srv.Load != 7 {
		t.Fatal("heartbeat not recorded")
	}

	// A disabled server is told to drop every peer.
	in := store.ServerInput{ID: srv.ID, CountryCode: srv.CountryCode, Country: srv.Country, City: srv.City,
		Endpoint: srv.Endpoint, PublicKey: srv.PublicKey, ExitIPv4: srv.ExitIPv4, AdminStatus: "disabled"}
	if _, err := h.st.UpdateServer(context.Background(), in); err != nil {
		t.Fatal(err)
	}
	r = h.do("GET", "/v1/node/peers", nodeTok, nil)
	if r.status != 200 || len(r.body["peers"].([]any)) != 0 {
		t.Fatal("disabled server got peers:", r.raw)
	}
}

func TestConnectionCheck(t *testing.T) {
	h := newHarness(t, func(c *Config) {
		c.TrustedProxies = []netip.Prefix{netip.MustParsePrefix("127.0.0.0/8")}
	})
	r := h.do("GET", "/v1/connection/check", "", nil)
	h.want(r, 200, "")
	if r.body["ip"] != "127.0.0.1" || r.body["nover"] != false || r.body["server_id"] != nil {
		t.Fatal(r.raw)
	}
	addServer(t, h.st, "dk-cph-1", "DK", "203.0.113.50", true, 0)
	// Via the trusted proxy the forwarded address counts; spoofed hops
	// to the left of an untrusted address are ignored.
	r = h.do("GET", "/v1/connection/check", "", nil, "X-Forwarded-For", "203.0.113.50")
	if r.body["nover"] != true || r.body["server_id"] != "dk-cph-1" {
		t.Fatal(r.raw)
	}
	r = h.do("GET", "/v1/connection/check", "", nil, "X-Forwarded-For", "203.0.113.50, 192.0.2.7")
	if r.body["ip"] != "192.0.2.7" || r.body["nover"] != false {
		t.Fatal(r.raw)
	}

	h2 := newHarness(t, nil) // no trusted proxies: the header is ignored
	r = h2.do("GET", "/v1/connection/check", "", nil, "X-Forwarded-For", "203.0.113.50")
	if r.body["ip"] != "127.0.0.1" {
		t.Fatal(r.raw)
	}
}

func TestValidDeviceKey(t *testing.T) {
	// Every known low-order point on Curve25519 must be rejected.
	lowOrder := [][]byte{
		make([]byte, 32),
		append([]byte{1}, make([]byte, 31)...),
		{0xe0, 0xeb, 0x7a, 0x7c, 0x3b, 0x41, 0xb8, 0xae, 0x16, 0x56, 0xe3, 0xfa, 0xf1, 0x9f, 0xc4, 0x6a, 0xda, 0x09, 0x8d, 0xeb, 0x9c, 0x32, 0xb1, 0xfd, 0x86, 0x62, 0x05, 0x16, 0x5f, 0x49, 0xb8, 0x00},
		{0x5f, 0x9c, 0x95, 0xbc, 0xa3, 0x50, 0x8c, 0x24, 0xb1, 0xd0, 0xb1, 0x55, 0x9c, 0x83, 0xef, 0x5b, 0x04, 0x44, 0x5c, 0xc4, 0x58, 0x1c, 0x8e, 0x86, 0xd8, 0x22, 0x4e, 0xdd, 0xd0, 0x9f, 0x11, 0x57},
	}
	for i, k := range lowOrder {
		if _, ok := ValidDeviceKey(base64.StdEncoding.EncodeToString(k)); ok {
			t.Errorf("low-order point %d accepted", i)
		}
	}
	good := pubKey(t)
	if k, ok := ValidDeviceKey(" " + good + "\n"); !ok || k != good {
		t.Fatal("valid key rejected")
	}
	sum := sha256.Sum256([]byte("x"))
	if _, ok := ValidDeviceKey(base64.StdEncoding.EncodeToString(sum[:31])); ok {
		t.Fatal("short key accepted")
	}
}
