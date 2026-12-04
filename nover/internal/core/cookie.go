package core

import (
	"crypto/rand"
	"net/netip"
	"sync"
	"time"
)

// DoS protection, in the order applied to an incoming handshake initiation:
//
//  1. header unmask + reserved-bytes check (no crypto beyond one ChaCha20 block)
//  2. mac1: keyed BLAKE2s over the message with a key derived from the
//     receiver's public key. Proves the sender knows who it is talking to.
//  3. under load only: mac2, a MAC keyed by a cookie bound to the sender's
//     IP:port. Without a valid one we answer with an encrypted cookie reply
//     (no DH, never larger than the request) and drop the initiation.
//  4. under load only: per-source token bucket (sources are verified by 3).
//  5. bounded handshake queue; only then X25519.

const (
	cookieSecretLifetime = 120 * time.Second
	cookieLifetime       = cookieSecretLifetime - 2*time.Second
)

// cookieChecker is the responder side.
type cookieChecker struct {
	mac1Key [hashSize]byte // HASH(labelMAC1 || own public key)
	encKey  [KeySize]byte  // HASH(labelCookie || own public key)

	mu        sync.Mutex
	secret    [KeySize]byte
	secretSet time.Time
}

func newCookieChecker(own PublicKey) *cookieChecker {
	return &cookieChecker{
		mac1Key: hashConcat(labelMAC1, own[:]),
		encKey:  hashConcat(labelCookie, own[:]),
	}
}

func (c *cookieChecker) wipe() {
	c.mu.Lock()
	clear(c.secret[:])
	c.mu.Unlock()
}

// checkMAC1 verifies the trailing mac1 of msg. trailer is the number of MAC
// bytes at the end of the message (32 for init: mac2|mac1, 16 for response).
func checkMAC1(key *[hashSize]byte, msg []byte, trailer int) bool {
	if len(msg) < trailer+headerSize {
		return false
	}
	var m [macSize]byte
	mac(&m, key[:], msg[:len(msg)-trailer])
	return macEqual(m[:], msg[len(msg)-macSize:])
}

func addrBytes(src netip.AddrPort, buf *[18]byte) []byte {
	a := src.Addr().Unmap()
	var n int
	if a.Is4() {
		b := a.As4()
		n = copy(buf[:], b[:])
	} else {
		b := a.As16()
		n = copy(buf[:], b[:])
	}
	buf[n] = byte(src.Port() >> 8)
	buf[n+1] = byte(src.Port())
	return buf[:n+2]
}

// cookieFor returns the current cookie for src, rotating the secret when it
// has expired.
func (c *cookieChecker) cookieFor(src netip.AddrPort, now time.Time, rotate bool) ([macSize]byte, bool) {
	var cookie [macSize]byte
	var ab [18]byte
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.secretSet.IsZero() || now.Sub(c.secretSet) > cookieSecretLifetime {
		if !rotate {
			return cookie, false
		}
		if _, err := rand.Read(c.secret[:]); err != nil {
			return cookie, false
		}
		c.secretSet = now
	}
	mac(&cookie, c.secret[:], addrBytes(src, &ab))
	return cookie, true
}

// checkMAC2 verifies the mac2 of an initiation (layout M | mac2 | mac1).
func (c *cookieChecker) checkMAC2(msg []byte, src netip.AddrPort, now time.Time) bool {
	cookie, ok := c.cookieFor(src, now, false)
	if !ok {
		return false
	}
	m := msg[:len(msg)-2*macSize]
	mac1 := msg[len(msg)-macSize:]
	var want [macSize]byte
	mac(&want, cookie[:], m, mac1)
	return macEqual(want[:], msg[len(msg)-2*macSize:len(msg)-macSize])
}

// createReply builds a masked cookie reply for the initiation init (whose
// header must already be unmasked) into out and returns its length.
func (c *cookieChecker) createReply(out []byte, init []byte, src netip.AddrPort, mk *masker, now time.Time) int {
	cookie, ok := c.cookieFor(src, now, true)
	if !ok {
		return 0
	}
	maxPad := len(init) - cookieMinSize
	if maxPad > maxHandshakePad {
		maxPad = maxHandshakePad
	}
	pad := randIntn(maxPad + 1)
	total := cookieMinSize + pad
	if len(out) < total {
		return 0
	}
	putHeader(out, msgCookie, headerIndex(init))
	nonce := out[headerSize : headerSize+cookieNonce]
	if _, err := rand.Read(nonce); err != nil {
		return 0
	}
	pt := out[headerSize+cookieNonce : headerSize+cookieNonce+macSize+pad]
	copy(pt, cookie[:])
	clear(pt[macSize:])
	a := newXChaPoly(&c.encKey)
	a.Seal(pt[:0], nonce, pt, init[len(init)-macSize:])
	a.wipe()
	mk.mask(out[:total])
	return total
}

// cookieGenerator is the initiator side for one remote peer.
type cookieGenerator struct {
	mac1Key [hashSize]byte // HASH(labelMAC1 || remote public key)
	decKey  [KeySize]byte  // HASH(labelCookie || remote public key)

	mu          sync.Mutex
	cookie      [macSize]byte
	cookieSet   time.Time
	lastMAC1    [macSize]byte
	hasLastMAC1 bool
}

func newCookieGenerator(remote PublicKey) *cookieGenerator {
	return &cookieGenerator{
		mac1Key: hashConcat(labelMAC1, remote[:]),
		decKey:  hashConcat(labelCookie, remote[:]),
	}
}

// addMACs fills the trailing mac2|mac1 of an initiation. Without a valid
// cookie, mac2 is random so that no constant bytes appear on the wire.
func (g *cookieGenerator) addMACs(msg []byte, now time.Time) {
	m := msg[:len(msg)-2*macSize]
	mac2 := msg[len(msg)-2*macSize : len(msg)-macSize]
	mac1 := msg[len(msg)-macSize:]
	var out [macSize]byte
	mac(&out, g.mac1Key[:], m)
	copy(mac1, out[:])

	g.mu.Lock()
	defer g.mu.Unlock()
	g.lastMAC1 = out
	g.hasLastMAC1 = true
	if !g.cookieSet.IsZero() && now.Sub(g.cookieSet) < cookieLifetime {
		mac(&out, g.cookie[:], m, mac1)
		copy(mac2, out[:])
		return
	}
	_, _ = rand.Read(mac2)
}

// consumeReply decrypts a cookie reply (header already unmasked).
func (g *cookieGenerator) consumeReply(pkt []byte, now time.Time) bool {
	g.mu.Lock()
	defer g.mu.Unlock()
	if !g.hasLastMAC1 || len(pkt) < cookieMinSize {
		return false
	}
	nonce := pkt[headerSize : headerSize+cookieNonce]
	ct := pkt[headerSize+cookieNonce:]
	var buf [macSize + maxHandshakePad]byte
	if len(ct)-tagSize > len(buf) {
		return false
	}
	a := newXChaPoly(&g.decKey)
	pt, err := a.Open(buf[:0], nonce, ct, g.lastMAC1[:])
	a.wipe()
	if err != nil || len(pt) < macSize {
		return false
	}
	copy(g.cookie[:], pt[:macSize])
	g.cookieSet = now
	clear(buf[:])
	return true
}

func (g *cookieGenerator) wipe() {
	g.mu.Lock()
	clear(g.cookie[:])
	g.cookieSet = time.Time{}
	g.mu.Unlock()
}
