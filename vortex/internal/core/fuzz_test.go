package core

import (
	"net/netip"
	"testing"
	"time"
)

var fuzzServerKey = func() PrivateKey {
	k, _ := ParsePrivateKey("oP3cdOqr9TU98sxAcl0GQ5mSQKeVYBNJhWp4C2pVhmw=")
	return k
}()

// FuzzUnmask feeds arbitrary datagrams to the header parser.
func FuzzUnmask(f *testing.F) {
	m := newMasker(fuzzServerKey.PublicKey())
	for _, typ := range []byte{msgInit, msgResponse, msgCookie, msgData} {
		pkt := make([]byte, 200)
		putHeader(pkt, typ, 7)
		m.mask(pkt)
		f.Add(pkt)
	}
	f.Add([]byte{})
	f.Add(make([]byte, 31))
	f.Fuzz(func(t *testing.T, data []byte) {
		pkt := append([]byte(nil), data...)
		typ := m.unmask(pkt)
		switch typ {
		case 0:
		case msgInit:
			if len(pkt) < initMinSize || len(pkt) > maxHandshakeSize {
				t.Fatal("bad init length accepted")
			}
		case msgResponse:
			if len(pkt) < respMinSize {
				t.Fatal("bad response length accepted")
			}
		case msgCookie:
			if len(pkt) < cookieMinSize {
				t.Fatal("bad cookie length accepted")
			}
		case msgData:
			if len(pkt) < dataMinSize {
				t.Fatal("short data accepted")
			}
		default:
			t.Fatalf("unknown type %d", typ)
		}
	})
}

// FuzzServerReceive runs arbitrary datagrams through a live server's full
// receive path (unmask, demux, handshake processing) after making the header
// valid, so the fuzzer reaches the deeper parsers.
func FuzzServerReceive(f *testing.F) {
	n := newMemNet()
	srvBind := n.bind("192.0.2.1:1")
	tun := newMemTUN()
	d, err := NewDevice(Config{Role: RoleServer, PrivateKey: fuzzServerKey, TUN: tun, Bind: srvBind, Workers: 1})
	if err != nil {
		f.Fatal(err)
	}
	ck, _ := GeneratePrivateKey()
	if _, err := d.AddPeer(PeerConfig{PublicKey: ck.PublicKey(), AllowedIPs: []netip.Prefix{netip.MustParsePrefix("10.0.0.2/32")}}); err != nil {
		f.Fatal(err)
	}
	if err := d.Start(); err != nil {
		f.Fatal(err)
	}
	f.Cleanup(func() { d.Close() })
	src := netip.MustParseAddrPort("198.51.100.1:2")
	f.Add(byte(1), make([]byte, initMinSize))
	f.Add(byte(4), make([]byte, 64))
	f.Add(byte(2), make([]byte, respMinSize))
	f.Fuzz(func(t *testing.T, typ byte, body []byte) {
		if len(body) < dataMinSize || len(body) > 2000 {
			return
		}
		pkt := append([]byte(nil), body...)
		pkt[0] = typ%5 + 1
		pkt[1], pkt[2], pkt[3] = 0, 0, 0
		d.mask.mask(pkt)
		// Drive the receive path synchronously.
		b := d.inPool.get(false, nil)
		b.sizes[0] = copy(b.elems[0].buf, pkt)
		if len(pkt) > len(b.elems[0].buf) {
			b.sizes[0] = len(pkt) // lie about the length: must be rejected
		}
		b.eps[0] = src
		d.demuxInbound(b, 1)
		// And the handshake handlers directly.
		if len(pkt) <= maxHandshakeSize {
			m := append([]byte(nil), body...)
			d.handleInitiation(m, src)
		}
	})
	time.Sleep(10 * time.Millisecond)
}

// FuzzIPPacketLength checks the inner IP header parser.
func FuzzIPPacketLength(f *testing.F) {
	f.Add(ipv4Packet(netip.MustParseAddr("1.2.3.4"), netip.MustParseAddr("5.6.7.8"), 10, 0))
	f.Add(ipv6Packet(netip.MustParseAddr("::1"), netip.MustParseAddr("::2"), 10, 0))
	f.Fuzz(func(t *testing.T, p []byte) {
		l, ok := ipPacketLength(p)
		if !ok {
			return
		}
		if l > len(p) || l < 20 {
			t.Fatalf("length %d out of range (len %d)", l, len(p))
		}
		_ = ipSource(p)
		if _, ok := ipDestination(p); !ok {
			t.Fatal("valid packet without destination")
		}
	})
}

// FuzzReplayWindow checks the window never accepts a counter twice.
func FuzzReplayWindow(f *testing.F) {
	f.Add([]byte{1, 2, 3, 200, 7})
	f.Fuzz(func(t *testing.T, steps []byte) {
		var w replayWindow
		seen := map[uint64]bool{}
		var c uint64
		for i, s := range steps {
			switch s % 4 {
			case 0:
				c += uint64(s)
			case 1:
				c -= min(c, uint64(s)*64)
			case 2:
				c += uint64(s) << 10
			case 3:
				c = uint64(i)
			}
			if w.check(c) {
				if seen[c] {
					t.Fatalf("counter %d accepted twice", c)
				}
				seen[c] = true
			}
		}
	})
}
