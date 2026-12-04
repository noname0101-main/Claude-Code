package core

import (
	"net/netip"
	"runtime"
	"sync"
	"testing"
	"time"
)

// extraClient starts another client device on tp's network.
func extraClient(t *testing.T, tp *testPair, addr string) (*Device, *memTUN, PrivateKey) {
	t.Helper()
	priv, err := GeneratePrivateKey()
	if err != nil {
		t.Fatal(err)
	}
	tun := newMemTUN()
	d, err := NewDevice(Config{Role: RoleClient, PrivateKey: priv, TUN: tun, Bind: tp.net.bind(addr),
		Logger: testLogger(t).With("dev", addr), Workers: 2})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := d.AddPeer(PeerConfig{PublicKey: tp.srvPriv.PublicKey(), Endpoint: tp.srvAddr, PersistentKeepalive: 25 * time.Second}); err != nil {
		t.Fatal(err)
	}
	if err := d.Start(); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { d.Close() })
	return d, tun, priv
}

func clientA(tp *testPair) PeerConfig {
	return PeerConfig{Name: "client", PublicKey: tp.cliPriv.PublicKey(),
		AllowedIPs: []netip.Prefix{netip.PrefixFrom(tp.clientIP4, 32), netip.PrefixFrom(tp.clientIP6, 128)}}
}

func TestSetPeersAtRuntime(t *testing.T) {
	tp := newTestPair(t, nil)
	tp.start(t)
	pktA := ipv4Packet(tp.clientIP4, internet4, 100, 0xa1)
	tp.cliTUN.in <- pktA
	expectPacket(t, tp.srvTUN.out, pktA, 3*time.Second)
	hsA := tp.srvPeer.lastHandshake.Load()

	ipB := netip.MustParseAddr("10.77.0.3")
	_, tunB, privB := extraClient(t, tp, "203.0.113.9:40001")
	pktB := ipv4Packet(ipB, internet4, 100, 0xb1)
	tunB.in <- pktB
	expectNoPacket(t, tp.srvTUN.out, 300*time.Millisecond) // B is not registered yet

	peerB := PeerConfig{Name: "b", PublicKey: privB.PublicKey(), AllowedIPs: []netip.Prefix{netip.PrefixFrom(ipB, 32)}}
	added, removed, err := tp.srv.SetPeers([]PeerConfig{clientA(tp), peerB})
	if err != nil || added != 1 || removed != 0 {
		t.Fatalf("SetPeers: added %d removed %d err %v", added, removed, err)
	}
	// A keeps its peer object and session: no new handshake needed.
	if tp.srv.peerByKey(tp.cliPriv.PublicKey()) != tp.srvPeer || tp.srvPeer.lastHandshake.Load() != hsA {
		t.Fatal("unchanged peer A was replaced")
	}
	pktA2 := ipv4Packet(tp.clientIP4, internet4, 200, 0xa2)
	tp.cliTUN.in <- pktA2
	expectPacket(t, tp.srvTUN.out, pktA2, 3*time.Second)
	// B connects now (its client retries the handshake).
	waitFor(t, 15*time.Second, "B connected", func() bool {
		tunB.in <- pktB
		select {
		case got := <-tp.srvTUN.out:
			return string(got) == string(pktB)
		case <-time.After(200 * time.Millisecond):
			return false
		}
	})
	time.Sleep(300 * time.Millisecond) // retried copies of pktB may still arrive
	for len(tp.srvTUN.out) > 0 {
		<-tp.srvTUN.out
	}
	back := ipv4Packet(internet4, ipB, 50, 0xb2)
	tp.srvTUN.in <- back
	expectPacket(t, tunB.out, back, 3*time.Second)

	// Remove A: its traffic stops in both directions, B is unaffected.
	if _, removed, err := tp.srv.SetPeers([]PeerConfig{peerB}); err != nil || removed != 1 {
		t.Fatalf("remove A: removed %d err %v", removed, err)
	}
	tp.cliTUN.in <- ipv4Packet(tp.clientIP4, internet4, 100, 0xa3)
	expectNoPacket(t, tp.srvTUN.out, 300*time.Millisecond)
	tp.srvTUN.in <- ipv4Packet(internet4, tp.clientIP4, 100, 0xa4)
	expectNoPacket(t, tp.cliTUN.out, 300*time.Millisecond)
	pktB2 := ipv4Packet(ipB, internet4, 100, 0xb3)
	tunB.in <- pktB2
	expectPacket(t, tp.srvTUN.out, pktB2, 3*time.Second)
	if tp.srvPeer.current.Load() != nil || tp.srvPeer.active.Load() && !tp.srvPeer.removed.Load() {
		t.Fatal("removed peer kept its session")
	}

	// A changed peer (new allowed IPs) is replaced.
	b2 := peerB
	b2.AllowedIPs = []netip.Prefix{netip.MustParsePrefix("10.77.0.3/32"), netip.MustParsePrefix("fd77::3/128")}
	if added, removed, err := tp.srv.SetPeers([]PeerConfig{b2}); err != nil || added != 1 || removed != 1 {
		t.Fatalf("replace B: %d %d %v", added, removed, err)
	}
	if st := tp.srv.Stats(); st.Peers != 1 {
		t.Fatalf("stats: %+v", st)
	}
}

func TestSetPeersRejectsConflicts(t *testing.T) {
	tp := newTestPair(t, nil)
	tp.start(t)
	k1, _ := GeneratePrivateKey()
	k2, _ := GeneratePrivateKey()
	same := []netip.Prefix{netip.MustParsePrefix("10.77.0.9/32")}
	bad := [][]PeerConfig{
		{clientA(tp), {PublicKey: k1.PublicKey(), AllowedIPs: same}, {PublicKey: k2.PublicKey(), AllowedIPs: same}},
		{clientA(tp), {PublicKey: k1.PublicKey(), AllowedIPs: []netip.Prefix{netip.PrefixFrom(tp.clientIP4, 32)}}},
		{clientA(tp), clientA(tp)},
		{{PublicKey: tp.srvPriv.PublicKey(), AllowedIPs: same}},
		{{PublicKey: k1.PublicKey()}},
	}
	for i, peers := range bad {
		if _, _, err := tp.srv.SetPeers(peers); err == nil {
			t.Errorf("case %d accepted", i)
		}
		if st := tp.srv.Stats(); st.Peers != 1 || tp.srv.peerByKey(tp.cliPriv.PublicKey()) != tp.srvPeer {
			t.Fatalf("case %d changed the peer set", i)
		}
	}
	if _, err := tp.cli.AddPeer(PeerConfig{PublicKey: k1.PublicKey(), Endpoint: tp.srvAddr}); err == nil {
		t.Fatal("client accepted a second peer after Start")
	}
}

// TestPeerChurnUnderTraffic adds and removes a peer while another peer
// moves traffic, to catch races between removal and the packet path.
func TestPeerChurnUnderTraffic(t *testing.T) {
	tp := newTestPair(t, nil)
	tp.start(t)
	first := ipv4Packet(tp.clientIP4, internet4, 64, 1)
	tp.cliTUN.in <- first
	expectPacket(t, tp.srvTUN.out, first, 3*time.Second)

	ipB := netip.MustParseAddr("10.77.0.3")
	_, tunB, privB := extraClient(t, tp, "203.0.113.9:40001")
	peerB := PeerConfig{PublicKey: privB.PublicKey(), AllowedIPs: []netip.Prefix{netip.PrefixFrom(ipB, 32)}}

	stop := make(chan struct{})      // stops the traffic generator
	stopDrain := make(chan struct{}) // stops draining the outputs
	var gen, drains sync.WaitGroup
	gen.Add(1)
	go func() { // traffic from both clients and towards them
		defer gen.Done()
		for i := 0; ; i++ {
			select {
			case <-stop:
				return
			default:
			}
			tp.cliTUN.in <- ipv4Packet(tp.clientIP4, internet4, 512, byte(i))
			tunB.in <- ipv4Packet(ipB, internet4, 512, byte(i))
			tp.srvTUN.in <- ipv4Packet(internet4, ipB, 512, byte(i))
			tp.srvTUN.in <- ipv4Packet(internet4, tp.clientIP4, 512, byte(i))
		}
	}()
	last := ipv4Packet(tp.clientIP4, internet4, 64, 0xee)
	sawLast := make(chan struct{}, 1)
	for _, ch := range []chan []byte{tp.srvTUN.out, tunB.out, tp.cliTUN.out} {
		drains.Add(1)
		go func() {
			defer drains.Done()
			for {
				select {
				case <-stopDrain:
					return
				case p := <-ch:
					if string(p) == string(last) {
						select {
						case sawLast <- struct{}{}:
						default:
						}
					}
				}
			}
		}()
	}
	for i := range 200 {
		if _, err := tp.srv.AddPeer(peerB); err != nil {
			t.Fatal(i, err)
		}
		time.Sleep(time.Duration(i%5) * time.Millisecond)
		if !tp.srv.RemovePeer(peerB.PublicKey) {
			t.Fatal("remove failed")
		}
	}
	close(stop)
	gen.Wait()
	// Peer A still works once the backlog has drained.
	waitFor(t, 5*time.Second, "A still delivers", func() bool {
		tp.cliTUN.in <- last
		select {
		case <-sawLast:
			return true
		case <-time.After(100 * time.Millisecond):
			return false
		}
	})
	close(stopDrain)
	drains.Wait()
}

func TestIdlePeersStartNoGoroutines(t *testing.T) {
	tp := newTestPair(t, nil)
	tp.start(t)
	before := runtime.NumGoroutine()
	peers := []PeerConfig{clientA(tp)}
	for i := range 2000 {
		k, _ := GeneratePrivateKey()
		ip := netip.AddrFrom4([4]byte{10, 78, byte(i >> 8), byte(i)})
		peers = append(peers, PeerConfig{PublicKey: k.PublicKey(), AllowedIPs: []netip.Prefix{netip.PrefixFrom(ip, 32)}})
	}
	if added, _, err := tp.srv.SetPeers(peers); err != nil || added != 2000 {
		t.Fatal(added, err)
	}
	if grew := runtime.NumGoroutine() - before; grew > 10 {
		t.Fatalf("2000 idle peers started %d goroutines", grew)
	}
	// Traffic for the connected peer still flows.
	p := ipv4Packet(tp.clientIP4, internet4, 64, 7)
	tp.cliTUN.in <- p
	expectPacket(t, tp.srvTUN.out, p, 3*time.Second)
	if st := tp.srv.Stats(); st.Peers != 2001 || st.ActivePeers != 1 || st.ConnectedPeers != 1 {
		t.Fatalf("stats %+v", st)
	}
}
