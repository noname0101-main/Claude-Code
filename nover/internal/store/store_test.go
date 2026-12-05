package store_test

import (
	"context"
	"crypto/sha256"
	"errors"
	"net/netip"
	"sync"
	"testing"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/store"
	"github.com/noname0101-main/Claude-Code/nover/internal/testdb"
)

func h(s string) []byte { x := sha256.Sum256([]byte(s)); return x[:] }

func TestMigrateIdempotent(t *testing.T) {
	st, _ := testdb.New(t)
	v, err := st.Migrate(context.Background())
	if err != nil || v < 1 {
		t.Fatal(v, err)
	}
}

func TestUsersSessionsCodes(t *testing.T) {
	st, _ := testdb.New(t)
	ctx := context.Background()
	u, err := st.CreateUser(ctx, "a@example.com", "hash", "user")
	if err != nil {
		t.Fatal(err)
	}
	if _, err := st.CreateUser(ctx, "a@example.com", "hash", "user"); !errors.Is(err, store.ErrConflict) {
		t.Fatalf("duplicate e-mail: %v", err)
	}
	s1, err := st.CreateSession(ctx, u.ID, "app", "Windows app", h("t1"), time.Now().Add(time.Hour))
	if err != nil {
		t.Fatal(err)
	}
	s2, _ := st.CreateSession(ctx, u.ID, "app", "Pixel", h("t2"), time.Now().Add(time.Hour))
	if _, err := st.CreateSession(ctx, u.ID, "app", "x", h("t3"), time.Now().Add(-time.Second)); err != nil {
		t.Fatal(err)
	}
	got, gu, err := st.SessionByToken(ctx, h("t1"), "app", 24*time.Hour)
	if err != nil || got.ID != s1.ID || gu.Email != "a@example.com" {
		t.Fatalf("lookup: %v", err)
	}
	if _, _, err := st.SessionByToken(ctx, h("t1"), "admin", 24*time.Hour); !errors.Is(err, store.ErrNotFound) {
		t.Fatal("session usable as another kind")
	}
	if _, _, err := st.SessionByToken(ctx, h("t3"), "app", 24*time.Hour); !errors.Is(err, store.ErrNotFound) {
		t.Fatal("expired session accepted")
	}
	if _, _, err := st.SessionByToken(ctx, h("t1"), "app", time.Nanosecond); !errors.Is(err, store.ErrNotFound) {
		t.Fatal("idle session accepted")
	}
	list, _ := st.ListSessions(ctx, u.ID, "app")
	if len(list) != 2 {
		t.Fatalf("%d sessions listed", len(list))
	}
	if err := st.DeleteSessions(ctx, u.ID, s2.ID); err != nil {
		t.Fatal(err)
	}
	if _, _, err := st.SessionByToken(ctx, h("t1"), "app", time.Hour); !errors.Is(err, store.ErrNotFound) {
		t.Fatal("other session survived")
	}
	if _, _, err := st.SessionByToken(ctx, h("t2"), "app", time.Hour); err != nil {
		t.Fatal("kept session gone")
	}
	// Disabling signs out everywhere.
	if err := st.SetDisabled(ctx, u.ID, true); err != nil {
		t.Fatal(err)
	}
	if _, _, err := st.SessionByToken(ctx, h("t2"), "app", time.Hour); !errors.Is(err, store.ErrNotFound) {
		t.Fatal("disabled user still signed in")
	}
	st.SetDisabled(ctx, u.ID, false)

	// One-time codes.
	if err := st.CreateCode(ctx, u.ID, "reset_password", h("OLDCODE"), time.Hour); err != nil {
		t.Fatal(err)
	}
	st.CreateCode(ctx, u.ID, "reset_password", h("GOODCODE"), time.Hour)
	if ok, _ := st.ConsumeCode(ctx, u.ID, "reset_password", h("OLDCODE")); ok {
		t.Fatal("superseded code accepted")
	}
	if ok, _ := st.ConsumeCode(ctx, u.ID, "verify_email", h("GOODCODE")); ok {
		t.Fatal("code accepted for another purpose")
	}
	if ok, _ := st.ConsumeCode(ctx, u.ID, "reset_password", h("GOODCODE")); !ok {
		t.Fatal("good code rejected")
	}
	if ok, _ := st.ConsumeCode(ctx, u.ID, "reset_password", h("GOODCODE")); ok {
		t.Fatal("code reused")
	}
	st.CreateCode(ctx, u.ID, "reset_password", h("THIRD"), time.Hour)
	for range store.MaxCodeAttempts {
		st.ConsumeCode(ctx, u.ID, "reset_password", h("WRONG"))
	}
	if ok, _ := st.ConsumeCode(ctx, u.ID, "reset_password", h("THIRD")); ok {
		t.Fatal("code still valid after too many wrong attempts")
	}
}

func TestDevicesAndPeerSet(t *testing.T) {
	st, _ := testdb.New(t)
	ctx := context.Background()
	u, _ := st.CreateUser(ctx, "b@example.com", "hash", "user")
	v0, _ := st.PeerSetVersion(ctx)

	// The device limit holds under concurrency.
	var wg sync.WaitGroup
	var mu sync.Mutex
	created, limited := 0, 0
	for i := range 10 {
		wg.Add(1)
		go func() {
			defer wg.Done()
			_, err := st.CreateDevice(ctx, u.ID, "d", "windows", "key"+string(rune('a'+i)), 3)
			mu.Lock()
			defer mu.Unlock()
			switch {
			case err == nil:
				created++
			case errors.Is(err, store.ErrDeviceLimit):
				limited++
			default:
				t.Error(err)
			}
		}()
	}
	wg.Wait()
	if created != 3 || limited != 7 {
		t.Fatalf("created %d, limited %d", created, limited)
	}
	devs, _ := st.ListDevices(ctx, u.ID)
	if _, err := st.CreateDevice(ctx, u.ID, "d", "windows", devs[0].PublicKey, 10); !errors.Is(err, store.ErrConflict) {
		t.Fatalf("duplicate key: %v", err)
	}
	seen := map[int64]bool{}
	for _, d := range devs {
		if seen[d.IPIndex] || d.IPIndex < 2 {
			t.Fatalf("bad address index %d", d.IPIndex)
		}
		seen[d.IPIndex] = true
	}
	v1, _ := st.PeerSetVersion(ctx)
	if v1 == v0 {
		t.Fatal("peer set version unchanged after adding devices")
	}
	// No subscription: no peers, unless free access is on.
	if _, peers, _ := st.PeerSet(ctx, false, false); len(peers) != 0 {
		t.Fatalf("%d peers without subscription", len(peers))
	}
	if _, peers, _ := st.PeerSet(ctx, false, true); len(peers) != 3 {
		t.Fatalf("%d peers with free access", len(peers))
	}
	end := time.Now().Add(time.Hour)
	if err := st.SetSubscription(ctx, u.ID, "standard", "active", &end, "manual", ""); err != nil {
		t.Fatal(err)
	}
	v2, peers, _ := st.PeerSet(ctx, false, false)
	if len(peers) != 3 || v2 == v1 {
		t.Fatalf("%d peers, version %s -> %s", len(peers), v1, v2)
	}
	sub, _ := st.SubscriptionFor(ctx, u.ID)
	if !sub.Active() || sub.Plan.MaxDevices != 5 {
		t.Fatalf("subscription %+v", sub)
	}
	// Expiry removes the peers and changes the version without any write.
	past := time.Now().Add(-time.Second)
	st.SetSubscription(ctx, u.ID, "standard", "active", &past, "manual", "")
	v3, peers, _ := st.PeerSet(ctx, false, false)
	if len(peers) != 0 || v3 == v2 {
		t.Fatal("expired subscription still has peers")
	}
	if sub, _ := st.SubscriptionFor(ctx, u.ID); sub.Status != "expired" || sub.Active() {
		t.Fatalf("status %q", sub.Status)
	}
	st.SetSubscription(ctx, u.ID, "standard", "active", nil, "manual", "")
	// Disabled accounts lose their peers, also with free access.
	st.SetDisabled(ctx, u.ID, true)
	if _, peers, _ := st.PeerSet(ctx, false, false); len(peers) != 0 {
		t.Fatal("disabled account has peers")
	}
	if _, peers, _ := st.PeerSet(ctx, false, true); len(peers) != 0 {
		t.Fatal("disabled account has peers with free access")
	}
	st.SetDisabled(ctx, u.ID, false)
	if err := st.DeleteDevice(ctx, "00000000-0000-0000-0000-000000000000", devs[0].ID); !errors.Is(err, store.ErrNotFound) {
		t.Fatal("deleted another user's device")
	}
	if err := st.DeleteDevice(ctx, u.ID, devs[0].ID); err != nil {
		t.Fatal(err)
	}
	if _, peers, _ := st.PeerSet(ctx, false, false); len(peers) != 2 {
		t.Fatalf("%d peers after delete", len(peers))
	}
	// With verification required, unverified accounts have no peers.
	if _, peers, _ := st.PeerSet(ctx, true, false); len(peers) != 0 {
		t.Fatal("unverified account has peers")
	}
	if _, peers, _ := st.PeerSet(ctx, true, true); len(peers) != 0 {
		t.Fatal("unverified account has peers with free access")
	}
	st.SetEmailVerified(ctx, u.ID)
	if _, peers, _ := st.PeerSet(ctx, true, false); len(peers) != 2 {
		t.Fatal("verified account lost its peers")
	}
}

func TestServers(t *testing.T) {
	st, _ := testdb.New(t)
	ctx := context.Background()
	ip := netip.MustParseAddr("198.51.100.20")
	srv, err := st.CreateServer(ctx, store.ServerInput{ID: "dk-cph-1", CountryCode: "DK", Country: "Denmark",
		City: "Copenhagen", Endpoint: "dk1.example.net:51443", PublicKey: "pk1", ExitIPv4: &ip, AdminStatus: "active"}, h("node1"))
	if err != nil {
		t.Fatal(err)
	}
	now := time.Now()
	if srv.Online(now) || srv.Status(now) != "offline" {
		t.Fatal("server online before any heartbeat")
	}
	if err := st.RecordHeartbeat(ctx, "dk-cph-1", store.Heartbeat{Version: "1", Peers: 3, ConnectedPeers: 1, Load: 12}); err != nil {
		t.Fatal(err)
	}
	got, err := st.ServerByNodeToken(ctx, h("node1"))
	if err != nil || !got.Online(time.Now()) || *got.Load != 12 {
		t.Fatalf("after heartbeat: %+v %v", got, err)
	}
	if x, err := st.ServerByExitIP(ctx, ip); err != nil || x.ID != "dk-cph-1" {
		t.Fatal("exit IP lookup failed")
	}
	// Map position: optional, stored as given, and can be cleared.
	if got.Location != nil {
		t.Fatal("location without one being set:", got.Location)
	}
	in := store.ServerInput{ID: "dk-cph-1", CountryCode: "DK", Country: "Denmark", City: "Copenhagen",
		Endpoint: "dk1.example.net:51443", PublicKey: "pk1", ExitIPv4: &ip, AdminStatus: "active",
		Location: &store.Location{Latitude: 55.6761, Longitude: 12.5683}}
	if x, err := st.UpdateServer(ctx, in); err != nil || x.Location == nil || *x.Location != *in.Location {
		t.Fatalf("location not stored: %+v %v", x.Location, err)
	}
	in.Location = &store.Location{Latitude: 91, Longitude: 0}
	if _, err := st.UpdateServer(ctx, in); err == nil {
		t.Fatal("latitude 91 accepted")
	}
	in.Location = nil
	if x, err := st.UpdateServer(ctx, in); err != nil || x.Location != nil {
		t.Fatalf("location not cleared: %+v %v", x.Location, err)
	}
	u, _ := st.CreateUser(ctx, "c@example.com", "hash", "user")
	if err := st.SetFavorite(ctx, u.ID, "dk-cph-1", true); err != nil {
		t.Fatal(err)
	}
	if err := st.SetFavorite(ctx, u.ID, "dk-cph-1", true); err != nil {
		t.Fatal("repeated favourite failed")
	}
	if err := st.SetFavorite(ctx, u.ID, "nope", true); !errors.Is(err, store.ErrNotFound) {
		t.Fatalf("favourite of unknown server: %v", err)
	}
	fav, _ := st.Favorites(ctx, u.ID)
	if !fav["dk-cph-1"] {
		t.Fatal("favourite missing")
	}
	if _, err := st.CreateServer(ctx, store.ServerInput{ID: "Bad ID", CountryCode: "DK", Country: "x", City: "x",
		Endpoint: "x:1", PublicKey: "pk2", AdminStatus: "active"}, h("node2")); err == nil {
		t.Fatal("invalid server id accepted")
	}
	o, err := st.Overview(ctx)
	if err != nil || o.Servers != 1 || o.ServersOnline != 1 || o.ConnectedPeers != 1 || o.Users != 1 {
		t.Fatalf("overview %+v %v", o, err)
	}
}

func TestAddressPools(t *testing.T) {
	p := store.DefaultPools
	for _, c := range []struct {
		idx    int64
		v4, v6 string
	}{
		{2, "10.64.0.2", "fd6e:6f76:6572::2"},
		{256, "10.64.1.0", "fd6e:6f76:6572::100"},
		{70000, "10.65.17.112", "fd6e:6f76:6572::1:1170"},
	} {
		a4, a6 := p.Addrs(c.idx)
		if a4.String() != c.v4 || a6.String() != c.v6 {
			t.Errorf("index %d: %s %s", c.idx, a4, a6)
		}
	}
	if p.Capacity() != 4194302 {
		t.Fatal(p.Capacity())
	}
}

func TestPruneKeepsActiveSessions(t *testing.T) {
	st, _ := testdb.New(t)
	ctx := context.Background()
	u, _ := st.CreateUser(ctx, "p@example.com", "hash", "user")
	if _, err := st.CreateSession(ctx, u.ID, "app", "x", h("tok"), time.Now().Add(time.Hour)); err != nil {
		t.Fatal(err)
	}
	if err := st.PruneExpired(ctx, 0); err == nil {
		t.Fatal("prune with zero idle accepted")
	}
	if err := st.PruneExpired(ctx, 90*24*time.Hour); err != nil {
		t.Fatal(err)
	}
	if l, _ := st.ListSessions(ctx, u.ID, "app"); len(l) != 1 {
		t.Fatal("active session pruned")
	}
}
