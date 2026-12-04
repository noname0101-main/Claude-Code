package core

import (
	"encoding/binary"
	"net/netip"

	"golang.org/x/crypto/chacha20"
)

// Message types (only ever visible after unmasking).
const (
	msgInit     = 1
	msgResponse = 2
	msgCookie   = 3
	msgData     = 4
)

// Wire sizes.
const (
	headerSize = 16
	// MessageOverhead is the number of bytes a data packet adds to the inner
	// IP packet (header + AEAD tag), excluding the outer IP/UDP headers.
	MessageOverhead = headerSize + tagSize

	maskedEphemeralEnd = headerSize + KeySize // handshake msgs also mask e

	initMinSize   = headerSize + noiseInitLen + 2*macSize        // 156
	respMinSize   = headerSize + noiseRespLen + macSize          // 80
	cookieNonce   = 24                                           // XChaCha20 nonce
	cookieMinSize = headerSize + cookieNonce + macSize + tagSize // 72
	dataMinSize   = headerSize + tagSize                         // 32

	// maxHandshakePad bounds random padding added to handshake messages.
	maxHandshakePad = 96
	// maxHandshakeSize is the largest handshake datagram we accept.
	maxHandshakeSize = initMinSize + maxHandshakePad

	// Control messages carried inside data packets. IP packets start with
	// nibble 4 or 6, so these first bytes never collide with IP traffic.
	ctrlKeepalive  = 0x00 // padding only
	ctrlProbe      = 0x01 // PMTU probe: type | id(4) | padding to probe size
	ctrlProbeAck   = 0x02 // PMTU probe ack: type | id(4) | size(2)
	ctrlProbeLen   = 5
	ctrlProbeAckLn = 7
)

// Labels for key derivation from static public keys.
var (
	labelMask   = []byte("vortex-v1 mask")
	labelMAC1   = []byte("vortex-v1 mac1")
	labelCookie = []byte("vortex-v1 cookie")
)

// masker hides the header (and handshake ephemeral keys) of every datagram.
// The ChaCha20 keystream is keyed by a key derived from the server's static
// public key, and nonced by the last 12 bytes of the datagram, which are
// always an AEAD tag or a MAC and therefore pseudo-random.
type masker struct {
	key [KeySize]byte
}

func newMasker(serverPub PublicKey) masker {
	return masker{key: hashConcat(labelMask, serverPub[:])}
}

// keystream fills ks with 64 bytes of keystream for the datagram pkt.
// pkt must be at least 32 bytes long.
func (m *masker) keystream(pkt []byte, ks *[64]byte) {
	clear(ks[:])
	c, err := chacha20.NewUnauthenticatedCipher(m.key[:], pkt[len(pkt)-chacha20.NonceSize:])
	if err != nil {
		panic("vortex: chacha20 init")
	}
	c.XORKeyStream(ks[:], ks[:])
}

// mask hides the header (and, for handshake messages, the ephemeral key).
// It must be called after the trailing tag/MAC has been written.
func (m *masker) mask(pkt []byte) {
	var ks [64]byte
	typ := pkt[0]
	m.keystream(pkt, &ks)
	n := headerSize
	if (typ == msgInit || typ == msgResponse) && len(pkt) >= maskedEphemeralEnd+macSize {
		n = maskedEphemeralEnd
	}
	xorBytes(pkt[:n], ks[:n])
}

// unmask reveals the header in place and returns the message type, or 0 if
// the datagram is not a well-formed Vortex message. Reserved header bytes
// must be zero, which rejects ~all foreign traffic before any further work.
func (m *masker) unmask(pkt []byte) byte {
	if len(pkt) < dataMinSize {
		return 0
	}
	var ks [64]byte
	m.keystream(pkt, &ks)
	var hdr [headerSize]byte
	for i := range hdr {
		hdr[i] = pkt[i] ^ ks[i]
	}
	if hdr[1]|hdr[2]|hdr[3] != 0 {
		return 0
	}
	typ := hdr[0]
	switch typ {
	case msgInit:
		if len(pkt) < initMinSize || len(pkt) > maxHandshakeSize || !zero(hdr[8:16]) {
			return 0
		}
	case msgResponse:
		if len(pkt) < respMinSize || len(pkt) > maxHandshakeSize || !zero(hdr[12:16]) {
			return 0
		}
	case msgCookie:
		if len(pkt) < cookieMinSize || len(pkt) > maxHandshakeSize || !zero(hdr[8:16]) {
			return 0
		}
	case msgData:
	default:
		return 0
	}
	copy(pkt[:headerSize], hdr[:])
	if typ == msgInit || typ == msgResponse {
		xorBytes(pkt[headerSize:maskedEphemeralEnd], ks[headerSize:maskedEphemeralEnd])
	}
	return typ
}

func xorBytes(dst, ks []byte) {
	for i := range dst {
		dst[i] ^= ks[i]
	}
}

func zero(b []byte) bool {
	var acc byte
	for _, v := range b {
		acc |= v
	}
	return acc == 0
}

func putHeader(pkt []byte, typ byte, idx uint32) {
	pkt[0] = typ
	pkt[1], pkt[2], pkt[3] = 0, 0, 0
	binary.LittleEndian.PutUint32(pkt[4:8], idx)
	clear(pkt[8:headerSize])
}

func headerIndex(pkt []byte) uint32 { return binary.LittleEndian.Uint32(pkt[4:8]) }

func headerCounter(pkt []byte) uint64 { return binary.LittleEndian.Uint64(pkt[8:16]) }

// paddedLen returns the plaintext length after padding n bytes to a multiple
// of multiple and adding extra bytes, without ever exceeding limit (the
// current MTU) unless n itself is larger.
func paddedLen(n, multiple, extra, limit int) int {
	p := n
	if multiple > 1 {
		p = (n + multiple - 1) / multiple * multiple
	}
	p += extra
	if p > limit {
		p = limit
	}
	if p < n {
		p = n
	}
	return p
}

// ipPacketLength returns the length of the IP packet at the start of p as
// declared by its header, validating it against len(p).
func ipPacketLength(p []byte) (int, bool) {
	if len(p) == 0 {
		return 0, false
	}
	switch p[0] >> 4 {
	case 4:
		if len(p) < 20 {
			return 0, false
		}
		ihl := int(p[0]&0x0f) * 4
		l := int(binary.BigEndian.Uint16(p[2:4]))
		if ihl < 20 || l < ihl || l > len(p) {
			return 0, false
		}
		return l, true
	case 6:
		if len(p) < 40 {
			return 0, false
		}
		l := 40 + int(binary.BigEndian.Uint16(p[4:6]))
		if l > len(p) {
			return 0, false
		}
		return l, true
	}
	return 0, false
}

// ipSource and ipDestination extract addresses from a validated IP packet.
func ipSource(p []byte) netip.Addr {
	if p[0]>>4 == 4 {
		return netip.AddrFrom4([4]byte(p[12:16]))
	}
	return netip.AddrFrom16([16]byte(p[8:24]))
}

func ipDestination(p []byte) (netip.Addr, bool) {
	switch {
	case len(p) >= 20 && p[0]>>4 == 4:
		return netip.AddrFrom4([4]byte(p[16:20])), true
	case len(p) >= 40 && p[0]>>4 == 6:
		return netip.AddrFrom16([16]byte(p[24:40])), true
	}
	return netip.Addr{}, false
}
