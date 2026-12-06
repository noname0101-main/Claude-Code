package core

import (
	"crypto/rand"
	"errors"
	"net/netip"
	"os"
	"runtime"
	"sync"
	"time"
)

// This file holds measurements for `nover bench`: they run the real code
// paths on the machine the command runs on, so an operator can see what a
// node's CPU and memory allow. Tests have their own benchmarks
// (bench_test.go); these exist because a deployed node has no Go toolchain.

// HandshakeRate runs the responder half of the Noise IK handshake (what a
// server does for every new or renewed session) on the calling goroutine
// for about d, and returns handshakes per second. The cookie and rate-limit
// checks in front of it are cheaper and not included.
func HandshakeRate(d time.Duration) (float64, error) {
	iPriv, err := GeneratePrivateKey()
	if err != nil {
		return 0, err
	}
	rPriv, err := GeneratePrivateKey()
	if err != nil {
		return 0, err
	}
	iPub, rPub := iPriv.PublicKey(), rPriv.PublicKey()
	var ssI, ssR [KeySize]byte
	if err := dh(&ssI, (*[KeySize]byte)(&iPriv), rPub[:]); err != nil {
		return 0, err
	}
	if err := dh(&ssR, (*[KeySize]byte)(&rPriv), iPub[:]); err != nil {
		return 0, err
	}
	pre := preMessageHash(rPub)
	msg1 := make([]byte, noiseInitLen)
	msg2 := make([]byte, noiseRespLen)
	var ist initiatorState
	ts := timestamp(time.Now())
	if err := createInitiation(&ist, msg1, iPub, rPub, &ssI, &pre, &ts); err != nil {
		return 0, err
	}
	start := time.Now()
	n := 0
	for time.Since(start) < d {
		for range 16 {
			var rst responderState
			if _, err := consumeInitiationStatic(&rst, msg1, &rPriv, &pre); err != nil {
				return 0, err
			}
			if _, err := consumeInitiationFinish(&rst, msg1, &ssR); err != nil {
				return 0, err
			}
			if _, _, err := createResponse(&rst, msg2); err != nil {
				return 0, err
			}
			n++
		}
	}
	return float64(n) / time.Since(start).Seconds(), nil
}

// PeerMemory adds n peers to a server device the way a managed node does
// (one SetPeers call) and returns the memory each one takes. With active,
// every peer also gets the queues and goroutines it has after its first
// handshake. Keys and addresses are made up; nothing touches the network.
func PeerMemory(n int, active bool) (bytesPerPeer float64, err error) {
	if n <= 0 || n > 1<<22 {
		return 0, errors.New("peer count out of range")
	}
	key, err := GeneratePrivateKey()
	if err != nil {
		return 0, err
	}
	tun := &idleTUN{closed: make(chan struct{})}
	bind := &idleBind{closed: make(chan struct{})}
	d, err := NewDevice(Config{Role: RoleServer, PrivateKey: key, TUN: tun, Bind: bind})
	if err != nil {
		return 0, err
	}
	if err := d.Start(); err != nil {
		d.Close()
		return 0, err
	}
	defer d.Close()

	peers := make([]PeerConfig, n)
	for i := range peers {
		var pub PublicKey
		if _, err := rand.Read(pub[:]); err != nil {
			return 0, err
		}
		// 10.64.0.0/10 numbering, like the API's device pool.
		ip := netip.AddrFrom4([4]byte{10, byte(64 + i>>16), byte(i >> 8), byte(i)})
		peers[i] = PeerConfig{PublicKey: pub, AllowedIPs: []netip.Prefix{netip.PrefixFrom(ip, 32)}}
	}
	before := usedMemory()
	if _, _, err := d.SetPeers(peers); err != nil {
		return 0, err
	}
	if active {
		for _, p := range d.peers.Load().byKey {
			p.hsMu.Lock()
			p.activateLocked()
			p.hsMu.Unlock()
		}
		// Let the new goroutines reach their first wait.
		time.Sleep(200 * time.Millisecond)
	}
	after := usedMemory()
	runtime.KeepAlive(peers)
	return float64(after-before) / float64(n), nil
}

// usedMemory is the live heap plus goroutine stacks after a full GC.
func usedMemory() uint64 {
	runtime.GC()
	runtime.GC()
	var m runtime.MemStats
	runtime.ReadMemStats(&m)
	return m.HeapAlloc + m.StackInuse
}

// idleTUN and idleBind are a device's TUN and UDP transport with no
// traffic: reads block until Close.
type idleTUN struct {
	closed chan struct{}
	once   sync.Once
}

func (t *idleTUN) Read([][]byte, []int, int) (int, error) {
	<-t.closed
	return 0, os.ErrClosed
}
func (t *idleTUN) Write(bufs [][]byte, _ int) (int, error) { return len(bufs), nil }
func (t *idleTUN) BatchSize() int                          { return 1 }
func (t *idleTUN) Close() error {
	t.once.Do(func() { close(t.closed) })
	return nil
}

type idleBind struct {
	closed chan struct{}
	once   sync.Once
}

func (b *idleBind) ReceiveFuncs() []ReceiveFunc {
	return []ReceiveFunc{func([][]byte, []int, []netip.AddrPort) (int, error) {
		<-b.closed
		return 0, os.ErrClosed
	}}
}
func (b *idleBind) Send([][]byte, netip.AddrPort) error { return nil }
func (b *idleBind) BatchSize() int                      { return 1 }
func (b *idleBind) Close() error {
	b.once.Do(func() { close(b.closed) })
	return nil
}
