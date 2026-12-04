package core

import (
	"bytes"
	"crypto/rand"
	"testing"
	"time"

	"github.com/flynn/noise"
)

var flynnSuite = noise.NewCipherSuite(noise.DH25519, noise.CipherChaChaPoly, noise.HashBLAKE2s)

func flynnKeypair(t *testing.T, priv PrivateKey) noise.DHKey {
	t.Helper()
	pub := priv.PublicKey()
	return noise.DHKey{Private: append([]byte(nil), priv[:]...), Public: append([]byte(nil), pub[:]...)}
}

func mustKey(t *testing.T) PrivateKey {
	t.Helper()
	k, err := GeneratePrivateKey()
	if err != nil {
		t.Fatal(err)
	}
	return k
}

func precomputeSS(t *testing.T, priv PrivateKey, pub PublicKey) [KeySize]byte {
	t.Helper()
	var ss [KeySize]byte
	if err := dh(&ss, (*[KeySize]byte)(&priv), pub[:]); err != nil {
		t.Fatal(err)
	}
	return ss
}

// Our initiator against flynn/noise as responder.
func TestNoiseInteropInitiator(t *testing.T) {
	iPriv, rPriv := mustKey(t), mustKey(t)
	iPub, rPub := iPriv.PublicKey(), rPriv.PublicKey()

	var st initiatorState
	msg1 := make([]byte, noiseInitLen)
	ss := precomputeSS(t, iPriv, rPub)
	pre := preMessageHash(rPub)
	ts := timestamp(time.Now())
	if err := createInitiation(&st, msg1, iPub, rPub, &ss, &pre, &ts); err != nil {
		t.Fatal(err)
	}

	resp, err := noise.NewHandshakeState(noise.Config{
		CipherSuite: flynnSuite, Random: rand.Reader, Pattern: noise.HandshakeIK,
		Initiator: false, Prologue: []byte(noisePrologue), StaticKeypair: flynnKeypair(t, rPriv),
	})
	if err != nil {
		t.Fatal(err)
	}
	payload, _, _, err := resp.ReadMessage(nil, msg1)
	if err != nil {
		t.Fatalf("flynn could not read our initiation: %v", err)
	}
	if !bytes.Equal(payload, ts[:]) {
		t.Fatal("timestamp payload mismatch")
	}
	if !bytes.Equal(resp.PeerStatic(), iPub[:]) {
		t.Fatal("static key mismatch")
	}
	msg2, csI2R, csR2I, err := resp.WriteMessage(nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	send, recv, err := consumeResponse(&st, msg2, &iPriv)
	if err != nil {
		t.Fatalf("could not read flynn response: %v", err)
	}
	if send != csI2R.UnsafeKey() || recv != csR2I.UnsafeKey() {
		t.Fatal("transport keys differ from flynn/noise")
	}
	if st.ePriv != (PrivateKey{}) || st.ck != ([32]byte{}) {
		t.Fatal("initiator state not wiped")
	}
}

// flynn/noise as initiator against our responder.
func TestNoiseInteropResponder(t *testing.T) {
	iPriv, rPriv := mustKey(t), mustKey(t)
	iPub, rPub := iPriv.PublicKey(), rPriv.PublicKey()

	init, err := noise.NewHandshakeState(noise.Config{
		CipherSuite: flynnSuite, Random: rand.Reader, Pattern: noise.HandshakeIK,
		Initiator: true, Prologue: []byte(noisePrologue), StaticKeypair: flynnKeypair(t, iPriv),
		PeerStatic: rPub[:],
	})
	if err != nil {
		t.Fatal(err)
	}
	ts := timestamp(time.Now())
	msg1, _, _, err := init.WriteMessage(nil, ts[:])
	if err != nil {
		t.Fatal(err)
	}
	if len(msg1) != noiseInitLen {
		t.Fatalf("flynn msg1 len %d, want %d", len(msg1), noiseInitLen)
	}
	var st responderState
	pre := preMessageHash(rPub)
	rs, err := consumeInitiationStatic(&st, msg1, &rPriv, &pre)
	if err != nil {
		t.Fatal(err)
	}
	if !rs.Equal(iPub) {
		t.Fatal("wrong static key")
	}
	ss := precomputeSS(t, rPriv, iPub)
	gotTS, err := consumeInitiationFinish(&st, msg1, &ss)
	if err != nil {
		t.Fatal(err)
	}
	if gotTS != ts {
		t.Fatal("timestamp mismatch")
	}
	msg2 := make([]byte, noiseRespLen)
	send, recv, err := createResponse(&st, msg2)
	if err != nil {
		t.Fatal(err)
	}
	_, csI2R, csR2I, err := init.ReadMessage(nil, msg2)
	if err != nil {
		t.Fatalf("flynn could not read our response: %v", err)
	}
	if recv != csI2R.UnsafeKey() || send != csR2I.UnsafeKey() {
		t.Fatal("transport keys differ from flynn/noise")
	}
}

// Our implementation against itself, plus tamper detection.
func TestNoiseRoundTripAndTamper(t *testing.T) {
	iPriv, rPriv := mustKey(t), mustKey(t)
	iPub, rPub := iPriv.PublicKey(), rPriv.PublicKey()
	ssI := precomputeSS(t, iPriv, rPub)
	ssR := precomputeSS(t, rPriv, iPub)
	pre := preMessageHash(rPub)

	for bit := -1; bit < noiseInitLen*8; bit += 37 {
		var ist initiatorState
		msg1 := make([]byte, noiseInitLen)
		ts := timestamp(time.Now())
		if err := createInitiation(&ist, msg1, iPub, rPub, &ssI, &pre, &ts); err != nil {
			t.Fatal(err)
		}
		if bit >= 0 {
			msg1[bit/8] ^= 1 << (bit % 8)
		}
		var rst responderState
		_, err := consumeInitiationStatic(&rst, msg1, &rPriv, &pre)
		if err == nil {
			_, err = consumeInitiationFinish(&rst, msg1, &ssR)
		}
		if bit >= 0 {
			if err == nil {
				t.Fatalf("tampered initiation (bit %d) accepted", bit)
			}
			continue
		}
		if err != nil {
			t.Fatal(err)
		}
		msg2 := make([]byte, noiseRespLen)
		rs, rr, err := createResponse(&rst, msg2)
		if err != nil {
			t.Fatal(err)
		}
		bad := append([]byte(nil), msg2...)
		bad[40] ^= 1
		if _, _, err := consumeResponse(&ist, bad, &iPriv); err == nil {
			t.Fatal("tampered response accepted")
		}
		// The pending state must survive a forged response.
		is, ir, err := consumeResponse(&ist, msg2, &iPriv)
		if err != nil {
			t.Fatal(err)
		}
		if is != rr || ir != rs {
			t.Fatal("key mismatch")
		}
	}
}

func TestWipeableAEAD(t *testing.T) {
	var key [KeySize]byte
	rand.Read(key[:])
	a := newChaPoly(&key)
	if !a.canWipe() {
		t.Fatal("x/crypto chacha20poly1305 layout changed: key cannot be wiped")
	}
	x := newXChaPoly(&key)
	if !x.canWipe() {
		t.Fatal("x/crypto xchacha20poly1305 layout changed: key cannot be wiped")
	}
	a.wipe()
	var zero [KeySize]byte
	z := newChaPoly(&zero)
	var nonce [12]byte
	got := a.Seal(nil, nonce[:], []byte("hello"), nil)
	want := z.Seal(nil, nonce[:], []byte("hello"), nil)
	if !bytes.Equal(got, want) {
		t.Fatal("wipe did not zero the AEAD key")
	}
}
