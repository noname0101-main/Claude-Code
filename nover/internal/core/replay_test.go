package core

import (
	"math/rand/v2"
	"testing"
)

func TestReplayWindowBasics(t *testing.T) {
	var w replayWindow
	for i := uint64(0); i < 10000; i++ {
		if !w.check(i) {
			t.Fatalf("in-order counter %d rejected", i)
		}
		if w.check(i) {
			t.Fatalf("duplicate counter %d accepted", i)
		}
	}
}

func TestReplayWindowReorderAndBounds(t *testing.T) {
	var w replayWindow
	if !w.check(ReplayWindowSize + 5000) {
		t.Fatal("jump ahead rejected")
	}
	top := uint64(ReplayWindowSize + 5000)
	// Everything within the window is accepted exactly once, in any order.
	order := rand.Perm(ReplayWindowSize)
	for _, o := range order {
		c := top - 1 - uint64(o)
		if c == top {
			continue
		}
		if !w.check(c) {
			t.Fatalf("in-window counter %d rejected", c)
		}
	}
	for _, o := range order[:100] {
		if w.check(top - 1 - uint64(o)) {
			t.Fatal("duplicate in window accepted")
		}
	}
	// Just outside the window is too old.
	if w.check(top - ReplayWindowSize - 1) {
		t.Fatal("counter outside the window accepted")
	}
	if w.check(0) {
		t.Fatal("ancient counter accepted")
	}
}

func TestReplayWindowAtLeast2048(t *testing.T) {
	if ReplayWindowSize < 2048 {
		t.Fatalf("window %d < 2048", ReplayWindowSize)
	}
	var w replayWindow
	w.check(5000)
	if !w.check(5000 - 2048) {
		t.Fatal("packet 2048 behind rejected")
	}
}

func TestReplayWindowLargeJumpClearsRing(t *testing.T) {
	var w replayWindow
	for i := uint64(0); i < 200; i++ {
		w.check(i)
	}
	// A huge jump must not leave stale bits that would reject new counters.
	base := uint64(1) << 40
	for i := uint64(0); i < 300; i++ {
		if !w.check(base + i) {
			t.Fatalf("counter %d rejected after jump", base+i)
		}
	}
	if !w.check(base - 1) {
		t.Fatal("in-window counter before jump target rejected")
	}
}

func TestReplayWindowRejectAfterMessages(t *testing.T) {
	var w replayWindow
	if w.check(RejectAfterMessages) || w.check(^uint64(0)) {
		t.Fatal("counter at or above RejectAfterMessages accepted")
	}
	if !w.check(RejectAfterMessages - 1) {
		t.Fatal("last valid counter rejected")
	}
}

// Model check against a simple set-based implementation.
func TestReplayWindowModel(t *testing.T) {
	var w replayWindow
	seen := map[uint64]bool{}
	var hi uint64
	r := rand.New(rand.NewPCG(1, 2))
	for range 200000 {
		var c uint64
		switch r.IntN(4) {
		case 0:
			c = hi + uint64(r.IntN(100))
		case 1:
			c = hi - min(hi, uint64(r.IntN(ReplayWindowSize+200)))
		case 2:
			c = hi + uint64(r.IntN(20000))
		default:
			c = hi - min(hi, uint64(r.IntN(64)))
		}
		want := !seen[c] && (c > hi || hi-c <= ReplayWindowSize)
		if len(seen) == 0 {
			want = true
		}
		got := w.check(c)
		if got != want {
			t.Fatalf("counter %d (hi %d): got %v want %v", c, hi, got, want)
		}
		if got {
			seen[c] = true
			if c > hi {
				hi = c
			}
		}
	}
}
