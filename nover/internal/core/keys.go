// Package core implements the NOVER protocol and packet engine.
//
// The package is deliberately free of OS-specific code: the TUN device, the
// UDP sockets and the logger are injected through the TUN, Bind and slog
// interfaces so the engine can be wrapped for mobile platforms later.
package core

import (
	"crypto/rand"
	"crypto/subtle"
	"encoding/base64"
	"errors"
	"fmt"
	"strings"

	"golang.org/x/crypto/curve25519"
)

// KeySize is the size of X25519 private and public keys.
const KeySize = 32

// PrivateKey is an X25519 private key.
type PrivateKey [KeySize]byte

// PublicKey is an X25519 public key.
type PublicKey [KeySize]byte

// GeneratePrivateKey returns a new random, clamped X25519 private key.
func GeneratePrivateKey() (PrivateKey, error) {
	var k PrivateKey
	if _, err := rand.Read(k[:]); err != nil {
		return k, fmt.Errorf("generate key: %w", err)
	}
	k.clamp()
	return k, nil
}

func (k *PrivateKey) clamp() {
	k[0] &= 248
	k[31] = (k[31] & 127) | 64
}

// PublicKey derives the public key belonging to k.
func (k *PrivateKey) PublicKey() PublicKey {
	var pub PublicKey
	out, err := curve25519.X25519(k[:], curve25519.Basepoint)
	if err != nil {
		// Only possible for a degenerate scalar, which clamping prevents.
		panic("nover: invalid private key")
	}
	copy(pub[:], out)
	return pub
}

// IsZero reports whether the key is all zeros (i.e. unset).
func (k *PrivateKey) IsZero() bool {
	var zero PrivateKey
	return subtle.ConstantTimeCompare(k[:], zero[:]) == 1
}

// Zero wipes the key from memory.
func (k *PrivateKey) Zero() { clear(k[:]) }

// String returns the base64 encoding of the key. Use only for writing key
// files; never log a private key.
func (k *PrivateKey) String() string { return base64.StdEncoding.EncodeToString(k[:]) }

// String returns the standard base64 encoding of the public key.
func (k PublicKey) String() string { return base64.StdEncoding.EncodeToString(k[:]) }

// Short returns a short, log-friendly identifier of the public key.
func (k PublicKey) Short() string { return k.String()[:8] }

// Equal compares two public keys in constant time.
func (k PublicKey) Equal(o PublicKey) bool { return subtle.ConstantTimeCompare(k[:], o[:]) == 1 }

// IsZero reports whether the key is all zeros.
func (k PublicKey) IsZero() bool {
	var zero PublicKey
	return subtle.ConstantTimeCompare(k[:], zero[:]) == 1
}

// Usable reports whether the key is a point a handshake can use: not zero
// and not of small order (X25519 with any scalar would yield all zeros).
func (k PublicKey) Usable() bool {
	if k.IsZero() {
		return false
	}
	var scalar [KeySize]byte
	if _, err := rand.Read(scalar[:]); err != nil {
		return false
	}
	_, err := curve25519.X25519(scalar[:], k[:])
	clear(scalar[:])
	return err == nil
}

func decodeKey(s string) ([KeySize]byte, error) {
	var out [KeySize]byte
	s = strings.TrimSpace(s)
	if base64.StdEncoding.DecodedLen(len(s)) < KeySize || len(s) != base64.StdEncoding.EncodedLen(KeySize) {
		return out, errors.New("key must be 32 bytes, base64 encoded")
	}
	var buf [KeySize + 2]byte
	n, err := base64.StdEncoding.Decode(buf[:], []byte(s))
	if err != nil || n != KeySize {
		clear(buf[:])
		return out, errors.New("key must be 32 bytes, base64 encoded")
	}
	copy(out[:], buf[:KeySize])
	clear(buf[:])
	return out, nil
}

// ParsePrivateKey decodes a base64 private key.
func ParsePrivateKey(s string) (PrivateKey, error) {
	k, err := decodeKey(s)
	if err != nil {
		return PrivateKey{}, fmt.Errorf("private key: %w", err)
	}
	pk := PrivateKey(k)
	clear(k[:])
	if pk.IsZero() {
		return PrivateKey{}, errors.New("private key: all zeros")
	}
	pk.clamp()
	return pk, nil
}

// ParsePublicKey decodes a base64 public key.
func ParsePublicKey(s string) (PublicKey, error) {
	k, err := decodeKey(s)
	if err != nil {
		return PublicKey{}, fmt.Errorf("public key: %w", err)
	}
	pk := PublicKey(k)
	if pk.IsZero() {
		return PublicKey{}, errors.New("public key: all zeros")
	}
	return pk, nil
}
