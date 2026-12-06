package splittun

import (
	"bytes"
	"context"
	"errors"
	"io"
	"net"
	"net/netip"
	"os"
	"sync"
	"testing"
	"time"

	"gvisor.dev/gvisor/pkg/buffer"
	"gvisor.dev/gvisor/pkg/tcpip"
	"gvisor.dev/gvisor/pkg/tcpip/adapters/gonet"
	"gvisor.dev/gvisor/pkg/tcpip/checksum"
	"gvisor.dev/gvisor/pkg/tcpip/header"
	"gvisor.dev/gvisor/pkg/tcpip/link/channel"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv4"
	"gvisor.dev/gvisor/pkg/tcpip/network/ipv6"
	"gvisor.dev/gvisor/pkg/tcpip/stack"
	"gvisor.dev/gvisor/pkg/tcpip/transport/tcp"
	"gvisor.dev/gvisor/pkg/tcpip/transport/udp"
)

// The test plays the computer: a gVisor stack with the tunnel's addresses
// stands in for Windows and its programs, a fake TUN connects it to the
// Device, and a loop stands in for the engine, collecting the packets the
// Device hands on to the tunnel.

var (
	tunIP4 = netip.MustParseAddr("10.64.0.2")
	tunIP6 = netip.MustParseAddr("fd00:64::2")
)

const headroom = 16

type fakeTUN struct {
	in     chan []byte // packets from programs
	out    chan []byte // packets to programs
	closed chan struct{}
	once   sync.Once
}

func newFakeTUN() *fakeTUN {
	return &fakeTUN{in: make(chan []byte, 1024), out: make(chan []byte, 1024), closed: make(chan struct{})}
}

func (f *fakeTUN) Read(bufs [][]byte, sizes []int, offset int) (int, error) {
	select {
	case p := <-f.in:
		sizes[0] = copy(bufs[0][offset:], p)
		return 1, nil
	case <-f.closed:
		return 0, os.ErrClosed
	}
}

func (f *fakeTUN) Write(bufs [][]byte, offset int) (int, error) {
	for _, b := range bufs {
		select {
		case f.out <- append([]byte(nil), b[offset:]...):
		case <-f.closed:
			return 0, os.ErrClosed
		}
	}
	return len(bufs), nil
}

func (f *fakeTUN) BatchSize() int { return 1 }
func (f *fakeTUN) Close() error   { f.once.Do(func() { close(f.closed) }); return nil }

type fakeOwner struct {
	mu    sync.Mutex
	ports map[uint16]string // local port -> program
	fail  bool
	calls int
}

func (o *fakeOwner) set(port uint16, prog string) {
	o.mu.Lock()
	o.ports[port] = prog
	o.mu.Unlock()
}

func (o *fakeOwner) Program(p Proto, local, remote netip.AddrPort) (string, error) {
	o.mu.Lock()
	defer o.mu.Unlock()
	o.calls++
	if o.fail {
		return "", errors.New("lookup failed")
	}
	if local.Addr() != tunIP4 && local.Addr() != tunIP6 {
		return "", nil
	}
	return o.ports[local.Port()], nil
}

// fakeDialer sends every connection to local echo servers and records
// where it was asked to go.
type fakeDialer struct {
	tcpEcho, udpEcho netip.AddrPort
	mu               sync.Mutex
	dials            []netip.AddrPort
	listens          int
}

func (d *fakeDialer) DialTCP(ctx context.Context, dst netip.AddrPort) (net.Conn, error) {
	d.mu.Lock()
	d.dials = append(d.dials, dst)
	d.mu.Unlock()
	if dst.Port() == 9 { // "discard": refused
		return nil, errors.New("connection refused")
	}
	var nd net.Dialer
	return nd.DialContext(ctx, "tcp", d.tcpEcho.String())
}

func (d *fakeDialer) ListenUDP(v6 bool) (net.PacketConn, error) {
	d.mu.Lock()
	d.listens++
	d.mu.Unlock()
	c, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		return nil, err
	}
	return &redirectConn{UDPConn: c, echo: d.udpEcho, v6: v6}, nil
}

// redirectConn sends every datagram to the echo server, prefixed with the
// address it was meant for, and reports the echo as coming from there.
type redirectConn struct {
	*net.UDPConn
	echo netip.AddrPort
	v6   bool
}

func (c *redirectConn) WriteTo(b []byte, addr net.Addr) (int, error) {
	to := addr.(*net.UDPAddr).AddrPort().String()
	msg := append([]byte(to+"|"), b...)
	_, err := c.UDPConn.WriteToUDPAddrPort(msg, c.echo)
	return len(b), err
}

func (c *redirectConn) ReadFrom(b []byte) (int, net.Addr, error) {
	buf := make([]byte, 65535)
	n, _, err := c.UDPConn.ReadFromUDPAddrPort(buf)
	if err != nil {
		return 0, nil, err
	}
	to, payload, _ := bytes.Cut(buf[:n], []byte("|"))
	ap := netip.MustParseAddrPort(string(to))
	return copy(b, payload), net.UDPAddrFromAddrPort(ap), nil
}

type harness struct {
	t      *testing.T
	dev    *Device
	tun    *fakeTUN
	owner  *fakeOwner
	dialer *fakeDialer
	app    *stack.Stack
	tunnel chan packet // what the Device handed on to the engine
}

func newHarness(t *testing.T) *harness {
	t.Helper()
	tcpEcho, udpEcho := echoTCP(t), echoUDP(t)
	h := &harness{t: t, tun: newFakeTUN(), owner: &fakeOwner{ports: map[uint16]string{}},
		dialer: &fakeDialer{tcpEcho: tcpEcho, udpEcho: udpEcho}, tunnel: make(chan packet, 1024)}
	dev, err := New(Options{TUN: h.tun, MTU: 1420, Owner: h.owner, Dialer: h.dialer, Headroom: headroom,
		Rules: NewRules([]string{`C:\Games`, `D:\Tools\fetch.exe`})})
	if err != nil {
		t.Fatal(err)
	}
	h.dev = dev
	h.app = appStack(t, h.tun)
	t.Cleanup(func() { dev.Close() })

	// The engine: read what is meant for the tunnel.
	go func() {
		bufs, sizes := [][]byte{make([]byte, 2048)}, []int{0}
		for {
			n, err := dev.Read(bufs, sizes, headroom)
			for i := 0; i < n; i++ {
				if p, ok := parse(append([]byte(nil), bufs[i][headroom:headroom+sizes[i]]...)); ok {
					h.tunnel <- p
				}
			}
			if err != nil {
				return
			}
		}
	}()
	return h
}

// appStack is the computer's own network stack: it sends through the TUN
// and receives what the Device writes to it.
func appStack(t *testing.T, tun *fakeTUN) *stack.Stack {
	s := stack.New(stack.Options{
		NetworkProtocols:   []stack.NetworkProtocolFactory{ipv4.NewProtocol, ipv6.NewProtocol},
		TransportProtocols: []stack.TransportProtocolFactory{tcp.NewProtocol, udp.NewProtocol},
	})
	ep := channel.New(1024, 1420, "")
	if err := s.CreateNIC(1, ep); err != nil {
		t.Fatal(err)
	}
	for _, a := range []netip.Addr{tunIP4, tunIP6} {
		proto := ipv4.ProtocolNumber
		if a.Is6() {
			proto = ipv6.ProtocolNumber
		}
		if err := s.AddProtocolAddress(1, tcpip.ProtocolAddress{Protocol: proto,
			AddressWithPrefix: tcpip.AddrFromSlice(a.AsSlice()).WithPrefix()}, stack.AddressProperties{}); err != nil {
			t.Fatal(err)
		}
	}
	s.SetRouteTable([]tcpip.Route{{Destination: header.IPv4EmptySubnet, NIC: 1}, {Destination: header.IPv6EmptySubnet, NIC: 1}})
	ctx, cancel := context.WithCancel(context.Background())
	t.Cleanup(func() { cancel(); s.Close(); ep.Close() })
	go func() { // stack -> TUN
		for {
			pkt := ep.ReadContext(ctx)
			if pkt == nil {
				return
			}
			v := pkt.ToView()
			tun.in <- append([]byte(nil), v.AsSlice()...)
			v.Release()
			pkt.DecRef()
		}
	}()
	go func() { // TUN -> stack
		for {
			select {
			case b := <-tun.out:
				proto := ipv4.ProtocolNumber
				if b[0]>>4 == 6 {
					proto = ipv6.ProtocolNumber
				}
				pb := stack.NewPacketBuffer(stack.PacketBufferOptions{Payload: buffer.MakeWithData(b)})
				ep.InjectInbound(proto, pb)
				pb.DecRef()
			case <-ctx.Done():
				return
			}
		}
	}()
	return s
}

func echoTCP(t *testing.T) netip.AddrPort {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.Close() })
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			go func() { io.Copy(c, c); c.Close() }()
		}
	}()
	return l.Addr().(*net.TCPAddr).AddrPort()
}

func echoUDP(t *testing.T) netip.AddrPort {
	c, err := net.ListenUDP("udp4", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { c.Close() })
	go func() {
		buf := make([]byte, 65535)
		for {
			n, from, err := c.ReadFromUDPAddrPort(buf)
			if err != nil {
				return
			}
			c.WriteToUDPAddrPort(buf[:n], from)
		}
	}()
	return c.LocalAddr().(*net.UDPAddr).AddrPort()
}

func full(ap netip.AddrPort) tcpip.FullAddress {
	return tcpip.FullAddress{NIC: 1, Addr: tcpip.AddrFromSlice(ap.Addr().AsSlice()), Port: ap.Port()}
}

func proto(a netip.Addr) tcpip.NetworkProtocolNumber {
	if a.Is6() {
		return ipv6.ProtocolNumber
	}
	return ipv4.ProtocolNumber
}

func (h *harness) dialTCP(local, remote netip.AddrPort, timeout time.Duration) (*gonet.TCPConn, error) {
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()
	return gonet.DialTCPWithBind(ctx, h.app, full(local), full(remote), proto(local.Addr()))
}

// tunnelSaw waits for a packet to dst in the tunnel.
func (h *harness) tunnelSaw(dst netip.AddrPort, within time.Duration) bool {
	deadline := time.After(within)
	for {
		select {
		case p := <-h.tunnel:
			if p.dst == dst {
				return true
			}
		case <-deadline:
			return false
		}
	}
}

func (h *harness) tunnelQuiet(dst netip.AddrPort, within time.Duration) {
	h.t.Helper()
	if h.tunnelSaw(dst, within) {
		h.t.Fatalf("traffic to %v went into the tunnel", dst)
	}
}

func roundTrip(t *testing.T, c net.Conn, msg string) {
	t.Helper()
	c.SetDeadline(time.Now().Add(5 * time.Second))
	if _, err := c.Write([]byte(msg)); err != nil {
		t.Fatal(err)
	}
	got := make([]byte, len(msg))
	if _, err := io.ReadFull(c, got); err != nil {
		t.Fatal(err)
	}
	if string(got) != msg {
		t.Fatalf("got %q, want %q", got, msg)
	}
}

func TestChosenProgramTCPBypasses(t *testing.T) {
	for _, tc := range []struct {
		name          string
		local, remote netip.AddrPort
	}{
		{"ipv4", netip.AddrPortFrom(tunIP4, 40001), netip.MustParseAddrPort("198.51.100.10:443")},
		{"ipv6", netip.AddrPortFrom(tunIP6, 40011), netip.MustParseAddrPort("[2001:db8::10]:443")},
	} {
		t.Run(tc.name, func(t *testing.T) {
			h := newHarness(t)
			h.owner.set(tc.local.Port(), `c:\games\Steam\steam.exe`)
			c, err := h.dialTCP(tc.local, tc.remote, 5*time.Second)
			if err != nil {
				t.Fatal(err)
			}
			roundTrip(t, c, "hello from a game")
			big := string(bytes.Repeat([]byte("0123456789"), 50000)) // several windows
			roundTrip(t, c, big)
			c.Close()
			h.tunnelQuiet(tc.remote, 300*time.Millisecond)
			h.dialer.mu.Lock()
			dials := append([]netip.AddrPort(nil), h.dialer.dials...)
			h.dialer.mu.Unlock()
			if len(dials) != 1 || dials[0] != tc.remote {
				t.Fatalf("dials %v, want [%v]", dials, tc.remote)
			}
			if h.dev.Stats().TCPConns.Load() != 1 || h.dev.Stats().BytesOut.Load() < 500000 {
				t.Fatalf("stats: %d conns, %d bytes out", h.dev.Stats().TCPConns.Load(), h.dev.Stats().BytesOut.Load())
			}
		})
	}
}

func TestOtherProgramsUseTheTunnel(t *testing.T) {
	h := newHarness(t)
	local, remote := netip.AddrPortFrom(tunIP4, 40002), netip.MustParseAddrPort("198.51.100.11:443")
	h.owner.set(local.Port(), `C:\Program Files\Browser\browser.exe`)
	go h.dialTCP(local, remote, 2*time.Second)
	if !h.tunnelSaw(remote, 3*time.Second) {
		t.Fatal("the SYN did not reach the tunnel")
	}
	// Unknown owner and failed lookups also mean the tunnel.
	h.owner.mu.Lock()
	h.owner.fail = true
	h.owner.mu.Unlock()
	local2, remote2 := netip.AddrPortFrom(tunIP4, 40003), netip.MustParseAddrPort("198.51.100.12:443")
	h.owner.set(local2.Port(), `C:\Games\game.exe`)
	go h.dialTCP(local2, remote2, 2*time.Second)
	if !h.tunnelSaw(remote2, 3*time.Second) {
		t.Fatal("a failed lookup did not fall back to the tunnel")
	}
	h.dialer.mu.Lock()
	defer h.dialer.mu.Unlock()
	if len(h.dialer.dials) != 0 {
		t.Fatal("dialled outside the tunnel:", h.dialer.dials)
	}
}

func TestDNSUsesTheTunnel(t *testing.T) {
	h := newHarness(t)
	// A chosen program's own DNS queries, over UDP and TCP.
	local := netip.AddrPortFrom(tunIP4, 40020)
	h.owner.set(local.Port(), `C:\Games\game.exe`)
	c, err := gonet.DialUDP(h.app, &tcpip.FullAddress{NIC: 1, Addr: tcpip.AddrFromSlice(tunIP4.AsSlice()), Port: local.Port()}, nil, ipv4.ProtocolNumber)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	dns := netip.MustParseAddrPort("198.51.100.30:53")
	c.WriteTo([]byte("q"), net.UDPAddrFromAddrPort(dns))
	if !h.tunnelSaw(dns, 3*time.Second) {
		t.Fatal("a chosen program's DNS over UDP did not use the tunnel")
	}
	local2 := netip.AddrPortFrom(tunIP4, 40021)
	h.owner.set(local2.Port(), `C:\Games\game.exe`)
	go h.dialTCP(local2, dns, 2*time.Second)
	if !h.tunnelSaw(dns, 3*time.Second) {
		t.Fatal("a chosen program's DNS over TCP did not use the tunnel")
	}
	h.dialer.mu.Lock()
	defer h.dialer.mu.Unlock()
	if len(h.dialer.dials) != 0 || h.dialer.listens != 0 {
		t.Fatal("DNS went outside the tunnel:", h.dialer.dials, h.dialer.listens)
	}
}

func TestRefusedConnectionIsReset(t *testing.T) {
	h := newHarness(t)
	local, remote := netip.AddrPortFrom(tunIP4, 40004), netip.MustParseAddrPort("198.51.100.13:9")
	h.owner.set(local.Port(), `D:\Tools\fetch.exe`)
	start := time.Now()
	if _, err := h.dialTCP(local, remote, 5*time.Second); err == nil {
		t.Fatal("connection to a refusing server succeeded")
	}
	if time.Since(start) > 3*time.Second {
		t.Fatal("refusal took a timeout instead of a reset")
	}
}

func TestChosenProgramUDPBypasses(t *testing.T) {
	h := newHarness(t)
	local := netip.AddrPortFrom(tunIP4, 40005)
	h.owner.set(local.Port(), `C:\Games\game.exe`)
	c, err := gonet.DialUDP(h.app, &tcpip.FullAddress{NIC: 1, Addr: tcpip.AddrFromSlice(tunIP4.AsSlice()), Port: 40005}, nil, ipv4.ProtocolNumber)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	for _, dst := range []string{"198.51.100.20:3478", "198.51.100.21:27015", "198.51.100.20:3478"} {
		ap := netip.MustParseAddrPort(dst)
		c.SetDeadline(time.Now().Add(5 * time.Second))
		if _, err := c.WriteTo([]byte("ping "+dst), net.UDPAddrFromAddrPort(ap)); err != nil {
			t.Fatal(err)
		}
		buf := make([]byte, 100)
		n, from, err := c.ReadFrom(buf)
		if err != nil {
			t.Fatal(err)
		}
		if string(buf[:n]) != "ping "+dst || from.String() != dst {
			t.Fatalf("got %q from %v", buf[:n], from)
		}
	}
	h.tunnelQuiet(netip.MustParseAddrPort("198.51.100.20:3478"), 200*time.Millisecond)
	h.dialer.mu.Lock()
	listens := h.dialer.listens
	h.dialer.mu.Unlock()
	if listens != 1 {
		t.Fatalf("%d sockets outside the tunnel for one program socket, want 1", listens)
	}

	// Another program's datagrams go into the tunnel.
	h.owner.set(40006, `C:\Other\chat.exe`)
	c2, err := gonet.DialUDP(h.app, &tcpip.FullAddress{NIC: 1, Addr: tcpip.AddrFromSlice(tunIP4.AsSlice()), Port: 40006}, nil, ipv4.ProtocolNumber)
	if err != nil {
		t.Fatal(err)
	}
	defer c2.Close()
	other := netip.MustParseAddrPort("198.51.100.22:53")
	c2.WriteTo([]byte("q"), net.UDPAddrFromAddrPort(other))
	if !h.tunnelSaw(other, 3*time.Second) {
		t.Fatal("another program's UDP did not use the tunnel")
	}
}

func TestChosenProgramUDPv6Bypasses(t *testing.T) {
	h := newHarness(t)
	h.owner.set(40008, `C:\Games\game.exe`)
	c, err := gonet.DialUDP(h.app, &tcpip.FullAddress{NIC: 1, Addr: tcpip.AddrFromSlice(tunIP6.AsSlice()), Port: 40008}, nil, ipv6.ProtocolNumber)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	dst := netip.MustParseAddrPort("[2001:db8::20]:3478")
	c.SetDeadline(time.Now().Add(5 * time.Second))
	if _, err := c.WriteTo([]byte("v6"), net.UDPAddrFromAddrPort(dst)); err != nil {
		t.Fatal(err)
	}
	buf := make([]byte, 64)
	n, from, err := c.ReadFrom(buf)
	if err != nil {
		t.Fatal(err)
	}
	if string(buf[:n]) != "v6" || from.(*net.UDPAddr).AddrPort() != dst {
		t.Fatalf("got %q from %v", buf[:n], from)
	}
}

func TestReusedUDPPortIsDecidedAgain(t *testing.T) {
	h := newHarness(t)
	now := time.Now()
	var mu sync.Mutex
	h.dev.now = func() time.Time { mu.Lock(); defer mu.Unlock(); return now }
	local := netip.AddrPortFrom(tunIP4, 40007)
	h.owner.set(local.Port(), `C:\Games\game.exe`)
	c, err := gonet.DialUDP(h.app, &tcpip.FullAddress{NIC: 1, Addr: tcpip.AddrFromSlice(tunIP4.AsSlice()), Port: 40007}, nil, ipv4.ProtocolNumber)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	dst := netip.MustParseAddrPort("198.51.100.30:5000")
	c.WriteTo([]byte("a"), net.UDPAddrFromAddrPort(dst))
	c.SetReadDeadline(time.Now().Add(5 * time.Second))
	if _, _, err := c.ReadFrom(make([]byte, 64)); err != nil {
		t.Fatal(err)
	}
	// The game exits; a browser gets the same port.
	h.owner.set(local.Port(), `C:\Browser\browser.exe`)
	mu.Lock()
	now = now.Add(recheckUDP + time.Second)
	mu.Unlock()
	c.WriteTo([]byte("b"), net.UDPAddrFromAddrPort(dst))
	if !h.tunnelSaw(dst, 3*time.Second) {
		t.Fatal("the new owner's traffic did not use the tunnel")
	}
}

func TestNonTCPUDPAndFragmentsUseTheTunnel(t *testing.T) {
	// ICMP echo request.
	icmp := []byte{0x45, 0, 0, 28, 0, 0, 0, 0, 64, 1, 0, 0, 10, 64, 0, 2, 198, 51, 100, 1, 8, 0, 0, 0, 0, 0, 0, 0}
	if _, ok := parse(icmp); ok {
		t.Fatal("ICMP parsed as TCP/UDP")
	}
	frag := buildUDP(0, netip.MustParseAddrPort("10.64.0.2:1000"), netip.MustParseAddrPort("198.51.100.1:2000"), []byte("x"), 1)
	frag[6] |= 0x20 // more fragments
	if _, ok := parse(frag); ok {
		t.Fatal("a fragment was parsed")
	}
	if _, ok := parse([]byte{0x45, 0, 0}); ok {
		t.Fatal("a short packet was parsed")
	}
}

func TestBuildUDPChecksums(t *testing.T) {
	for _, tc := range []struct{ src, dst string }{
		{"198.51.100.1:53", "10.64.0.2:40000"},
		{"[2001:db8::1]:53", "[fd00:64::2]:40000"},
	} {
		src, dst := netip.MustParseAddrPort(tc.src), netip.MustParseAddrPort(tc.dst)
		payload := []byte("an answer of odd length")
		b := buildUDP(8, src, dst, payload, 7)[8:]
		p, ok := parse(b)
		if !ok || p.proto != UDP || p.src != src || p.dst != dst || string(p.payload) != string(payload) {
			t.Fatalf("parse: %+v %v", p, ok)
		}
		var u header.UDP
		var srcA, dstA tcpip.Address
		if src.Addr().Is6() {
			ip := header.IPv6(b)
			u, srcA, dstA = header.UDP(ip.Payload()), ip.SourceAddress(), ip.DestinationAddress()
		} else {
			ip := header.IPv4(b)
			if !ip.IsChecksumValid() {
				t.Fatal("bad IPv4 header checksum")
			}
			u, srcA, dstA = header.UDP(ip.Payload()), ip.SourceAddress(), ip.DestinationAddress()
		}
		if !u.IsChecksumValid(srcA, dstA, checksum.Checksum(u.Payload(), 0)) {
			t.Fatalf("bad UDP checksum for %s", tc.src)
		}
	}
}
