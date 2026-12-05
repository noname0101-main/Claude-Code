// Package ratelimit provides in-memory token buckets keyed by string.
package ratelimit

import (
	"sync"
	"time"
)

// Limiter is a set of token buckets keyed by string (IP, e-mail, user).
// State is in memory only; with several API instances each one limits
// independently.
type Limiter struct {
	mu        sync.Mutex
	rate      float64 // tokens per second
	burst     float64
	buckets   map[string]*bucket
	lastSweep time.Time
}

type bucket struct {
	tokens float64
	last   time.Time
}

// New allows count events per period per key, with bursts up to burst.
func New(per time.Duration, count int, burst int) *Limiter {
	return &Limiter{rate: float64(count) / per.Seconds(), burst: float64(burst), buckets: map[string]*bucket{}}
}

// Allow takes a token for key, or reports how long until one is available.
func (l *Limiter) Allow(key string) (bool, time.Duration) {
	now := time.Now()
	l.mu.Lock()
	defer l.mu.Unlock()
	if now.Sub(l.lastSweep) > time.Minute {
		full := time.Duration(l.burst / l.rate * float64(time.Second))
		for k, b := range l.buckets {
			if now.Sub(b.last) > full {
				delete(l.buckets, k)
			}
		}
		l.lastSweep = now
	}
	b := l.buckets[key]
	if b == nil {
		b = &bucket{tokens: l.burst, last: now}
		l.buckets[key] = b
	}
	b.tokens = min(l.burst, b.tokens+now.Sub(b.last).Seconds()*l.rate)
	b.last = now
	if b.tokens >= 1 {
		b.tokens--
		return true, 0
	}
	return false, time.Duration((1 - b.tokens) / l.rate * float64(time.Second))
}
