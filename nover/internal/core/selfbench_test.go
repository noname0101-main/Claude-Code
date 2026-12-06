package core

import (
	"testing"
	"time"
)

func TestHandshakeRate(t *testing.T) {
	r, err := HandshakeRate(50 * time.Millisecond)
	if err != nil {
		t.Fatal(err)
	}
	if r <= 0 {
		t.Fatalf("rate %.1f", r)
	}
}

// TestPeerMemory checks that both measurements run, that devices are
// released afterwards, and that a connected device costs more than a
// registered one (it has queues and goroutines).
func TestPeerMemory(t *testing.T) {
	idle, err := PeerMemory(500, false)
	if err != nil {
		t.Fatal(err)
	}
	active, err := PeerMemory(200, true)
	if err != nil {
		t.Fatal(err)
	}
	if idle <= 0 || active <= idle {
		t.Fatalf("registered %.0f B, connected %.0f B per device", idle, active)
	}
	if _, err := PeerMemory(0, false); err == nil {
		t.Fatal("0 peers accepted")
	}
}
