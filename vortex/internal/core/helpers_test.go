package core

import (
	"encoding/binary"
	"log/slog"
	"net"
	"net/netip"
	"os"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

// ------------------------------------------------------------------ memTUN

type memTUN struct {
	in        chan []byte
	out       chan []byte
	closed    chan struct{}
	closeOnce sync.Once
}

func newMemTUN() *memTUN {
	return &memTUN{in: make(chan []byte, 1024), out: make(chan []byte, 1024), closed: make(chan struct{})}
}

func (t *memTUN) Read(bufs [][]byte, sizes []int, offset int) (int, error) {
	select {
	case p := <-t.in:
		sizes[0] = copy(bufs[0][offset:], p)
		n := 1
		for n < len(bufs) {
			select {
			case p := <-t.in:
				sizes[n] = copy(bufs[n][offset:], p)
				n++
			default:
				return n, nil
			}
		}
		return n, nil
	case <-t.closed:
		return 0, os.ErrClosed
	}
}

func (t *memTUN) Write(bufs [][]byte, offset int) (int, error) {
	for _, b := range bufs {
		p := append([]byte(nil), b[offset:]...)
		select {
		case t.out <- p:
		case <-t.closed:
			return 0, os.ErrClosed
		}
	}
	return len(bufs), nil
}

func (t *memTUN) BatchSize() int { return 32 }

func (t *memTUN) Close() error {
	t.closeOnce.Do(func() { close(t.closed) })
	return nil
}

// ------------------------------------------------------------------ memNet

type memPkt struct {
	data []byte
	src  netip.AddrPort
}

// memNet is an in-process datagram network. tap, if set, sees every
// datagram and may drop it.
type memNet struct {
	mu    sync.Mutex
	nodes map[netip.AddrPort]*memBind
	tap   func(src, dst netip.AddrPort, pkt []byte) bool
}

func newMemNet() *memNet { return &memNet{nodes: map[netip.AddrPort]*memBind{}} }

type memBind struct {
	net       *memNet
	addr      atomic.Pointer[netip.AddrPort]
	rx        chan memPkt
	closed    chan struct{}
	closeOnce sync.Once
	sent      atomic.Uint64
}

func (n *memNet) bind(addr string) *memBind {
	ap := netip.MustParseAddrPort(addr)
	b := &memBind{net: n, rx: make(chan memPkt, 4096), closed: make(chan struct{})}
	b.addr.Store(&ap)
	n.mu.Lock()
	n.nodes[ap] = b
	n.mu.Unlock()
	return b
}

// move re-registers the bind under a new address (client roaming).
func (b *memBind) move(addr string) {
	ap := netip.MustParseAddrPort(addr)
	b.net.mu.Lock()
	delete(b.net.nodes, *b.addr.Load())
	b.net.nodes[ap] = b
	b.net.mu.Unlock()
	b.addr.Store(&ap)
}

func (b *memBind) inject(data []byte, src netip.AddrPort) {
	b.rx <- memPkt{append([]byte(nil), data...), src}
}

func (b *memBind) Send(bufs [][]byte, ep netip.AddrPort) error {
	select {
	case <-b.closed:
		return net.ErrClosed
	default:
	}
	src := *b.addr.Load()
	b.net.mu.Lock()
	dst := b.net.nodes[ep]
	tap := b.net.tap
	b.net.mu.Unlock()
	for _, p := range bufs {
		b.sent.Add(1)
		c := append([]byte(nil), p...)
		if tap != nil && !tap(src, ep, c) {
			continue
		}
		if dst == nil {
			continue
		}
		select {
		case dst.rx <- memPkt{c, src}:
		default:
		}
	}
	return nil
}

func (b *memBind) recv(bufs [][]byte, sizes []int, eps []netip.AddrPort) (int, error) {
	select {
	case p := <-b.rx:
		sizes[0], eps[0] = copy(bufs[0], p.data), p.src
		n := 1
		for n < len(bufs) {
			select {
			case p := <-b.rx:
				sizes[n], eps[n] = copy(bufs[n], p.data), p.src
				n++
			default:
				return n, nil
			}
		}
		return n, nil
	case <-b.closed:
		return 0, net.ErrClosed
	}
}

func (b *memBind) ReceiveFuncs() []ReceiveFunc { return []ReceiveFunc{b.recv} }
func (b *memBind) BatchSize() int              { return 32 }
func (b *memBind) Close() error {
	b.closeOnce.Do(func() { close(b.closed) })
	return nil
}

// --------------------------------------------------------------- test pair

type testPair struct {
	net                  *memNet
	srvTUN, cliTUN       *memTUN
	srvBind, cliBind     *memBind
	srv, cli             *Device
	srvPeer, cliPeer     *Peer // srvPeer: the client as seen by the server
	srvPriv, cliPriv     PrivateKey
	srvAddr, cliAddr     netip.AddrPort
	clientIP4, clientIP6 netip.Addr
}

func testLogger(t testing.TB) *slog.Logger {
	if os.Getenv("VORTEX_TEST_LOG") != "" {
		return slog.New(slog.NewTextHandler(os.Stderr, &slog.HandlerOptions{Level: slog.LevelDebug}))
	}
	return slog.New(slog.DiscardHandler)
}

func newTestPair(t testing.TB, mutate func(srv, cli *Config)) *testPair {
	t.Helper()
	tp := &testPair{net: newMemNet()}
	var err error
	if tp.srvPriv, err = GeneratePrivateKey(); err != nil {
		t.Fatal(err)
	}
	if tp.cliPriv, err = GeneratePrivateKey(); err != nil {
		t.Fatal(err)
	}
	tp.srvAddr = netip.MustParseAddrPort("192.0.2.1:51443")
	tp.cliAddr = netip.MustParseAddrPort("198.51.100.7:40000")
	tp.clientIP4 = netip.MustParseAddr("10.77.0.2")
	tp.clientIP6 = netip.MustParseAddr("fd77::2")
	tp.srvTUN, tp.cliTUN = newMemTUN(), newMemTUN()
	tp.srvBind, tp.cliBind = tp.net.bind(tp.srvAddr.String()), tp.net.bind(tp.cliAddr.String())

	scfg := Config{Role: RoleServer, PrivateKey: tp.srvPriv, TUN: tp.srvTUN, Bind: tp.srvBind,
		Logger: testLogger(t).With("dev", "srv"), PadMultiple: 16, Workers: 2}
	ccfg := Config{Role: RoleClient, PrivateKey: tp.cliPriv, TUN: tp.cliTUN, Bind: tp.cliBind,
		Logger: testLogger(t).With("dev", "cli"), PadMultiple: 16, Workers: 2}
	if mutate != nil {
		mutate(&scfg, &ccfg)
	}
	if tp.srv, err = NewDevice(scfg); err != nil {
		t.Fatal(err)
	}
	if tp.cli, err = NewDevice(ccfg); err != nil {
		t.Fatal(err)
	}
	if tp.srvPeer, err = tp.srv.AddPeer(PeerConfig{Name: "client", PublicKey: tp.cliPriv.PublicKey(),
		AllowedIPs: []netip.Prefix{netip.PrefixFrom(tp.clientIP4, 32), netip.PrefixFrom(tp.clientIP6, 128)}}); err != nil {
		t.Fatal(err)
	}
	if tp.cliPeer, err = tp.cli.AddPeer(PeerConfig{Name: "server", PublicKey: tp.srvPriv.PublicKey(),
		Endpoint: tp.srvAddr, PersistentKeepalive: 25 * time.Second}); err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() {
		tp.cli.Close()
		tp.srv.Close()
	})
	return tp
}

func (tp *testPair) start(t testing.TB) {
	t.Helper()
	if err := tp.srv.Start(); err != nil {
		t.Fatal(err)
	}
	if err := tp.cli.Start(); err != nil {
		t.Fatal(err)
	}
}

// ipv4Packet builds a minimal IPv4/UDP packet with the given payload size.
func ipv4Packet(src, dst netip.Addr, payload int, tag byte) []byte {
	p := make([]byte, 28+payload)
	p[0] = 0x45
	binary.BigEndian.PutUint16(p[2:4], uint16(len(p)))
	p[8] = 64
	p[9] = 17
	s, d := src.As4(), dst.As4()
	copy(p[12:16], s[:])
	copy(p[16:20], d[:])
	binary.BigEndian.PutUint16(p[24:26], uint16(8+payload))
	for i := 28; i < len(p); i++ {
		p[i] = tag
	}
	return p
}

func ipv6Packet(src, dst netip.Addr, payload int, tag byte) []byte {
	p := make([]byte, 48+payload)
	p[0] = 0x60
	binary.BigEndian.PutUint16(p[4:6], uint16(8+payload))
	p[6] = 17
	p[7] = 64
	s, d := src.As16(), dst.As16()
	copy(p[8:24], s[:])
	copy(p[24:40], d[:])
	for i := 48; i < len(p); i++ {
		p[i] = tag
	}
	return p
}

func expectPacket(t testing.TB, ch chan []byte, want []byte, timeout time.Duration) {
	t.Helper()
	deadline := time.After(timeout)
	for {
		select {
		case got := <-ch:
			if string(got) == string(want) {
				return
			}
		case <-deadline:
			t.Fatalf("expected packet not delivered within %v", timeout)
		}
	}
}

func expectNoPacket(t testing.TB, ch chan []byte, timeout time.Duration) {
	t.Helper()
	select {
	case got := <-ch:
		t.Fatalf("unexpected packet delivered (%d bytes)", len(got))
	case <-time.After(timeout):
	}
}

func waitFor(t testing.TB, timeout time.Duration, what string, cond func() bool) {
	t.Helper()
	deadline := time.Now().Add(timeout)
	for time.Now().Before(deadline) {
		if cond() {
			return
		}
		time.Sleep(5 * time.Millisecond)
	}
	t.Fatalf("timed out waiting for %s", what)
}
