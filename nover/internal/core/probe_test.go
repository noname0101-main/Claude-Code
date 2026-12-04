package core_test

import (
	"context"
	"net/netip"
	"os"
	"testing"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/core"
	"github.com/noname0101-main/Claude-Code/nover/internal/udp"
)

type idleTUN struct{ closed chan struct{} }

func (t *idleTUN) Read(bufs [][]byte, sizes []int, offset int) (int, error) {
	<-t.closed
	return 0, os.ErrClosed
}
func (t *idleTUN) Write(bufs [][]byte, offset int) (int, error) { return len(bufs), nil }
func (t *idleTUN) BatchSize() int                               { return 1 }
func (t *idleTUN) Close() error                                 { close(t.closed); return nil }

func TestProbeRTT(t *testing.T) {
	srvKey, _ := core.GeneratePrivateKey()
	srvPub := srvKey.PublicKey()
	bind, err := udp.Open(udp.Options{ListenAddrs: []netip.Addr{netip.MustParseAddr("127.0.0.1")}})
	if err != nil {
		t.Fatal(err)
	}
	dev, err := core.NewDevice(core.Config{Role: core.RoleServer, PrivateKey: srvKey, TUN: &idleTUN{closed: make(chan struct{})}, Bind: bind})
	if err != nil {
		t.Fatal(err)
	}
	known, _ := core.GeneratePrivateKey()
	if _, err := dev.AddPeer(core.PeerConfig{PublicKey: known.PublicKey(), AllowedIPs: []netip.Prefix{netip.MustParsePrefix("10.9.0.2/32")}}); err != nil {
		t.Fatal(err)
	}
	if err := dev.Start(); err != nil {
		t.Fatal(err)
	}
	defer dev.Close()
	ep := netip.AddrPortFrom(netip.MustParseAddr("127.0.0.1"), bind.LocalPort())

	rtt, err := core.ProbeRTT(context.Background(), known, srvPub, ep)
	if err != nil || rtt <= 0 || rtt > time.Second {
		t.Fatalf("probe: rtt %v err %v", rtt, err)
	}
	// Probing again is fine (the server rate-limits initiations per peer to
	// one per 20 ms).
	time.Sleep(30 * time.Millisecond)
	if _, err := core.ProbeRTT(context.Background(), known, srvPub, ep); err != nil {
		t.Fatal(err)
	}
	// An unregistered key gets no answer at all.
	stranger, _ := core.GeneratePrivateKey()
	ctx, cancel := context.WithTimeout(context.Background(), 300*time.Millisecond)
	defer cancel()
	if _, err := core.ProbeRTT(ctx, stranger, srvPub, ep); err == nil {
		t.Fatal("server answered an unknown key")
	}
	// The wrong server key: the server cannot verify mac1 and stays silent.
	ctx2, cancel2 := context.WithTimeout(context.Background(), 300*time.Millisecond)
	defer cancel2()
	if _, err := core.ProbeRTT(ctx2, known, stranger.PublicKey(), ep); err == nil {
		t.Fatal("probe with the wrong server key succeeded")
	}
}
