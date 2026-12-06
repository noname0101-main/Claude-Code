package daemon

import (
	"bufio"
	"context"
	"encoding/json"
	"net"
	"net/http/httptest"
	"net/netip"
	"path/filepath"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/api"
	"github.com/noname0101-main/Claude-Code/nover/internal/core"
	"github.com/noname0101-main/Claude-Code/nover/internal/secret"
	"github.com/noname0101-main/Claude-Code/nover/internal/store"
	"github.com/noname0101-main/Claude-Code/nover/internal/testdb"
)

// fakeSession simulates a tunnel.
type fakeSession struct {
	mu        sync.Mutex
	cfg       SessionConfig
	connected bool
	hs        time.Time
	closed    bool
}

func (f *fakeSession) Snapshot() SessionStats {
	f.mu.Lock()
	defer f.mu.Unlock()
	return SessionStats{Connected: f.connected, LastHandshake: f.hs, RxBytes: 10, TxBytes: 20}
}
func (f *fakeSession) Maintain() {}
func (f *fakeSession) KillSwitch() bool {
	f.mu.Lock()
	defer f.mu.Unlock()
	return f.cfg.KillSwitch && !f.closed
}
func (f *fakeSession) SplitApps() int { return len(f.cfg.SplitApps) }
func (f *fakeSession) Close() error   { f.mu.Lock(); f.closed = true; f.mu.Unlock(); return nil }
func (f *fakeSession) isClosed() bool { f.mu.Lock(); defer f.mu.Unlock(); return f.closed }
func (f *fakeSession) set(connected bool) {
	f.mu.Lock()
	f.connected = connected
	if connected {
		f.hs = time.Now()
	}
	f.mu.Unlock()
}

type env struct {
	t         *testing.T
	st        *store.Store
	d         *Daemon
	sessions  chan *fakeSession
	checkOK   atomic.Bool
	checks    atomic.Int32
	statePath string
	apiURL    string
	conn      net.Conn
	rd        *bufio.Reader
	events    chan map[string]any
	replies   chan map[string]any
	nextID    int
	giveUp    time.Duration // reconnecting -> error
}

func newEnv(t *testing.T) *env { return newEnvGiveUp(t, 500*time.Millisecond) }

func newEnvGiveUp(t *testing.T, giveUp time.Duration) *env {
	st, _ := testdb.New(t)
	a := api.New(api.Config{Environment: "development", PublicURL: "http://127.0.0.1:1", AllowRegistration: true, TrialDays: 7, Version: "t", DefaultDNS: []string{"10.64.0.1"}}, st)
	hs := httptest.NewServer(a.Handler())
	t.Cleanup(func() { hs.Close(); a.Close() })
	ctx := context.Background()
	tok, hash, _ := secret.NewToken(secret.NodePrefix)
	k, _ := core.GeneratePrivateKey()
	exit := netip.MustParseAddr("203.0.113.7")
	if _, err := st.CreateServer(ctx, store.ServerInput{ID: "dk-cph-1", CountryCode: "DK", Country: "Denmark", City: "Copenhagen",
		Endpoint: "127.0.0.1:51443", PublicKey: k.PublicKey().String(), ExitIPv4: &exit, AdminStatus: "active"}, hash); err != nil {
		t.Fatal(err)
	}
	st.RecordHeartbeat(ctx, "dk-cph-1", store.Heartbeat{Load: 10})
	_ = tok
	e := &env{t: t, st: st, sessions: make(chan *fakeSession, 10), apiURL: hs.URL,
		statePath: filepath.Join(t.TempDir(), "state.json"), giveUp: giveUp}
	e.checkOK.Store(true)
	e.start()
	return e
}

func (e *env) start() {
	t := e.t
	d, err := New(Options{StatePath: e.statePath, Version: "test", DefaultAPIBase: e.apiURL, Environment: "development",
		Interface: "nover0", Platform: "linux", DeviceName: "test-pc",
		OpenSession: func(c SessionConfig) (Session, error) {
			s := &fakeSession{cfg: c}
			e.sessions <- s
			return s, nil
		},
		Check: func(ctx context.Context, url string) (CheckResult, error) {
			e.checks.Add(1)
			if !e.checkOK.Load() {
				return CheckResult{IP: "198.51.100.1", Nover: false}, nil
			}
			return CheckResult{IP: "203.0.113.7", Nover: true, ServerID: "dk-cph-1"}, nil
		},
		Probe: func(context.Context, core.PrivateKey, core.PublicKey, netip.AddrPort) (time.Duration, error) {
			return 12 * time.Millisecond, nil
		},
		HandshakeTimeout: 2 * time.Second, CheckAttempts: 2, CheckInterval: 50 * time.Millisecond,
		ReconnectGiveUp: e.giveUp, Tick: 20 * time.Millisecond})
	if err != nil {
		t.Fatal(err)
	}
	e.d = d
	d.Start()
	sock := filepath.Join(t.TempDir(), "d.sock")
	ln, err := net.Listen("unix", sock)
	if err != nil {
		t.Fatal(err)
	}
	go d.Serve(ln)
	c, err := net.Dial("unix", sock)
	if err != nil {
		t.Fatal(err)
	}
	e.conn, e.rd = c, bufio.NewReader(c)
	e.events, e.replies = make(chan map[string]any, 1000), make(chan map[string]any, 100)
	go func() {
		for {
			line, err := e.rd.ReadBytes('\n')
			if err != nil {
				return
			}
			var m map[string]any
			json.Unmarshal(line, &m)
			if _, ok := m["event"]; ok {
				e.events <- m
			} else {
				e.replies <- m
			}
		}
	}()
	t.Cleanup(func() { c.Close(); ln.Close(); d.Close() })
}

// held reads the persisted kill switch hold under the daemon's lock.
func (e *env) held() bool {
	e.d.mu.Lock()
	defer e.d.mu.Unlock()
	return e.d.st.KillSwitchHeld
}

func (e *env) session() *fakeSession {
	e.t.Helper()
	select {
	case s := <-e.sessions:
		return s
	case <-time.After(10 * time.Second):
		e.t.Fatal("no tunnel session was opened")
	}
	return nil
}

func (e *env) mustCall(method string, params any) map[string]any {
	e.t.Helper()
	r, er := e.call(method, params)
	if er != nil {
		e.t.Fatalf("%s: %v", method, er)
	}
	return r
}

func (e *env) call(method string, params any) (map[string]any, map[string]any) {
	e.t.Helper()
	e.nextID++
	b, _ := json.Marshal(map[string]any{"id": e.nextID, "method": method, "params": params})
	e.conn.Write(append(b, '\n'))
	select {
	case r := <-e.replies:
		if r["id"].(float64) != float64(e.nextID) {
			e.t.Fatalf("reply id %v", r["id"])
		}
		res, _ := r["result"].(map[string]any)
		er, _ := r["error"].(map[string]any)
		return res, er
	case <-time.After(20 * time.Second):
		e.t.Fatalf("%s: no reply", method)
	}
	return nil, nil
}

// waitState waits for a state event; it fails if a protected state is
// seen before the check ran.
func (e *env) waitState(want string) map[string]any {
	e.t.Helper()
	deadline := time.After(10 * time.Second)
	for {
		select {
		case ev := <-e.events:
			if ev["event"] != "state" {
				continue
			}
			s := ev["data"].(map[string]any)
			if s["protected"] == true && (s["state"] != "connected" || e.checks.Load() == 0) {
				e.t.Fatalf("protected without verification: %v", s)
			}
			if s["state"] == want {
				return s
			}
		case <-deadline:
			e.t.Fatalf("state %s not reached", want)
		}
	}
}

func TestLoginConnectVerifyDisconnect(t *testing.T) {
	e := newEnv(t)
	if r, _ := e.call("hello", map[string]any{"client": "test"}); r["environment"] != "development" {
		t.Fatal(r)
	}
	e.call("subscribe", nil)
	if _, er := e.call("connect", map[string]any{}); er["code"] != "not_logged_in" {
		t.Fatal("connect while signed out:", er)
	}
	acct, er := e.call("register", map[string]any{"email": "user@example.com", "password": "a long password"})
	if er != nil {
		t.Fatal(er)
	}
	dev, _ := acct["device"].(map[string]any)
	if dev == nil || dev["name"] != "test-pc" || dev["platform"] != "linux" {
		t.Fatal("device not registered:", acct)
	}
	// The private key never leaves noverd: only the public key is on the API.
	u, _ := e.st.UserByEmail(context.Background(), "user@example.com")
	devs, _ := e.st.ListDevices(context.Background(), u.ID)
	e.d.mu.Lock()
	pub := e.d.priv.PublicKey().String()
	e.d.mu.Unlock()
	if len(devs) != 1 || devs[0].PublicKey != pub {
		t.Fatal("device key mismatch")
	}

	srvs, _ := e.call("servers", map[string]any{"refresh": true})
	if list := srvs["servers"].([]any); len(list) != 1 {
		t.Fatal(srvs)
	}
	if _, er := e.call("connect", map[string]any{"server_id": ""}); er != nil {
		t.Fatal(er)
	}
	sess := e.session()
	if sess.cfg.Addresses[0].String() != "10.64.0.2/32" || len(sess.cfg.Routes) != 2 || !sess.cfg.KillSwitch {
		t.Fatalf("session config %+v", sess.cfg)
	}
	// Not protected until the handshake and the check both pass.
	time.Sleep(100 * time.Millisecond)
	if s := e.d.Status(); s.State != StConnecting || s.Protected || !s.KillSwitchActive {
		t.Fatalf("state before handshake: %+v", s)
	}
	sess.set(true)
	s := e.waitState("connected")
	if s["protected"] != true || s["exit_ip"] != "203.0.113.7" || s["since"] == nil || s["tunnel_ipv4"] != "10.64.0.2" {
		t.Fatal(s)
	}
	if _, er := e.call("connect", map[string]any{"server_id": "nope"}); er["code"] != "not_found" {
		t.Fatal(er)
	}

	e.call("disconnect", nil)
	e.waitState("disconnected")
	if !sess.isClosed() {
		t.Fatal("session not closed")
	}
}

func TestVerificationFailureIsNotProtected(t *testing.T) {
	e := newEnv(t)
	e.call("subscribe", nil)
	e.mustCall("register", map[string]any{"email": "v@example.com", "password": "a long password"})
	e.checkOK.Store(false)
	e.mustCall("connect", map[string]any{"server_id": "dk-cph-1"})
	sess := e.session()
	sess.set(true)
	s := e.waitState("error")
	if s["protected"] != false || s["error"].(map[string]any)["code"] != "verification_failed" {
		t.Fatal(s)
	}
	time.Sleep(50 * time.Millisecond)
	if !sess.isClosed() {
		t.Fatal("failed session left up (no kill switch hold)")
	}
	if e.checks.Load() != 2 {
		t.Fatal("check attempts:", e.checks.Load())
	}
}

func TestDropReconnectAndKillSwitchHold(t *testing.T) {
	// noverd sends each client only the latest state, so a reconnecting
	// phase shorter than a scheduling stall of the test process can reach
	// the client as "error" directly. Give it room (seen on a busy Windows
	// runner with 500 ms).
	e := newEnvGiveUp(t, 3*time.Second)
	e.call("subscribe", nil)
	e.mustCall("register", map[string]any{"email": "k@example.com", "password": "a long password"})
	e.mustCall("connect", map[string]any{"server_id": "dk-cph-1"})
	sess := e.session()
	sess.set(true)
	e.waitState("connected")

	// The tunnel drops, then recovers: reconnecting, re-verified, connected.
	sess.set(false)
	e.waitState("reconnecting")
	before := e.checks.Load()
	sess.set(true)
	e.waitState("connected")
	if e.checks.Load() <= before {
		t.Fatal("reconnect was not re-verified")
	}

	// It drops for good: error, but the kill switch keeps blocking.
	sess.set(false)
	e.waitState("reconnecting")
	s := e.waitState("error")
	if s["kill_switch_active"] != true || sess.isClosed() {
		t.Fatal("kill switch released after an unexpected drop:", s)
	}
	if !e.held() {
		t.Fatal("hold not persisted")
	}
	// Only disconnect releases it.
	e.call("disconnect", nil)
	e.waitState("disconnected")
	if !sess.isClosed() || e.held() {
		t.Fatal("disconnect did not release the kill switch")
	}
}

func TestStatePersistsAndLogout(t *testing.T) {
	e := newEnv(t)
	e.mustCall("register", map[string]any{"email": "p@example.com", "password": "a long password"})
	e.d.mu.Lock()
	id := e.d.st.DeviceID
	e.d.mu.Unlock()
	// The state file holds the session and key; a restarted daemon is
	// still signed in with the same device.
	e.d.Close()
	e.conn.Close()
	e.start()
	if s, _ := e.call("status", nil); s["logged_in"] != true {
		t.Fatal("not signed in after restart")
	}
	acct, _ := e.call("account", nil)
	if acct["device"].(map[string]any)["id"] != id {
		t.Fatal("device changed after restart")
	}
	// Settings validation.
	if _, er := e.call("settings_set", map[string]any{"dns": "custom", "custom_dns": []string{"not-an-ip"}}); er["code"] != "bad_request" {
		t.Fatal(er)
	}
	set, _ := e.call("settings_set", map[string]any{"dns": "custom", "custom_dns": []string{"9.9.9.9"}, "kill_switch": false})
	if set["dns"] != "custom" || set["kill_switch"] != false {
		t.Fatal(set)
	}
	if _, er := e.call("logout", nil); er != nil {
		t.Fatal(er)
	}
	u, _ := e.st.UserByEmail(context.Background(), "p@example.com")
	if n, _ := e.st.CountDevices(context.Background(), u.ID); n != 0 {
		t.Fatal("device not removed at logout")
	}
	if s, _ := e.call("status", nil); s["logged_in"] != false {
		t.Fatal("still signed in")
	}
}

func TestValidAPIBase(t *testing.T) {
	for _, ok := range []string{"https://api.nover.example", "http://127.0.0.1:8080", "http://10.0.0.5:8080"} {
		if validAPIBase(ok) != nil {
			t.Error("rejected", ok)
		}
	}
	for _, bad := range []string{"http://api.nover.example", "ftp://x", "https://u:p@x", "https://x/path", "x"} {
		if validAPIBase(bad) == nil {
			t.Error("accepted", bad)
		}
	}
}
