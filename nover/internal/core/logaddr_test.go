package core

import (
	"net/netip"
	"testing"
)

func TestLogAddrHidesEndpoints(t *testing.T) {
	ep := netip.MustParseAddrPort("198.51.100.7:4444")
	if got := (&Device{cfg: Config{HideEndpoints: true}}).logAddr(ep); got != "hidden" {
		t.Fatalf("hidden endpoint logged as %q", got)
	}
	if got := (&Device{}).logAddr(ep); got != "198.51.100.7:4444" {
		t.Fatalf("endpoint logged as %q", got)
	}
}
