package ratelimit

import (
	"testing"
	"time"
)

func TestLimiter(t *testing.T) {
	l := New(time.Hour, 1000, 3)
	for i := 0; i < 3; i++ {
		if ok, _ := l.Allow("a"); !ok {
			t.Fatalf("request %d refused within the burst", i+1)
		}
	}
	ok, wait := l.Allow("a")
	if ok || wait <= 0 {
		t.Fatalf("burst exceeded but allowed (wait %v)", wait)
	}
	if ok, _ := l.Allow("b"); !ok {
		t.Fatal("keys are not independent")
	}
}
