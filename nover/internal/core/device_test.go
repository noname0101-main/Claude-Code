package core

import (
	"crypto/rand"
	"net/netip"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

var (
	internet4 = netip.MustParseAddr("93.184.216.34")
	internet6 = netip.MustParseAddr("2606:2800:220:1::1")
)

func TestTunnelEndToEnd(t *testing.T) {
	tp := newTestPair(t, nil)
	tp.start(t)

	// Client -> server (IPv4 and IPv6), sent before the handshake finished:
	// staged packets must be delivered once the session is up.
	out4 := ipv4Packet(tp.clientIP4, internet4, 100, 0xaa)
	tp.cliTUN.in <- out4
	expectPacket(t, tp.srvTUN.out, out4, 3*time.Second)
	out6 := ipv6Packet(tp.clientIP6, internet6, 1300, 0xbb)
	tp.cliTUN.in <- out6
	expectPacket(t, tp.srvTUN.out, out6, 3*time.Second)

	// Server -> client (routed by destination address).
	back4 := ipv4Packet(internet4, tp.clientIP4, 1392, 0xcc)
	tp.srvTUN.in <- back4
	expectPacket(t, tp.cliTUN.out, back4, 3*time.Second)
	back6 := ipv6Packet(internet6, tp.clientIP6, 10, 0xdd)
	tp.srvTUN.in <- back6
	expectPacket(t, tp.cliTUN.out, back6, 3*time.Second)

	// Unroutable destination on the server is dropped.
	tp.srvTUN.in <- ipv4Packet(internet4, netip.MustParseAddr("10.77.0.99"), 10, 1)
	expectNoPacket(t, tp.cliTUN.out, 100*time.Millisecond)

	st := tp.srv.Status()
	if len(st.Peers) != 1 || !st.Peers[0].Connected || st.Peers[0].Endpoint != tp.cliAddr.String() {
		t.Fatalf("unexpected server status: %+v", st)
	}
	cst := tp.cli.Status()
	if !cst.Peers[0].Connected || cst.Peers[0].RxPackets == 0 || cst.Peers[0].TxPackets == 0 {
		t.Fatalf("unexpected client status: %+v", cst)
	}
}

func sendSeq(tp *testPair, n int) {
	for i := range n {
		p := ipv4Packet(tp.clientIP4, internet4, 64, byte(i))
		p[28] = byte(i >> 8)
		p[29] = byte(i)
		tp.cliTUN.in <- p
	}
}

func TestManyPacketsInOrder(t *testing.T) {
	tp := newTestPair(t, nil)
	tp.start(t)
	tp.cliTUN.in <- ipv4Packet(tp.clientIP4, internet4, 20, 0)
	<-tp.srvTUN.out
	waitFor(t, 3*time.Second, "client session", func() bool { return tp.cliPeer.current.Load() != nil })
	const n = 3000
	go sendSeq(tp, n)
	last := -1
	for i := 0; i < n; i++ {
		select {
		case p := <-tp.srvTUN.out:
			seq := int(p[28])<<8 | int(p[29])
			if seq <= last {
				t.Fatalf("reordered: %d after %d", seq, last)
			}
			last = seq
		case <-time.After(5 * time.Second):
			t.Fatalf("only %d/%d packets delivered (dropped %d)", i, n, tp.cliPeer.dropped.Load())
		}
	}
}

// TestStagedPacketsKeepOrder sends a burst while the handshake is still in
// flight: packets staged before the session exists must never be overtaken
// by packets sent after it, and every packet is delivered or counted as
// dropped (staging is bounded while there is no session).
func TestStagedPacketsKeepOrder(t *testing.T) {
	tp := newTestPair(t, nil)
	tp.start(t)
	const n = 3000
	go sendSeq(tp, n)
	last, got := -1, 0
	deadline := time.After(10 * time.Second)
	for got+int(tp.cliPeer.dropped.Load()) < n {
		select {
		case p := <-tp.srvTUN.out:
			seq := int(p[28])<<8 | int(p[29])
			if seq <= last {
				t.Fatalf("reordered: %d after %d", seq, last)
			}
			last = seq
			got++
		case <-time.After(50 * time.Millisecond):
		case <-deadline:
			t.Fatalf("lost packets: delivered %d, dropped %d, sent %d", got, tp.cliPeer.dropped.Load(), n)
		}
	}
	if got == 0 || last != n-1 {
		t.Fatalf("delivered %d packets, last %d", got, last)
	}
}

func TestServerDropsSpoofedSource(t *testing.T) {
	tp := newTestPair(t, nil)
	tp.start(t)
	good := ipv4Packet(tp.clientIP4, internet4, 20, 1)
	tp.cliTUN.in <- good
	expectPacket(t, tp.srvTUN.out, good, 3*time.Second)
	// Another client's address (or any address outside AllowedIPs).
	spoof := ipv4Packet(netip.MustParseAddr("10.77.0.3"), internet4, 20, 2)
	tp.cliTUN.in <- spoof
	expectNoPacket(t, tp.srvTUN.out, 200*time.Millisecond)
	if tp.srvPeer.dropped.Load() == 0 {
		t.Fatal("spoofed packet not counted as dropped")
	}
}

func TestReplayedDataIsDropped(t *testing.T) {
	tp := newTestPair(t, nil)
	var captured [][]byte
	var mu sync.Mutex
	tp.net.tap = func(src, dst netip.AddrPort, pkt []byte) bool {
		if dst == tp.srvAddr && len(pkt) > 200 {
			mu.Lock()
			captured = append(captured, append([]byte(nil), pkt...))
			mu.Unlock()
		}
		return true
	}
	tp.start(t)
	p := ipv4Packet(tp.clientIP4, internet4, 300, 7)
	tp.cliTUN.in <- p
	expectPacket(t, tp.srvTUN.out, p, 3*time.Second)
	mu.Lock()
	replays := captured
	mu.Unlock()
	if len(replays) == 0 {
		t.Fatal("nothing captured")
	}
	for _, r := range replays {
		tp.srvBind.inject(r, tp.cliAddr)
		tp.srvBind.inject(r, netip.MustParseAddrPort("203.0.113.66:999")) // from elsewhere too
	}
	expectNoPacket(t, tp.srvTUN.out, 300*time.Millisecond)
	if ep := tp.srvPeer.endpoint.Load(); *ep != tp.cliAddr {
		t.Fatalf("replay moved the endpoint to %v", *ep)
	}
}

func TestReplayedInitiationIgnored(t *testing.T) {
	tp := newTestPair(t, nil)
	var inits [][]byte
	var mu sync.Mutex
	tp.net.tap = func(src, dst netip.AddrPort, pkt []byte) bool {
		if dst == tp.srvAddr && len(pkt) >= initMinSize && len(pkt) <= maxHandshakeSize {
			mu.Lock()
			inits = append(inits, append([]byte(nil), pkt...))
			mu.Unlock()
		}
		return true
	}
	tp.start(t)
	p := ipv4Packet(tp.clientIP4, internet4, 20, 1)
	tp.cliTUN.in <- p
	expectPacket(t, tp.srvTUN.out, p, 3*time.Second)
	cur := tp.srvPeer.current.Load()
	sentBefore := tp.srvBind.sent.Load()
	mu.Lock()
	replay := inits[0]
	mu.Unlock()
	time.Sleep(50 * time.Millisecond) // beyond the flood interval
	tp.srvBind.inject(replay, netip.MustParseAddrPort("203.0.113.5:1234"))
	time.Sleep(200 * time.Millisecond)
	if tp.srvPeer.next.Load() != nil || tp.srvPeer.current.Load() != cur {
		t.Fatal("replayed initiation created a new session")
	}
	if tp.srvBind.sent.Load() != sentBefore {
		t.Fatal("server answered a replayed initiation")
	}
}

func TestRoaming(t *testing.T) {
	tp := newTestPair(t, nil)
	tp.start(t)
	p := ipv4Packet(tp.clientIP4, internet4, 20, 1)
	tp.cliTUN.in <- p
	expectPacket(t, tp.srvTUN.out, p, 3*time.Second)

	tp.cliBind.move("100.64.9.9:5555") // client changes network
	p2 := ipv4Packet(tp.clientIP4, internet4, 21, 2)
	tp.cliTUN.in <- p2
	expectPacket(t, tp.srvTUN.out, p2, 3*time.Second)
	if ep := *tp.srvPeer.endpoint.Load(); ep.String() != "100.64.9.9:5555" {
		t.Fatalf("endpoint not updated: %v", ep)
	}
	back := ipv4Packet(internet4, tp.clientIP4, 30, 3)
	tp.srvTUN.in <- back
	expectPacket(t, tp.cliTUN.out, back, 3*time.Second)
}

func TestRekeyAndExpiry(t *testing.T) {
	tp := newTestPair(t, nil)
	tp.start(t)
	p := ipv4Packet(tp.clientIP4, internet4, 20, 1)
	tp.cliTUN.in <- p
	expectPacket(t, tp.srvTUN.out, p, 3*time.Second)
	waitFor(t, 2*time.Second, "server confirmation", func() bool { return tp.srvPeer.current.Load() != nil })

	first := tp.cliPeer.current.Load()
	time.Sleep(2 * minInitInterval)
	// Age the session past RekeyAfterTime; the client must rekey.
	first.created.Add(-int64(RekeyAfterTime + time.Second))
	tp.cliTUN.in <- ipv4Packet(tp.clientIP4, internet4, 20, 2)
	waitFor(t, 3*time.Second, "rekey", func() bool {
		c := tp.cliPeer.current.Load()
		return c != nil && c != first
	})
	if tp.cliPeer.previous.Load() != first {
		t.Fatal("old keypair should be kept as previous")
	}
	// Traffic flows both ways on the new keys and the server promotes them.
	p3 := ipv4Packet(tp.clientIP4, internet4, 40, 3)
	tp.cliTUN.in <- p3
	expectPacket(t, tp.srvTUN.out, p3, 3*time.Second)
	waitFor(t, 2*time.Second, "server promotion", func() bool {
		c := tp.srvPeer.current.Load()
		return c != nil && c.remoteIndex == tp.cliPeer.current.Load().localIndex
	})
	back := ipv4Packet(internet4, tp.clientIP4, 40, 4)
	tp.srvTUN.in <- back
	expectPacket(t, tp.cliTUN.out, back, 3*time.Second)

	// Age the old keypair past RejectAfterTime: it must be retired and its
	// keys wiped.
	first.created.Add(-int64(RejectAfterTime))
	waitFor(t, 2*time.Second, "expiry", func() bool {
		tp.cli.graveMu.Lock()
		defer tp.cli.graveMu.Unlock()
		return tp.cliPeer.previous.Load() == nil && first.send.keyPtr == nil && first.recv.keyPtr == nil
	})
	if _, ok := tp.cli.indexes.lookup(first.localIndex); ok {
		t.Fatal("expired keypair still in the index table")
	}
}

func TestMessageCounterRekey(t *testing.T) {
	tp := newTestPair(t, nil)
	tp.start(t)
	p := ipv4Packet(tp.clientIP4, internet4, 20, 1)
	tp.cliTUN.in <- p
	expectPacket(t, tp.srvTUN.out, p, 3*time.Second)
	first := tp.cliPeer.current.Load()
	time.Sleep(2 * minInitInterval)
	first.sendCounter.Store(RekeyAfterMessages) // pretend 2^60 messages were sent
	tp.cliTUN.in <- ipv4Packet(tp.clientIP4, internet4, 20, 2)
	waitFor(t, 3*time.Second, "rekey after messages", func() bool {
		c := tp.cliPeer.current.Load()
		return c != nil && c != first
	})
}

func TestCookieUnderLoad(t *testing.T) {
	tp := newTestPair(t, nil)
	// Force the server into the under-load state for the whole test.
	tp.srv.underLoadUntil.Store(int64(time.Hour))
	var cookies atomic.Int32
	tp.net.tap = func(src, dst netip.AddrPort, pkt []byte) bool {
		if src == tp.srvAddr && len(pkt) < respMinSize+maxHandshakePad && len(pkt) >= cookieMinSize {
			cookies.Add(1)
		}
		return true
	}
	tp.start(t)
	waitFor(t, 3*time.Second, "cookie reply", func() bool {
		tp.cliPeer.cookieGen.mu.Lock()
		defer tp.cliPeer.cookieGen.mu.Unlock()
		return !tp.cliPeer.cookieGen.cookieSet.IsZero()
	})
	if tp.srvPeer.next.Load() != nil || tp.srvPeer.current.Load() != nil {
		t.Fatal("server did DH work without a valid mac2")
	}
	// Retry now (instead of waiting for the 5 s retransmit).
	tp.cliPeer.hsMu.Lock()
	tp.cliPeer.pendingAt -= int64(RekeyTimeout)
	tp.cliPeer.hsMu.Unlock()
	tp.cli.initiateHandshake(tp.cliPeer)
	p := ipv4Packet(tp.clientIP4, internet4, 20, 1)
	tp.cliTUN.in <- p
	expectPacket(t, tp.srvTUN.out, p, 3*time.Second)
	if cookies.Load() == 0 {
		t.Fatal("no cookie reply observed")
	}
}

func TestUnknownPeerGetsNoAnswer(t *testing.T) {
	tp := newTestPair(t, nil)
	// A second client whose key the server does not know.
	other, _ := GeneratePrivateKey()
	ob := tp.net.bind("198.51.100.99:1000")
	otun := newMemTUN()
	od, err := NewDevice(Config{Role: RoleClient, PrivateKey: other, TUN: otun, Bind: ob, Logger: testLogger(t)})
	if err != nil {
		t.Fatal(err)
	}
	if _, err := od.AddPeer(PeerConfig{PublicKey: tp.srvPriv.PublicKey(), Endpoint: tp.srvAddr}); err != nil {
		t.Fatal(err)
	}
	defer od.Close()
	if err := tp.srv.Start(); err != nil { // the known client stays offline
		t.Fatal(err)
	}
	before := tp.srvBind.sent.Load()
	if err := od.Start(); err != nil {
		t.Fatal(err)
	}
	time.Sleep(300 * time.Millisecond)
	if ob.sent.Load() == 0 {
		t.Fatal("unknown client did not send")
	}
	if tp.srvBind.sent.Load() != before {
		t.Fatal("server responded to an unknown peer")
	}
}

func TestMalformedPacketsAreSilentlyDropped(t *testing.T) {
	tp := newTestPair(t, nil)
	tp.start(t)
	p := ipv4Packet(tp.clientIP4, internet4, 20, 1)
	tp.cliTUN.in <- p
	expectPacket(t, tp.srvTUN.out, p, 3*time.Second)
	time.Sleep(50 * time.Millisecond)
	before := tp.srvBind.sent.Load()
	src := netip.MustParseAddrPort("203.0.113.9:4444")
	var buf [2048]byte
	for i := 0; i < 2000; i++ {
		n := i % len(buf)
		rand.Read(buf[:n])
		tp.srvBind.inject(buf[:n], src)
	}
	// Valid-looking header masks with garbage bodies for each type.
	for typ := byte(1); typ <= 4; typ++ {
		for _, size := range []int{dataMinSize, cookieMinSize, respMinSize, initMinSize, initMinSize + 50, 1500} {
			pkt := make([]byte, size)
			rand.Read(pkt[headerSize:])
			putHeader(pkt, typ, 1234)
			tp.srv.mask.mask(pkt)
			tp.srvBind.inject(pkt, src)
		}
	}
	time.Sleep(300 * time.Millisecond)
	if got := tp.srvBind.sent.Load() - before; got > 4 {
		// Only keepalives to the real client may be sent.
		t.Fatalf("server sent %d datagrams in response to garbage", got)
	}
	expectNoPacket(t, tp.srvTUN.out, 50*time.Millisecond)
	// The tunnel still works.
	p2 := ipv4Packet(tp.clientIP4, internet4, 20, 2)
	tp.cliTUN.in <- p2
	expectPacket(t, tp.srvTUN.out, p2, 3*time.Second)
}

func TestPMTUProbing(t *testing.T) {
	var mtuSet atomic.Int32
	tp := newTestPair(t, func(srv, cli *Config) {
		cli.AutoMTU = true
		cli.MTU = 1420
		cli.MaxMTU = 1420
		cli.SetMTU = func(m int) error { mtuSet.Store(int32(m)); return nil }
	})
	// Simulate a path whose MTU only fits 1350-byte tunnel packets while DF
	// probing is active.
	df := &dfBind{memBind: tp.cliBind, limit: 1350 + MessageOverhead}
	tp.cli.bind = df
	tp.start(t)
	waitFor(t, 30*time.Second, "pmtu result", func() bool { return mtuSet.Load() != 0 })
	if got := mtuSet.Load(); got < 1340 || got > 1350 {
		t.Fatalf("pmtu chose %d, want ~1350", got)
	}
	if tp.cli.MTU() != int(mtuSet.Load()) {
		t.Fatal("device MTU not updated")
	}
}

func TestPMTUAllProbesLostKeepsMTU(t *testing.T) {
	var calls atomic.Int32
	tp := newTestPair(t, func(srv, cli *Config) {
		cli.AutoMTU = true
		cli.MaxMTU = 1420
		cli.SetMTU = func(int) error { calls.Add(1); return nil }
	})
	df := &dfBind{memBind: tp.cliBind, limit: 0} // every probe is lost
	tp.cli.bind = df
	tp.start(t)
	// The first packet triggers the handshake and, after it, probing.
	tp.cliTUN.in <- ipv4Packet(tp.clientIP4, internet4, 20, 1)
	waitFor(t, 3*time.Second, "handshake", func() bool { return tp.cliPeer.current.Load() != nil })
	time.Sleep(2*probeTimeout + 500*time.Millisecond) // both probe rounds time out
	if calls.Load() != 0 || tp.cli.MTU() != 1420 {
		t.Fatalf("MTU changed to %d without any acknowledged probe", tp.cli.MTU())
	}
	// DF is off again: the tunnel carries traffic.
	p := ipv4Packet(tp.clientIP4, internet4, 20, 2)
	tp.cliTUN.in <- p
	expectPacket(t, tp.srvTUN.out, p, 3*time.Second)
}

// dfBind drops datagrams larger than limit while DF is set.
type dfBind struct {
	*memBind
	limit int
	df    atomic.Bool
}

func (b *dfBind) SetDontFragment(on bool) error { b.df.Store(on); return nil }

func (b *dfBind) Send(bufs [][]byte, ep netip.AddrPort) error {
	if b.df.Load() {
		keep := bufs[:0:0]
		for _, p := range bufs {
			if len(p) <= b.limit {
				keep = append(keep, p)
			}
		}
		bufs = keep
	}
	return b.memBind.Send(bufs, ep)
}

func TestCloseWipesKeys(t *testing.T) {
	tp := newTestPair(t, nil)
	tp.start(t)
	p := ipv4Packet(tp.clientIP4, internet4, 20, 1)
	tp.cliTUN.in <- p
	expectPacket(t, tp.srvTUN.out, p, 3*time.Second)
	kp := tp.cliPeer.current.Load()
	tp.cli.Close()
	if kp.send.keyPtr != nil || kp.recv.keyPtr != nil {
		t.Fatal("transport keys not wiped on close")
	}
	if !tp.cli.priv.IsZero() || tp.cliPeer.ss != [KeySize]byte{} {
		t.Fatal("static secrets not wiped on close")
	}
}

func TestAddPeerValidation(t *testing.T) {
	tp := newTestPair(t, nil)
	if _, err := tp.cli.AddPeer(PeerConfig{PublicKey: tp.srvPriv.PublicKey(), Endpoint: tp.srvAddr}); err == nil {
		t.Fatal("client accepted a second peer")
	}
	k, _ := GeneratePrivateKey()
	if _, err := tp.srv.AddPeer(PeerConfig{PublicKey: k.PublicKey(),
		AllowedIPs: []netip.Prefix{netip.PrefixFrom(tp.clientIP4, 32)}}); err == nil {
		t.Fatal("server accepted a duplicate tunnel address")
	}
	if _, err := tp.srv.AddPeer(PeerConfig{PublicKey: tp.srvPriv.PublicKey(),
		AllowedIPs: []netip.Prefix{netip.MustParsePrefix("10.77.0.9/32")}}); err == nil {
		t.Fatal("server accepted its own key as a peer")
	}
}
