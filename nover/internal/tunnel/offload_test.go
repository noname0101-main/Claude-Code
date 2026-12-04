//go:build linux

package tunnel

import (
	"bytes"
	"encoding/binary"
	"math/rand/v2"
	"testing"
)

// buildTCP builds an IPv4 or IPv6 TCP packet with the given payload. The
// TCP checksum field holds the pseudo-header sum, as the kernel leaves it
// for offloaded packets.
func buildTCP(v6 bool, payload []byte, flags byte, seq uint32) (pkt []byte, l4 int) {
	tcpLen := 20 + 12 // with options (e.g. timestamps)
	if v6 {
		l4 = 40
	} else {
		l4 = 20
	}
	pkt = make([]byte, l4+tcpLen+len(payload))
	if v6 {
		pkt[0] = 0x60
		binary.BigEndian.PutUint16(pkt[4:], uint16(tcpLen+len(payload)))
		pkt[6] = 6
		pkt[7] = 64
		pkt[8], pkt[23] = 0xfd, 1
		pkt[24], pkt[39] = 0xfd, 2
	} else {
		pkt[0] = 0x45
		binary.BigEndian.PutUint16(pkt[2:], uint16(len(pkt)))
		binary.BigEndian.PutUint16(pkt[4:], 1000)
		pkt[6] = 0x40 // DF
		pkt[8] = 64
		pkt[9] = 6
		copy(pkt[12:], []byte{10, 0, 0, 1, 10, 0, 0, 2})
		binary.BigEndian.PutUint16(pkt[10:], ^checksumFold(checksumAdd(0, pkt[:20])))
	}
	tcp := pkt[l4:]
	binary.BigEndian.PutUint16(tcp[0:], 40000)
	binary.BigEndian.PutUint16(tcp[2:], 443)
	binary.BigEndian.PutUint32(tcp[4:], seq)
	tcp[12] = byte(tcpLen/4) << 4
	tcp[13] = flags
	binary.BigEndian.PutUint16(tcp[14:], 65000)
	for i := 20; i < tcpLen; i++ {
		tcp[i] = 1 // NOP options
	}
	copy(tcp[tcpLen:], payload)
	binary.BigEndian.PutUint16(tcp[16:], checksumFold(pseudoHeaderSum(pkt, 6, len(tcp))))
	return pkt, l4
}

// verifyIPChecksums checks the IPv4 header and TCP checksums of pkt with a
// straightforward reference implementation.
func verifyChecksums(t *testing.T, pkt []byte, l4 int) {
	t.Helper()
	ref := func(b []byte, init uint32) uint16 {
		s := init
		for i := 0; i+1 < len(b); i += 2 {
			s += uint32(b[i])<<8 | uint32(b[i+1])
		}
		if len(b)%2 == 1 {
			s += uint32(b[len(b)-1]) << 8
		}
		for s>>16 != 0 {
			s = s&0xffff + s>>16
		}
		return uint16(s)
	}
	var pseudo uint32
	tcpLen := len(pkt) - l4
	if pkt[0]>>4 == 4 {
		if got := ref(pkt[:20], 0); got != 0xffff {
			t.Fatalf("bad IPv4 header checksum (sum %#x)", got)
		}
		if int(binary.BigEndian.Uint16(pkt[2:])) != len(pkt) {
			t.Fatal("bad IPv4 total length")
		}
		pseudo = uint32(ref(pkt[12:20], 0))
	} else {
		if int(binary.BigEndian.Uint16(pkt[4:])) != len(pkt)-40 {
			t.Fatal("bad IPv6 payload length")
		}
		pseudo = uint32(ref(pkt[8:40], 0))
	}
	pseudo += 6 + uint32(tcpLen)
	if got := ref(pkt[l4:], pseudo); got != 0xffff {
		t.Fatalf("bad TCP checksum (sum %#x)", got)
	}
}

func TestSplitGSO(t *testing.T) {
	for _, v6 := range []bool{false, true} {
		for _, size := range []int{1, 1399, 1400, 1401, 5000, 60000} {
			payload := make([]byte, size)
			for i := range payload {
				payload[i] = byte(rand.Uint32())
			}
			const mss = 1400
			pkt, l4 := buildTCP(v6, payload, tcpFlagPSH|tcpFlagFIN|tcpFlagCWR|0x10, 0xfffff000)
			h := vnetHdr{flags: vnetFlagNeedsCsum, gsoType: gsoTCPv4, gsoSize: mss, csumStart: uint16(l4), csumOffset: 16, hdrLen: uint16(l4 + 32)}
			if v6 {
				h.gsoType = gsoTCPv6
			}
			const off = 16
			bufs := make([][]byte, 128)
			for i := range bufs {
				bufs[i] = make([]byte, off+1500)
			}
			sizes := make([]int, 128)
			n, err := splitGSO(pkt, h, bufs, sizes, off)
			if err != nil {
				t.Fatal(err)
			}
			want := (size + mss - 1) / mss
			if n != want {
				t.Fatalf("v6=%v size %d: %d segments, want %d", v6, size, n, want)
			}
			var got []byte
			for i := range n {
				seg := bufs[i][off : off+sizes[i]]
				verifyChecksums(t, seg, l4)
				tcp := seg[l4:]
				if seq := binary.BigEndian.Uint32(tcp[4:]); seq != 0xfffff000+uint32(i*mss) {
					t.Fatalf("segment %d: seq %#x", i, seq)
				}
				last := i == n-1
				if (tcp[13]&tcpFlagFIN != 0) != last || (tcp[13]&tcpFlagPSH != 0) != last {
					t.Fatalf("segment %d: FIN/PSH flags %#x", i, tcp[13])
				}
				if (tcp[13]&tcpFlagCWR != 0) != (i == 0) {
					t.Fatalf("segment %d: CWR flag %#x", i, tcp[13])
				}
				if !v6 && binary.BigEndian.Uint16(seg[4:]) != 1000+uint16(i) {
					t.Fatalf("segment %d: IPv4 ID", i)
				}
				got = append(got, tcp[32:]...)
			}
			if !bytes.Equal(got, payload) {
				t.Fatalf("v6=%v size %d: payload mismatch", v6, size)
			}
		}
	}
}

func TestNeedsCsumNoGSO(t *testing.T) {
	pkt, l4 := buildTCP(false, []byte("hello, world!"), 0x18, 7)
	bufs := [][]byte{make([]byte, 1600)}
	sizes := []int{0}
	n, err := splitGSO(pkt, vnetHdr{flags: vnetFlagNeedsCsum, csumStart: uint16(l4), csumOffset: 16}, bufs, sizes, 16)
	if err != nil || n != 1 {
		t.Fatal(n, err)
	}
	verifyChecksums(t, bufs[0][16:16+sizes[0]], l4)
}

func TestSplitGSORejectsMalformed(t *testing.T) {
	pkt, l4 := buildTCP(false, make([]byte, 3000), 0x10, 1)
	bufs := [][]byte{make([]byte, 1600), make([]byte, 1600), make([]byte, 1600)}
	sizes := make([]int, 3)
	bad := []vnetHdr{
		{gsoType: gsoTCPv4, gsoSize: 0, csumStart: uint16(l4)},              // zero MSS
		{gsoType: gsoTCPv4, gsoSize: 1400, csumStart: 4000},                 // l4 beyond packet
		{gsoType: gsoTCPv4, gsoSize: 1400, csumStart: 8},                    // l4 inside IP header
		{gsoType: gsoTCPv6, gsoSize: 1400, csumStart: uint16(l4)},           // wrong IP version
		{gsoType: 3, gsoSize: 1400, csumStart: uint16(l4)},                  // UDP GSO not enabled
		{gsoType: gsoTCPv4, gsoSize: 100, csumStart: uint16(l4)},            // more segments than buffers
		{flags: vnetFlagNeedsCsum, csumStart: uint16(l4), csumOffset: 5000}, // checksum offset out of range
	}
	for i, h := range bad {
		if n, err := splitGSO(pkt, h, bufs, sizes, 16); err == nil {
			t.Errorf("case %d: accepted (%d packets)", i, n)
		}
	}
}

func FuzzSplitGSO(f *testing.F) {
	pkt, l4 := buildTCP(true, make([]byte, 3000), 0x10, 1)
	f.Add(pkt, byte(gsoTCPv6), uint16(1200), uint16(l4), byte(1))
	f.Fuzz(func(t *testing.T, pkt []byte, gso byte, mss, l4 uint16, flags byte) {
		bufs := make([][]byte, 8)
		for i := range bufs {
			bufs[i] = make([]byte, 16+1500)
		}
		sizes := make([]int, 8)
		_, _ = splitGSO(pkt, vnetHdr{flags: flags, gsoType: gso, gsoSize: mss, csumStart: l4, csumOffset: 16}, bufs, sizes, 16)
	})
}
