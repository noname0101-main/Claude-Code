package core

import (
	"math/rand/v2"
	"net/netip"
	"sync"
	"time"
)

// Token bucket per source address for handshake initiations. IPv6 sources
// are aggregated per /64 so an attacker cannot trivially rotate addresses.

const (
	rlPacketsPerSecond = 20
	rlBurst            = 5
	rlCost             = int64(time.Second) / rlPacketsPerSecond
	rlMaxTokens        = rlCost * rlBurst
	rlMaxEntries       = 1 << 16
	rlGCInterval       = time.Second
)

type rlEntry struct {
	last   int64
	tokens int64
}

type rateLimiter struct {
	mu     sync.Mutex
	table  map[netip.Addr]*rlEntry
	lastGC int64
}

func newRateLimiter() *rateLimiter {
	return &rateLimiter{table: make(map[netip.Addr]*rlEntry)}
}

func rlKey(a netip.Addr) netip.Addr {
	a = a.Unmap()
	if a.Is6() {
		p, _ := a.Prefix(64)
		return p.Addr()
	}
	return a
}

// allow reports whether one more handshake from a may be processed. now is
// a monotonic nanosecond timestamp.
func (r *rateLimiter) allow(a netip.Addr, now int64) bool {
	key := rlKey(a)
	r.mu.Lock()
	defer r.mu.Unlock()
	if now-r.lastGC > int64(rlGCInterval) {
		r.gcLocked(now)
	}
	e := r.table[key]
	if e == nil {
		if len(r.table) >= rlMaxEntries {
			return false
		}
		r.table[key] = &rlEntry{last: now, tokens: rlMaxTokens - rlCost}
		return true
	}
	e.tokens += now - e.last
	e.last = now
	if e.tokens > rlMaxTokens {
		e.tokens = rlMaxTokens
	}
	if e.tokens >= rlCost {
		e.tokens -= rlCost
		return true
	}
	return false
}

func (r *rateLimiter) gcLocked(now int64) {
	r.lastGC = now
	for k, e := range r.table {
		if now-e.last > int64(time.Second) {
			delete(r.table, k)
		}
	}
}

// randIntn returns a non-cryptographic random int in [0,n). Used only for
// padding lengths and timer jitter, never for keys or nonces.
func randIntn(n int) int {
	if n <= 1 {
		return 0
	}
	return rand.IntN(n)
}
