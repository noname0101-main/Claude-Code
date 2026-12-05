package core

import (
	"bytes"
	"crypto/rand"
	"net/netip"
	"testing"
	"time"
)

func testMasker(t testing.TB) masker {
	k, err := GeneratePrivateKey()
	if err != nil {
		t.Fatal(err)
	}
	return newMasker(k.PublicKey())
}

func TestMaskRoundTrip(t *testing.T) {
	m := testMasker(t)
	for _, typ := range []byte{msgInit, msgResponse, msgCookie, msgData} {
		size := map[byte]int{msgInit: initMinSize + 10, msgResponse: respMinSize, msgCookie: cookieMinSize, msgData: 200}[typ]
		pkt := make([]byte, size)
		rand.Read(pkt)
		putHeader(pkt, typ, 0xdeadbeef)
		if typ == msgData {
			copy(pkt[8:16], []byte{1, 2, 3, 4, 5, 6, 7, 8})
		}
		orig := append([]byte(nil), pkt...)
		m.mask(pkt)
		if bytes.Equal(pkt[:headerSize], orig[:headerSize]) {
			t.Fatal("header not masked")
		}
		if (typ == msgInit || typ == msgResponse) && bytes.Equal(pkt[16:48], orig[16:48]) {
			t.Fatal("ephemeral key not masked")
		}
		if got := m.unmask(pkt); got != typ {
			t.Fatalf("unmask type %d, want %d", got, typ)
		}
		if !bytes.Equal(pkt, orig) {
			t.Fatal("unmask did not restore the packet")
		}
	}
}

func TestUnmaskRejectsForeignTraffic(t *testing.T) {
	m := testMasker(t)
	other := testMasker(t)
	accepted := 0
	buf := make([]byte, 1500)
	for i := range 20000 {
		n := 32 + i%1400
		rand.Read(buf[:n])
		if m.unmask(buf[:n]) != 0 {
			accepted++
		}
	}
	// A packet for a different server must not parse either.
	pkt := make([]byte, 100)
	rand.Read(pkt)
	putHeader(pkt, msgData, 1)
	other.mask(pkt)
	if m.unmask(pkt) != 0 {
		accepted++
	}
	if accepted != 0 {
		t.Fatalf("%d random datagrams parsed as valid messages", accepted)
	}
}

func TestNoFixedBytesOnTheWire(t *testing.T) {
	// Across many handshakes and data packets, no byte position in the first
	// 48 bytes may be constant (a DPI signature).
	m := testMasker(t)
	const samples = 64
	var first [samples][48]byte
	for i := range samples {
		pkt := make([]byte, initMinSize+i)
		rand.Read(pkt)
		putHeader(pkt, msgInit, uint32(i))
		m.mask(pkt)
		copy(first[i][:], pkt[:48])
	}
	for pos := range 48 {
		same := true
		for i := 1; i < samples; i++ {
			if first[i][pos] != first[0][pos] {
				same = false
				break
			}
		}
		if same {
			t.Fatalf("byte %d is constant across handshakes", pos)
		}
	}
}

func TestPaddedLen(t *testing.T) {
	cases := []struct{ n, mult, extra, limit, want int }{
		{1, 16, 0, 1420, 16},
		{16, 16, 0, 1420, 16},
		{17, 16, 0, 1420, 32},
		{1419, 16, 0, 1420, 1420}, // never beyond the MTU
		{1420, 16, 0, 1420, 1420},
		{100, 0, 0, 1420, 100},
		{100, 16, 50, 1420, 162},
		{1400, 16, 500, 1420, 1420},
		{1500, 16, 0, 1420, 1500}, // never shorter than the packet
	}
	for _, c := range cases {
		if got := paddedLen(c.n, c.mult, c.extra, c.limit); got != c.want {
			t.Errorf("paddedLen(%d,%d,%d,%d) = %d, want %d", c.n, c.mult, c.extra, c.limit, got, c.want)
		}
	}
}

func TestIPPacketLength(t *testing.T) {
	src, dst := netip.MustParseAddr("10.0.0.1"), netip.MustParseAddr("10.0.0.2")
	p4 := ipv4Packet(src, dst, 50, 0)
	padded := append(append([]byte(nil), p4...), make([]byte, 30)...)
	if l, ok := ipPacketLength(padded); !ok || l != len(p4) {
		t.Fatalf("v4 length %d %v", l, ok)
	}
	if ipSource(p4) != src {
		t.Fatal("v4 source")
	}
	if a, ok := ipDestination(p4); !ok || a != dst {
		t.Fatal("v4 destination")
	}
	s6, d6 := netip.MustParseAddr("fd77::1"), netip.MustParseAddr("fd77::2")
	p6 := ipv6Packet(s6, d6, 9, 0)
	if l, ok := ipPacketLength(append(p6, 0, 0, 0)); !ok || l != len(p6) {
		t.Fatal("v6 length")
	}
	if ipSource(p6) != s6 {
		t.Fatal("v6 source")
	}
	for _, bad := range [][]byte{nil, {0x45}, p4[:19], p6[:39], {0x55, 0, 0, 20}, append([]byte{0x45, 0, 0xff, 0xff}, make([]byte, 30)...), append([]byte{0x41, 0, 0, 40}, make([]byte, 40)...)} {
		if _, ok := ipPacketLength(bad); ok {
			t.Fatalf("accepted bad packet %x", bad)
		}
	}
}

func TestCookieRoundTrip(t *testing.T) {
	srv, _ := GeneratePrivateKey()
	pub := srv.PublicKey()
	cc := newCookieChecker(pub)
	cg := newCookieGenerator(pub)
	m := newMasker(pub)
	src := netip.MustParseAddrPort("198.51.100.1:5000")
	now := time.Now()

	init := make([]byte, initMinSize+20)
	rand.Read(init)
	putHeader(init, msgInit, 42)
	cg.addMACs(init, now)
	if !checkMAC1(&cc.mac1Key, init, 2*macSize) {
		t.Fatal("mac1 invalid")
	}
	if cc.checkMAC2(init, src, now) {
		t.Fatal("mac2 valid without cookie")
	}
	reply := make([]byte, maxHandshakeSize)
	n := cc.createReply(reply, init, src, &m, now)
	if n == 0 || n > len(init) {
		t.Fatalf("cookie reply size %d (init %d)", n, len(init))
	}
	if typ := m.unmask(reply[:n]); typ != msgCookie {
		t.Fatalf("reply type %d", typ)
	}
	if headerIndex(reply) != 42 {
		t.Fatal("reply index")
	}
	if !cg.consumeReply(reply[:n], now) {
		t.Fatal("cookie reply rejected")
	}
	// Retry with the cookie.
	cg.addMACs(init, now)
	if !cc.checkMAC2(init, src, now) {
		t.Fatal("mac2 invalid with cookie")
	}
	// Bound to the source address.
	if cc.checkMAC2(init, netip.MustParseAddrPort("198.51.100.1:5001"), now) {
		t.Fatal("mac2 valid for a different source")
	}
	// Expired secret.
	if cc.checkMAC2(init, src, now.Add(cookieSecretLifetime+time.Second)) {
		t.Fatal("mac2 valid after secret rotation")
	}
	// A cookie reply for a different initiation (other mac1) is rejected.
	init2 := append([]byte(nil), init...)
	init2[30] ^= 1
	cg.addMACs(init2, now)
	if cg.consumeReply(reply[:n], now) {
		t.Fatal("cookie reply accepted for a different initiation")
	}
}

func TestRateLimiter(t *testing.T) {
	rl := newRateLimiter()
	a := netip.MustParseAddr("192.0.2.1")
	now := int64(time.Hour)
	allowed := 0
	for range 100 {
		if rl.allow(a, now) {
			allowed++
		}
	}
	if allowed != rlBurst {
		t.Fatalf("burst allowed %d, want %d", allowed, rlBurst)
	}
	if !rl.allow(a, now+int64(time.Second)/rlPacketsPerSecond) {
		t.Fatal("token not refilled")
	}
	// IPv6 addresses in the same /64 share a bucket.
	b1, b2 := netip.MustParseAddr("2001:db8::1"), netip.MustParseAddr("2001:db8::ffff")
	for range rlBurst {
		rl.allow(b1, now)
	}
	if rl.allow(b2, now) {
		t.Fatal("same /64 not aggregated")
	}
}

func TestKeyParsing(t *testing.T) {
	k, _ := GeneratePrivateKey()
	k2, err := ParsePrivateKey(k.String())
	if err != nil || k2 != k {
		t.Fatal("private key round trip")
	}
	p, err := ParsePublicKey(k.PublicKey().String())
	if err != nil || !p.Equal(k.PublicKey()) {
		t.Fatal("public key round trip")
	}
	for _, bad := range []string{"", "abc", "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", k.String() + "A", "!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!!="} {
		if _, err := ParsePublicKey(bad); err == nil {
			t.Fatalf("accepted bad key %q", bad)
		}
	}
}
