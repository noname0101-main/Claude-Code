package core_test

import (
	"encoding/binary"
	"net/netip"
	"os"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/noname0101-main/Claude-Code/vortex/internal/core"
	"github.com/noname0101-main/Claude-Code/vortex/internal/udp"
)

// genTUN produces copies of a template IPv4 packet as fast as the device
// reads them, up to a budget, emulating a TUN that delivers GSO batches.
type genTUN struct {
	pkt       []byte
	budget    atomic.Int64
	closed    chan struct{}
	closeOnce sync.Once
	batch     int
}

func (g *genTUN) Read(bufs [][]byte, sizes []int, offset int) (int, error) {
	for {
		select {
		case <-g.closed:
			return 0, os.ErrClosed
		default:
		}
		n := min(len(bufs), g.batch)
		left := g.budget.Add(-int64(n))
		if left < 0 {
			n += int(left)
			g.budget.Store(0)
		}
		if n <= 0 {
			time.Sleep(time.Millisecond)
			continue
		}
		for i := 0; i < n; i++ {
			sizes[i] = copy(bufs[i][offset:], g.pkt)
		}
		return n, nil
	}
}

func (g *genTUN) Write(bufs [][]byte, offset int) (int, error) { return len(bufs), nil }
func (g *genTUN) BatchSize() int                               { return g.batch }
func (g *genTUN) Close() error {
	g.closeOnce.Do(func() { close(g.closed) })
	return nil
}

// sinkTUN counts what the device writes.
type sinkTUN struct {
	pkts, bytes atomic.Int64
	closed      chan struct{}
	closeOnce   sync.Once
}

func (s *sinkTUN) Read(bufs [][]byte, sizes []int, offset int) (int, error) {
	<-s.closed
	return 0, os.ErrClosed
}

func (s *sinkTUN) Write(bufs [][]byte, offset int) (int, error) {
	var b int64
	for _, p := range bufs {
		b += int64(len(p) - offset)
	}
	s.pkts.Add(int64(len(bufs)))
	s.bytes.Add(b)
	return len(bufs), nil
}
func (s *sinkTUN) BatchSize() int { return 128 }
func (s *sinkTUN) Close() error {
	s.closeOnce.Do(func() { close(s.closed) })
	return nil
}

// BenchmarkLoopbackThroughput sends b.N MTU-sized packets from a client
// device to a server device over real UDP sockets on 127.0.0.1 (full
// pipeline: batching, parallel crypto, recvmmsg/sendmmsg, replay checks,
// anti-spoofing). It reports delivered throughput and loss.
func BenchmarkLoopbackThroughput(b *testing.B) {
	const size = 1420
	loop := netip.MustParseAddr("127.0.0.1")
	srvKey, _ := core.GeneratePrivateKey()
	cliKey, _ := core.GeneratePrivateKey()
	srvBind, err := udp.Open(udp.Options{ListenAddrs: []netip.Addr{loop}})
	if err != nil {
		b.Fatal(err)
	}
	cliBind, err := udp.Open(udp.Options{ListenAddrs: []netip.Addr{loop}})
	if err != nil {
		b.Fatal(err)
	}
	pkt := make([]byte, size)
	pkt[0] = 0x45
	binary.BigEndian.PutUint16(pkt[2:4], size)
	pkt[9] = 17
	copy(pkt[12:16], []byte{10, 77, 0, 2})
	copy(pkt[16:20], []byte{10, 99, 0, 1})
	gen := &genTUN{pkt: pkt, closed: make(chan struct{}), batch: 64}
	sink := &sinkTUN{closed: make(chan struct{})}

	srv, err := core.NewDevice(core.Config{Role: core.RoleServer, PrivateKey: srvKey, TUN: sink, Bind: srvBind, PadMultiple: 16, LargeRxBuffers: true})
	if err != nil {
		b.Fatal(err)
	}
	cli, err := core.NewDevice(core.Config{Role: core.RoleClient, PrivateKey: cliKey, TUN: gen, Bind: cliBind, PadMultiple: 16})
	if err != nil {
		b.Fatal(err)
	}
	if _, err := srv.AddPeer(core.PeerConfig{PublicKey: cliKey.PublicKey(), AllowedIPs: []netip.Prefix{netip.MustParsePrefix("10.77.0.2/32")}}); err != nil {
		b.Fatal(err)
	}
	if _, err := cli.AddPeer(core.PeerConfig{PublicKey: srvKey.PublicKey(), Endpoint: netip.AddrPortFrom(loop, srvBind.LocalPort())}); err != nil {
		b.Fatal(err)
	}
	srv.Start()
	cli.Start()
	defer srv.Close()
	defer cli.Close()

	// Warm up: establish the session.
	gen.budget.Store(1)
	deadline := time.Now().Add(5 * time.Second)
	for sink.pkts.Load() == 0 && time.Now().Before(deadline) {
		time.Sleep(time.Millisecond)
	}
	if sink.pkts.Load() == 0 {
		b.Fatal("no session")
	}
	startPkts, startBytes := sink.pkts.Load(), sink.bytes.Load()
	b.SetBytes(size)
	b.ResetTimer()
	start := time.Now()
	gen.budget.Store(int64(b.N))
	// Wait until delivery stalls (everything arrived or the rest was lost).
	last, lastChange := int64(-1), time.Now()
	for {
		cur := sink.pkts.Load() - startPkts
		if cur >= int64(b.N) {
			break
		}
		if cur != last {
			last, lastChange = cur, time.Now()
		} else if time.Since(lastChange) > 200*time.Millisecond {
			break
		}
		time.Sleep(time.Millisecond)
	}
	var elapsed time.Duration
	if sink.pkts.Load()-startPkts >= int64(b.N) {
		elapsed = time.Since(start)
	} else {
		elapsed = lastChange.Sub(start)
	}
	b.StopTimer()
	delivered := sink.pkts.Load() - startPkts
	bytes := sink.bytes.Load() - startBytes
	if elapsed > 0 {
		b.ReportMetric(float64(bytes*8)/elapsed.Seconds()/1e9, "Gbit/s")
	}
	b.ReportMetric(100*float64(int64(b.N)-delivered)/float64(b.N), "%loss")
}
