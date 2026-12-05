//go:build linux

package mobile

import "testing"

func TestKeys(t *testing.T) {
	kp, err := GenerateKeyPair()
	if err != nil {
		t.Fatal(err)
	}
	pub, err := PublicKeyOf(kp.PrivateKey)
	if err != nil || pub != kp.PublicKey {
		t.Fatalf("public key mismatch: %v", err)
	}
	if _, err := Start(-1, `{"private_key":"x"}`, nil); err == nil {
		t.Fatal("bad config accepted")
	}
}
