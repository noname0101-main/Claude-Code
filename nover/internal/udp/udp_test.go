package udp

import (
	"bytes"
	"net/netip"
	"testing"
	"time"
)

func TestLoopbackBatch(t *testing.T) {
	a, err := Open(Options{ListenAddrs: []netip.Addr{netip.MustParseAddr("127.0.0.1")}})
	if err != nil {
		t.Fatal(err)
	}
	defer a.Close()
	b, err := Open(Options{ListenAddrs: []netip.Addr{netip.MustParseAddr("127.0.0.1")}})
	if err != nil {
		t.Fatal(err)
	}
	defer b.Close()
	dst := netip.AddrPortFrom(netip.MustParseAddr("127.0.0.1"), b.LocalPort())
	const n = 50
	var out [][]byte
	for i := range n {
		out = append(out, bytes.Repeat([]byte{byte(i)}, 100+i))
	}
	if err := a.Send(out, dst); err != nil {
		t.Fatal(err)
	}
	if err := a.SetDontFragment(true); err != nil {
		t.Fatal(err)
	}
	if err := a.SetDontFragment(false); err != nil {
		t.Fatal(err)
	}
	recv := b.ReceiveFuncs()[0]
	bufs := make([][]byte, BatchSize)
	for i := range bufs {
		bufs[i] = make([]byte, 2048)
	}
	sizes := make([]int, BatchSize)
	eps := make([]netip.AddrPort, BatchSize)
	got := 0
	deadline := time.Now().Add(2 * time.Second)
	for got < n && time.Now().Before(deadline) {
		k, err := recv(bufs, sizes, eps)
		if err != nil {
			t.Fatal(err)
		}
		for i := 0; i < k; i++ {
			if !bytes.Equal(bufs[i][:sizes[i]], out[got]) {
				t.Fatalf("datagram %d mismatch", got)
			}
			if eps[i].Port() != a.LocalPort() || eps[i].Addr().String() != "127.0.0.1" {
				t.Fatalf("bad source %v", eps[i])
			}
			got++
		}
	}
	if got != n {
		t.Fatalf("received %d/%d", got, n)
	}
}

func TestReceiveSendZeroAlloc(t *testing.T) {
	a, _ := Open(Options{ListenAddrs: []netip.Addr{netip.MustParseAddr("127.0.0.1")}})
	defer a.Close()
	dst := netip.AddrPortFrom(netip.MustParseAddr("127.0.0.1"), a.LocalPort())
	recv := a.ReceiveFuncs()[0]
	bufs := [][]byte{make([]byte, 2048)}
	sizes := make([]int, 1)
	eps := make([]netip.AddrPort, 1)
	pkt := [][]byte{make([]byte, 1400)}
	allocs := testing.AllocsPerRun(500, func() {
		if err := a.Send(pkt, dst); err != nil {
			t.Fatal(err)
		}
		if _, err := recv(bufs, sizes, eps); err != nil {
			t.Fatal(err)
		}
	})
	if allocs != 0 {
		t.Fatalf("send+receive allocate %.1f times", allocs)
	}
}

func TestFromFiles(t *testing.T) {
	orig, err := Open(Options{ListenAddrs: []netip.Addr{netip.MustParseAddr("127.0.0.1")}})
	if err != nil {
		t.Fatal(err)
	}
	port := orig.LocalPort()
	files, err := orig.Files()
	if err != nil {
		t.Fatal(err)
	}
	orig.Close() // the inherited duplicates keep the socket alive
	b, err := FromFiles(files, Options{DisablePMTUD: true})
	if err != nil {
		t.Fatal(err)
	}
	defer b.Close()
	if b.LocalPort() != port {
		t.Fatalf("port %d, want %d", b.LocalPort(), port)
	}
	peer, err := Open(Options{ListenAddrs: []netip.Addr{netip.MustParseAddr("127.0.0.1")}})
	if err != nil {
		t.Fatal(err)
	}
	defer peer.Close()
	dst := netip.AddrPortFrom(netip.MustParseAddr("127.0.0.1"), port)
	if err := peer.Send([][]byte{[]byte("hello")}, dst); err != nil {
		t.Fatal(err)
	}
	bufs := [][]byte{make([]byte, 100)}
	for len(bufs) < BatchSize {
		bufs = append(bufs, make([]byte, 100))
	}
	sizes := make([]int, BatchSize)
	eps := make([]netip.AddrPort, BatchSize)
	n, err := b.ReceiveFuncs()[0](bufs, sizes, eps)
	if err != nil || n != 1 || string(bufs[0][:sizes[0]]) != "hello" {
		t.Fatalf("n=%d err=%v", n, err)
	}
	if err := b.Send([][]byte{[]byte("back")}, eps[0]); err != nil {
		t.Fatal(err)
	}
}
