package core

import (
	"encoding/binary"
	"errors"
	"time"

	"golang.org/x/crypto/blake2s"
	"golang.org/x/crypto/chacha20poly1305"
)

// Noise_IK_25519_ChaChaPoly_BLAKE2s, implemented from the Noise spec (rev 34)
// on top of x/crypto primitives:
//
//	<- s
//	...
//	-> e, es, s, ss   (payload: 12 byte timestamp)
//	<- e, ee, se      (payload: empty)
//
// The implementation is checked byte-for-byte against github.com/flynn/noise
// in noise_test.go.

const (
	// NoiseProtocolName is the full Noise protocol name.
	NoiseProtocolName = "Noise_IK_25519_ChaChaPoly_BLAKE2s"
	noisePrologue     = "vortex-v1"

	timestampSize = 12
	// noiseInitLen = e(32) + enc(s)(32+16) + enc(ts)(12+16)
	noiseInitLen = KeySize + KeySize + tagSize + timestampSize + tagSize
	// noiseRespLen = e(32) + enc(empty)(16)
	noiseRespLen = KeySize + tagSize
)

var (
	noiseInitialCK [hashSize]byte
	noiseInitialH  [hashSize]byte

	errHandshakeDecrypt = errors.New("handshake: authentication failed")
)

func init() {
	// The name is longer than HASHLEN, so h = HASH(name); ck = h.
	noiseInitialCK = blake2s.Sum256([]byte(NoiseProtocolName))
	noiseInitialH = noiseInitialCK
	mixHash(&noiseInitialH, []byte(noisePrologue))
}

// preMessageHash returns h after processing the prologue and the responder's
// static public key (the IK pre-message).
func preMessageHash(responderStatic PublicKey) [hashSize]byte {
	h := noiseInitialH
	mixHash(&h, responderStatic[:])
	return h
}

// initiatorState is the state an initiator keeps between message 1 and 2.
type initiatorState struct {
	ck, h [hashSize]byte
	ePriv PrivateKey
}

func (s *initiatorState) wipe() {
	clear(s.ck[:])
	clear(s.h[:])
	s.ePriv.Zero()
}

// responderState is the transient state a responder keeps while handling an
// initiation.
type responderState struct {
	ck, h [hashSize]byte
	re    PublicKey // remote ephemeral
	rs    PublicKey // remote static (initiator)
}

func (s *responderState) wipe() {
	clear(s.ck[:])
	clear(s.h[:])
	clear(s.re[:])
}

// sealHash encrypts plaintext with key k, nonce 0, ad = h into dst (which
// must have room for len(plaintext)+16 bytes) and mixes the ciphertext into h.
func sealHash(dst []byte, k *[KeySize]byte, h *[hashSize]byte, plaintext []byte) {
	var nonce [chacha20poly1305.NonceSize]byte
	a := newChaPoly(k)
	ct := a.Seal(dst[:0], nonce[:], plaintext, h[:])
	a.wipe()
	mixHash(h, ct)
}

// openHash decrypts ciphertext with key k, nonce 0, ad = h into dst and
// mixes the ciphertext into h on success.
func openHash(dst []byte, k *[KeySize]byte, h *[hashSize]byte, ciphertext []byte) ([]byte, error) {
	var nonce [chacha20poly1305.NonceSize]byte
	a := newChaPoly(k)
	pt, err := a.Open(dst[:0], nonce[:], ciphertext, h[:])
	a.wipe()
	if err != nil {
		return nil, errHandshakeDecrypt
	}
	mixHash(h, ciphertext)
	return pt, nil
}

// createInitiation writes Noise message 1 (noiseInitLen bytes) into out.
// ss is the precomputed DH(s_i, s_r); preHash is preMessageHash(remote).
func createInitiation(st *initiatorState, out []byte, localPub, remotePub PublicKey,
	ss *[KeySize]byte, preHash *[hashSize]byte, ts *[timestampSize]byte) error {
	if len(out) < noiseInitLen {
		return errors.New("handshake: buffer too small")
	}
	var (
		k     [KeySize]byte
		dhOut [KeySize]byte
		err   error
	)
	defer clear(k[:])
	defer clear(dhOut[:])

	st.ck = noiseInitialCK
	st.h = *preHash
	st.ePriv, err = GeneratePrivateKey()
	if err != nil {
		return err
	}
	ePub := st.ePriv.PublicKey()

	// -> e
	copy(out[0:KeySize], ePub[:])
	mixHash(&st.h, ePub[:])
	// -> es
	if err := dh(&dhOut, (*[KeySize]byte)(&st.ePriv), remotePub[:]); err != nil {
		return err
	}
	kdf2(&st.ck, &k, &st.ck, dhOut[:])
	// -> s
	sealHash(out[KeySize:KeySize+KeySize+tagSize], &k, &st.h, localPub[:])
	// -> ss
	kdf2(&st.ck, &k, &st.ck, ss[:])
	// payload
	off := KeySize + KeySize + tagSize
	sealHash(out[off:off+timestampSize+tagSize], &k, &st.h, ts[:])
	return nil
}

// consumeInitiationStatic processes "e, es, s" of message 1 and returns the
// initiator's static key. The caller looks up the peer and then calls
// consumeInitiationFinish with the precomputed DH(s_r, s_i).
func consumeInitiationStatic(st *responderState, msg []byte, localPriv *PrivateKey, preHash *[hashSize]byte) (PublicKey, error) {
	if len(msg) < noiseInitLen {
		return PublicKey{}, errors.New("handshake: short initiation")
	}
	var (
		k     [KeySize]byte
		dhOut [KeySize]byte
	)
	defer clear(k[:])
	defer clear(dhOut[:])

	st.ck = noiseInitialCK
	st.h = *preHash
	copy(st.re[:], msg[0:KeySize])
	mixHash(&st.h, st.re[:])
	if err := dh(&dhOut, (*[KeySize]byte)(localPriv), st.re[:]); err != nil {
		return PublicKey{}, err
	}
	kdf2(&st.ck, &k, &st.ck, dhOut[:])
	var sbuf [KeySize]byte
	if _, err := openHash(sbuf[:], &k, &st.h, msg[KeySize:KeySize+KeySize+tagSize]); err != nil {
		return PublicKey{}, err
	}
	st.rs = PublicKey(sbuf)
	return st.rs, nil
}

// consumeInitiationFinish processes "ss" and the payload of message 1.
func consumeInitiationFinish(st *responderState, msg []byte, ss *[KeySize]byte) ([timestampSize]byte, error) {
	var (
		k  [KeySize]byte
		ts [timestampSize]byte
	)
	defer clear(k[:])
	kdf2(&st.ck, &k, &st.ck, ss[:])
	off := KeySize + KeySize + tagSize
	if _, err := openHash(ts[:], &k, &st.h, msg[off:off+timestampSize+tagSize]); err != nil {
		return ts, err
	}
	return ts, nil
}

// createResponse writes Noise message 2 (noiseRespLen bytes) into out and
// returns the responder's transport keys. The state is wiped.
func createResponse(st *responderState, out []byte) (send, recv [KeySize]byte, err error) {
	defer st.wipe()
	if len(out) < noiseRespLen {
		return send, recv, errors.New("handshake: buffer too small")
	}
	var (
		k     [KeySize]byte
		dhOut [KeySize]byte
	)
	defer clear(k[:])
	defer clear(dhOut[:])

	ePriv, err := GeneratePrivateKey()
	if err != nil {
		return send, recv, err
	}
	defer ePriv.Zero()
	ePub := ePriv.PublicKey()
	// <- e
	copy(out[0:KeySize], ePub[:])
	mixHash(&st.h, ePub[:])
	// <- ee
	if err := dh(&dhOut, (*[KeySize]byte)(&ePriv), st.re[:]); err != nil {
		return send, recv, err
	}
	kdf1(&st.ck, &st.ck, dhOut[:])
	// <- se (responder side: DH(e_r, s_i))
	if err := dh(&dhOut, (*[KeySize]byte)(&ePriv), st.rs[:]); err != nil {
		return send, recv, err
	}
	kdf2(&st.ck, &k, &st.ck, dhOut[:])
	// payload (empty)
	sealHash(out[KeySize:KeySize+tagSize], &k, &st.h, nil)
	// Split: the initiator sends with the first key.
	kdf2(&recv, &send, &st.ck, nil)
	return send, recv, nil
}

// consumeResponse processes Noise message 2. On failure the initiator state
// is left untouched so that a forged response cannot cancel a handshake.
// On success the state is wiped and the initiator's transport keys returned.
func consumeResponse(st *initiatorState, msg []byte, localPriv *PrivateKey) (send, recv [KeySize]byte, err error) {
	if len(msg) < noiseRespLen {
		return send, recv, errors.New("handshake: short response")
	}
	var (
		ck, h [hashSize]byte
		k     [KeySize]byte
		dhOut [KeySize]byte
	)
	defer clear(ck[:])
	defer clear(h[:])
	defer clear(k[:])
	defer clear(dhOut[:])

	ck, h = st.ck, st.h
	re := msg[0:KeySize]
	mixHash(&h, re)
	// ee
	if err := dh(&dhOut, (*[KeySize]byte)(&st.ePriv), re); err != nil {
		return send, recv, err
	}
	kdf1(&ck, &ck, dhOut[:])
	// se (initiator side: DH(s_i, e_r))
	if err := dh(&dhOut, (*[KeySize]byte)(localPriv), re); err != nil {
		return send, recv, err
	}
	kdf2(&ck, &k, &ck, dhOut[:])
	var empty [0]byte
	if _, err := openHash(empty[:], &k, &h, msg[KeySize:KeySize+tagSize]); err != nil {
		return send, recv, err
	}
	kdf2(&send, &recv, &ck, nil)
	st.wipe()
	return send, recv, nil
}

// timestamp encodes t as TAI64N (12 bytes, big endian), with the nanosecond
// part truncated to ~16ms so it does not leak a fine-grained clock.
func timestamp(t time.Time) [timestampSize]byte {
	var ts [timestampSize]byte
	binary.BigEndian.PutUint64(ts[0:8], uint64(0x400000000000000a)+uint64(t.Unix()))
	binary.BigEndian.PutUint32(ts[8:12], uint32(t.Nanosecond())&^(1<<24-1))
	return ts
}
