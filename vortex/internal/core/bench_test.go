package core

import (
	"crypto/rand"
	"fmt"
	"net/netip"
	"testing"
	"time"
)

// benchKeypair returns a matched sender/receiver keypair.
func benchKeypair(tb testing.TB) (sendKP, recvKP *Keypair) {
	var k1, k2 [KeySize]byte
	rand.Read(k1[:])
	rand.Read(k2[:])
	a1, a2 := k1, k2
	sendKP = newKeypair(&a1, &a2, true, nil, 0)
	b1, b2 := k2, k1
	recvKP = newKeypair(&b1, &b2, false, nil, 0)
	return
}

func benchDevice(tb testing.TB) *Device {
	k, _ := GeneratePrivateKey()
	d, err := NewDevice(Config{Role: RoleServer, PrivateKey: k, TUN: newMemTUN(), Bind: newMemNet().bind("192.0.2.1:1"), PadMultiple: 16})
	if err != nil {
		tb.Fatal(err)
	}
	return d
}

var benchSizes = []int{64, 512, 1420}

// BenchmarkEncrypt measures the full per-packet send transform: padding,
// header, ChaCha20-Poly1305 seal and header masking.
func BenchmarkEncrypt(b *testing.B) {
	for _, size := range benchSizes {
		b.Run(fmt.Sprintf("%dB", size), func(b *testing.B) {
			d := benchDevice(b)
			skp, _ := benchKeypair(b)
			bt := d.outPool.get(false, nil)
			bt.kp = skp
			bt.n = 1
			b.SetBytes(int64(size))
			b.ReportAllocs()
			b.ResetTimer()
			for i := 0; i < b.N; i++ {
				e := &bt.elems[0]
				e.n, e.pad, e.ctr = size, true, uint64(i)
				d.encryptBatch(bt)
			}
		})
	}
}

// BenchmarkDecrypt measures the per-packet receive transform: unmask, index
// parse, ChaCha20-Poly1305 open and replay-window check.
func BenchmarkDecrypt(b *testing.B) {
	for _, size := range benchSizes {
		b.Run(fmt.Sprintf("%dB", size), func(b *testing.B) {
			d := benchDevice(b)
			skp, rkp := benchKeypair(b)
			out := d.outPool.get(false, nil)
			out.kp, out.n = skp, 1
			in := d.inPool.get(false, nil)
			in.n = 1
			// Pre-encrypt b.N distinct packets lazily in chunks to keep
			// replay semantics realistic (every counter is fresh).
			const chunk = 1024
			wire := make([][]byte, chunk)
			b.SetBytes(int64(size))
			b.ReportAllocs()
			b.ResetTimer()
			for i := 0; i < b.N; i++ {
				if i%chunk == 0 {
					b.StopTimer()
					for j := range chunk {
						e := &out.elems[0]
						e.n, e.pad, e.ctr = size, true, uint64(i+j)
						d.encryptBatch(out)
						wire[j] = append(wire[j][:0], e.buf[:e.n]...)
					}
					b.StartTimer()
				}
				w := wire[i%chunk]
				e := &in.elems[0]
				copy(e.buf, w)
				pkt := e.buf[:len(w)]
				if d.mask.unmask(pkt) != msgData {
					b.Fatal("unmask")
				}
				e.kp, e.ctr, e.n = rkp, headerCounter(pkt), len(pkt)
				d.decryptBatch(in)
				if !e.ok || !rkp.replay.check(e.ctr) {
					b.Fatal("decrypt")
				}
			}
		})
	}
}

// BenchmarkEncryptBatch128 encrypts full 128-packet batches of MTU-sized
// packets, the unit of work of one crypto worker.
func BenchmarkEncryptBatch128(b *testing.B) {
	d := benchDevice(b)
	skp, _ := benchKeypair(b)
	bt := d.outPool.get(false, nil)
	bt.kp, bt.n = skp, maxBatch
	b.SetBytes(int64(1420 * maxBatch))
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		for j := range maxBatch {
			e := &bt.elems[j]
			e.n, e.pad, e.ctr = 1420, true, uint64(i*maxBatch+j)
		}
		d.encryptBatch(bt)
	}
}

// BenchmarkHandshake measures a full Noise IK handshake (both sides).
func BenchmarkHandshake(b *testing.B) {
	iPriv, _ := GeneratePrivateKey()
	rPriv, _ := GeneratePrivateKey()
	iPub, rPub := iPriv.PublicKey(), rPriv.PublicKey()
	var ssI, ssR [KeySize]byte
	dh(&ssI, (*[KeySize]byte)(&iPriv), rPub[:])
	dh(&ssR, (*[KeySize]byte)(&rPriv), iPub[:])
	pre := preMessageHash(rPub)
	msg1 := make([]byte, noiseInitLen)
	msg2 := make([]byte, noiseRespLen)
	b.ReportAllocs()
	for i := 0; i < b.N; i++ {
		var ist initiatorState
		var rst responderState
		ts := timestamp(time.Now())
		if err := createInitiation(&ist, msg1, iPub, rPub, &ssI, &pre, &ts); err != nil {
			b.Fatal(err)
		}
		if _, err := consumeInitiationStatic(&rst, msg1, &rPriv, &pre); err != nil {
			b.Fatal(err)
		}
		if _, err := consumeInitiationFinish(&rst, msg1, &ssR); err != nil {
			b.Fatal(err)
		}
		if _, _, err := createResponse(&rst, msg2); err != nil {
			b.Fatal(err)
		}
		if _, _, err := consumeResponse(&ist, msg2, &iPriv); err != nil {
			b.Fatal(err)
		}
	}
}

// TestHotPathZeroAlloc asserts that the per-packet transforms allocate
// nothing.
func TestHotPathZeroAlloc(t *testing.T) {
	d := benchDevice(t)
	skp, rkp := benchKeypair(t)
	out := d.outPool.get(false, nil)
	out.kp, out.n = skp, 1
	in := d.inPool.get(false, nil)
	in.n = 1
	var ctr uint64
	allocs := testing.AllocsPerRun(1000, func() {
		e := &out.elems[0]
		e.n, e.pad, e.ctr = 1400, true, ctr
		ctr++
		d.encryptBatch(out)
		ie := &in.elems[0]
		copy(ie.buf, e.buf[:e.n])
		pkt := ie.buf[:e.n]
		if d.mask.unmask(pkt) != msgData {
			t.Fatal("unmask")
		}
		ie.kp, ie.ctr, ie.n = rkp, headerCounter(pkt), len(pkt)
		d.decryptBatch(in)
		if !ie.ok || !rkp.replay.check(ie.ctr) {
			t.Fatal("decrypt")
		}
		_, _ = d.indexes.lookup(12345)
		_ = d.peers.Load().routes.lookup(netip.MustParseAddr("10.0.0.1"))
	})
	if allocs != 0 {
		t.Fatalf("hot path allocates %.1f times per packet", allocs)
	}
}
