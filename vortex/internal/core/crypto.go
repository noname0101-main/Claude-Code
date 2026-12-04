package core

import (
	"crypto/cipher"
	"crypto/subtle"
	"errors"
	"unsafe"

	"golang.org/x/crypto/blake2s"
	"golang.org/x/crypto/chacha20poly1305"
	"golang.org/x/crypto/curve25519"
)

// This file holds the small set of primitive compositions Vortex needs.
// Every primitive comes from golang.org/x/crypto; nothing here is a custom
// cipher. HMAC is written out (RFC 2104) so that all intermediate key
// material lives in buffers we own and can wipe.

const (
	blake2sBlockSize = 64
	hashSize         = blake2s.Size
	macSize          = 16
	tagSize          = chacha20poly1305.Overhead
)

var errDH = errors.New("x25519: low-order point")

// hmacBLAKE2s computes HMAC-BLAKE2s-256(key, data). key and data must each
// be at most 64 bytes, which holds for every use inside the Noise KDF.
func hmacBLAKE2s(out *[hashSize]byte, key, data []byte) {
	if len(key) > blake2sBlockSize || len(data) > 64 {
		panic("vortex: hmac input too large")
	}
	var buf [blake2sBlockSize + 64]byte
	for i := 0; i < blake2sBlockSize; i++ {
		var kb byte
		if i < len(key) {
			kb = key[i]
		}
		buf[i] = kb ^ 0x36
	}
	n := copy(buf[blake2sBlockSize:], data)
	inner := blake2s.Sum256(buf[:blake2sBlockSize+n])
	for i := 0; i < blake2sBlockSize; i++ {
		var kb byte
		if i < len(key) {
			kb = key[i]
		}
		buf[i] = kb ^ 0x5c
	}
	copy(buf[blake2sBlockSize:], inner[:])
	*out = blake2s.Sum256(buf[:blake2sBlockSize+hashSize])
	clear(buf[:])
	clear(inner[:])
}

// kdf1, kdf2 implement Noise's HKDF(chaining_key, ikm) with 1 or 2 outputs.
// out1 may alias ck.
func kdf1(out1, ck *[hashSize]byte, ikm []byte) {
	var prk [hashSize]byte
	hmacBLAKE2s(&prk, ck[:], ikm)
	hmacBLAKE2s(out1, prk[:], []byte{0x1})
	clear(prk[:])
}

func kdf2(out1, out2, ck *[hashSize]byte, ikm []byte) {
	var prk [hashSize]byte
	var t [hashSize + 1]byte
	hmacBLAKE2s(&prk, ck[:], ikm)
	hmacBLAKE2s(out1, prk[:], []byte{0x1})
	copy(t[:], out1[:])
	t[hashSize] = 0x2
	hmacBLAKE2s(out2, prk[:], t[:])
	clear(prk[:])
	clear(t[:])
}

// mixHash sets h = BLAKE2s(h || data).
func mixHash(h *[hashSize]byte, data []byte) {
	d, _ := blake2s.New256(nil)
	d.Write(h[:])
	d.Write(data)
	d.Sum(h[:0])
}

// hashConcat returns BLAKE2s(a || b) (used for labels).
func hashConcat(a, b []byte) [hashSize]byte {
	var out [hashSize]byte
	d, _ := blake2s.New256(nil)
	d.Write(a)
	d.Write(b)
	d.Sum(out[:0])
	return out
}

// mac computes keyed-BLAKE2s with a 16 byte output over the concatenation of
// parts.
func mac(out *[macSize]byte, key []byte, parts ...[]byte) {
	d, err := blake2s.New128(key)
	if err != nil {
		panic("vortex: bad mac key")
	}
	for _, p := range parts {
		d.Write(p)
	}
	d.Sum(out[:0])
}

// macEqual compares MACs in constant time.
func macEqual(a, b []byte) bool { return subtle.ConstantTimeCompare(a, b) == 1 }

// dh performs X25519 and rejects low-order results.
func dh(out *[KeySize]byte, priv *[KeySize]byte, pub []byte) error {
	r, err := curve25519.X25519(priv[:], pub)
	if err != nil {
		return errDH
	}
	copy(out[:], r)
	clear(r)
	return nil
}

// noiseNonce encodes a Noise ChaChaPoly nonce: 32 zero bits || LE64(n).
func noiseNonce(nonce *[chacha20poly1305.NonceSize]byte, n uint64) {
	nonce[0], nonce[1], nonce[2], nonce[3] = 0, 0, 0, 0
	nonce[4] = byte(n)
	nonce[5] = byte(n >> 8)
	nonce[6] = byte(n >> 16)
	nonce[7] = byte(n >> 24)
	nonce[8] = byte(n >> 32)
	nonce[9] = byte(n >> 40)
	nonce[10] = byte(n >> 48)
	nonce[11] = byte(n >> 56)
}

// wipeableAEAD wraps an AEAD from x/crypto whose concrete value is a pointer
// to a struct that begins with the 32-byte key. x/crypto offers no way to
// erase that copy, so we locate it via the interface data pointer and erase
// it on Wipe. The layout assumption is verified at construction time (the
// memory must equal the key we passed in); if it does not hold, wiping is
// skipped rather than corrupting memory, and canWipe reports false.
type wipeableAEAD struct {
	cipher.AEAD
	keyPtr *[KeySize]byte
}

type ifaceWords struct {
	typ  unsafe.Pointer
	data unsafe.Pointer
}

func newWipeableAEAD(a cipher.AEAD, key *[KeySize]byte) wipeableAEAD {
	w := wipeableAEAD{AEAD: a}
	p := (*ifaceWords)(unsafe.Pointer(&a)).data
	if p != nil {
		kp := (*[KeySize]byte)(p)
		if subtle.ConstantTimeCompare(kp[:], key[:]) == 1 {
			w.keyPtr = kp
		}
	}
	return w
}

func (w *wipeableAEAD) canWipe() bool { return w.keyPtr != nil }

func (w *wipeableAEAD) wipe() {
	if w.keyPtr != nil {
		clear(w.keyPtr[:])
		w.keyPtr = nil
	}
}

// newChaPoly builds a wipeable ChaCha20-Poly1305 instance. The caller should
// wipe key afterwards.
func newChaPoly(key *[KeySize]byte) wipeableAEAD {
	a, err := chacha20poly1305.New(key[:])
	if err != nil {
		panic("vortex: chacha20poly1305.New: " + err.Error())
	}
	return newWipeableAEAD(a, key)
}

// newXChaPoly builds a wipeable XChaCha20-Poly1305 instance.
func newXChaPoly(key *[KeySize]byte) wipeableAEAD {
	a, err := chacha20poly1305.NewX(key[:])
	if err != nil {
		panic("vortex: chacha20poly1305.NewX: " + err.Error())
	}
	return newWipeableAEAD(a, key)
}
