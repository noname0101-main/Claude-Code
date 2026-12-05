package node

import (
	"context"
	"encoding/base64"
	"net/http/httptest"
	"net/netip"
	"sync"
	"testing"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/api"
	"github.com/noname0101-main/Claude-Code/nover/internal/core"
	"github.com/noname0101-main/Claude-Code/nover/internal/secret"
	"github.com/noname0101-main/Claude-Code/nover/internal/store"
	"github.com/noname0101-main/Claude-Code/nover/internal/testdb"
)

var pools = []netip.Prefix{netip.MustParsePrefix("10.64.0.0/10"), netip.MustParsePrefix("fd6e:6f76:6572::/64")}

func key(t *testing.T) core.PublicKey {
	k, err := core.GeneratePrivateKey()
	if err != nil {
		t.Fatal(err)
	}
	return k.PublicKey()
}

func TestValidate(t *testing.T) {
	good, other, static := key(t), key(t), key(t)
	lowOrder := base64.StdEncoding.EncodeToString(append([]byte{1}, make([]byte, 31)...))
	st := []core.PeerConfig{{PublicKey: static, AllowedIPs: []netip.Prefix{netip.MustParsePrefix("10.64.0.9/32")}}}
	list := []apiPeer{
		{good.String(), []string{"10.64.0.2/32", "fd6e:6f76:6572::2/128"}},
		{good.String(), []string{"10.64.0.3/32"}},                           // duplicate key
		{other.String(), []string{"10.64.0.2/32"}},                          // duplicate address
		{other.String(), []string{"10.64.0.0/24"}},                          // not a host route
		{other.String(), []string{"192.168.1.5/32"}},                        // outside the pools
		{other.String(), []string{"10.64.0.1/32"}},                          // the node's own address
		{lowOrder, []string{"10.64.0.4/32"}},                                // unusable key
		{"garbage", []string{"10.64.0.5/32"}},                               // bad key
		{static.String(), []string{"10.64.0.6/32"}},                         // collides with a static peer
		{key(t).String(), []string{"10.64.0.9/32"}},                         // static peer's address
		{key(t).String(), nil},                                              // no address
		{other.String(), []string{"10.64.0.7/32", "fd6e:6f76:6572::7/128"}}, // fine
	}
	out, skipped := Validate(list, pools, st)
	if len(out) != 3 || skipped != 10 {
		t.Fatalf("got %d peers, %d skipped", len(out), skipped)
	}
	if out[0].PublicKey != static || out[1].PublicKey != good || out[2].PublicKey != other {
		t.Fatal("wrong peers kept")
	}
}

// fakeDevice records SetPeers calls.
type fakeDevice struct {
	mu    sync.Mutex
	peers []core.PeerConfig
	calls int
}

func (f *fakeDevice) SetPeers(p []core.PeerConfig) (int, int, error) {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.calls++
	added := len(p) - len(f.peers)
	f.peers = p
	return max(added, 0), 0, nil
}

func (f *fakeDevice) Stats() core.Stats {
	f.mu.Lock()
	defer f.mu.Unlock()
	return core.Stats{Peers: len(f.peers), ActivePeers: 1, ConnectedPeers: 1, RxBytes: 100, TxBytes: 200}
}

func TestSyncAndHeartbeatAgainstAPI(t *testing.T) {
	st, _ := testdb.New(t)
	ctx := context.Background()
	a := api.New(api.Config{Environment: "development", PublicURL: "http://127.0.0.1", Version: "t"}, st)
	defer a.Close()
	hs := httptest.NewServer(a.Handler())
	defer hs.Close()
	tok, hash, _ := secret.NewToken(secret.NodePrefix)
	exit := netip.MustParseAddr("203.0.113.1")
	if _, err := st.CreateServer(ctx, store.ServerInput{ID: "dk-cph-1", CountryCode: "DK", Country: "Denmark", City: "Copenhagen",
		Endpoint: "x.example:51443", PublicKey: key(t).String(), ExitIPv4: &exit, AdminStatus: "active"}, hash); err != nil {
		t.Fatal(err)
	}
	u, _ := st.CreateUser(ctx, "n@example.com", "h", "user")
	st.SetSubscription(ctx, u.ID, "standard", "active", nil, "manual", "")
	k1 := key(t)
	if _, err := st.CreateDevice(ctx, u.ID, "a", "linux", k1.String(), 5); err != nil {
		t.Fatal(err)
	}

	dev := &fakeDevice{}
	n, err := New(Options{APIURL: hs.URL, Token: tok, Pools: pools, Version: "test", Client: hs.Client(),
		CPU: func() (int, bool) { return 42, true }}, dev)
	if err != nil {
		t.Fatal(err)
	}
	if err := n.SyncOnce(ctx); err != nil {
		t.Fatal(err)
	}
	if len(dev.peers) != 1 || dev.peers[0].PublicKey != k1 || dev.peers[0].AllowedIPs[0].String() != "10.64.0.2/32" {
		t.Fatalf("%+v", dev.peers)
	}
	// Unchanged: 304, nothing applied.
	if err := n.SyncOnce(ctx); err != nil || dev.calls != 1 {
		t.Fatal("re-applied an unchanged peer set", err, dev.calls)
	}
	// A new device shows up at the next sync.
	k2 := key(t)
	st.CreateDevice(ctx, u.ID, "b", "android", k2.String(), 5)
	if err := n.SyncOnce(ctx); err != nil || len(dev.peers) != 2 {
		t.Fatal("new device not synced", err, len(dev.peers))
	}
	// Cancelling the subscription removes the peers.
	st.SetSubscription(ctx, u.ID, "standard", "canceled", nil, "manual", "")
	if err := n.SyncOnce(ctx); err != nil || len(dev.peers) != 0 {
		t.Fatal("canceled subscription still has peers", err, len(dev.peers))
	}

	if err := n.Heartbeat(ctx); err != nil {
		t.Fatal(err)
	}
	srv, _ := st.ServerByID(ctx, "dk-cph-1")
	if !srv.Online(time.Now()) || *srv.Load != 42 || *srv.ConnectedPeers != 1 || *srv.TxBytes != 200 {
		t.Fatalf("heartbeat not stored: %+v", srv)
	}

	// A rotated token: sync fails and the current peers stay.
	st.SetSubscription(ctx, u.ID, "standard", "active", nil, "manual", "")
	n.SyncOnce(ctx)
	_, h2, _ := secret.NewToken(secret.NodePrefix)
	st.SetServerToken(ctx, "dk-cph-1", h2)
	if err := n.SyncOnce(ctx); err == nil {
		t.Fatal("sync with a revoked token succeeded")
	}
	if len(dev.peers) != 2 {
		t.Fatal("peers dropped after a failed sync")
	}
}

func TestNewRejectsPlainHTTP(t *testing.T) {
	if _, err := New(Options{APIURL: "http://api.example.com", Token: "nvn_x", Pools: pools}, &fakeDevice{}); err == nil {
		t.Fatal("plain http accepted")
	}
	if _, err := New(Options{APIURL: "https://api.example.com", Token: "nvn_x"}, &fakeDevice{}); err == nil {
		t.Fatal("missing pools accepted")
	}
}

func TestCPUSampler(t *testing.T) {
	s := newCPUSampler()
	if _, ok := s(); ok {
		t.Fatal("first sample should have no interval")
	}
	time.Sleep(50 * time.Millisecond)
	if v, ok := s(); ok && (v < 0 || v > 100) {
		t.Fatal(v)
	}
}
