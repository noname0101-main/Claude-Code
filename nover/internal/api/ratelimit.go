package api

import (
	"sync"
	"time"
)

// limiter is a set of token buckets keyed by string (IP, e-mail, user).
// State is in memory only; with several API instances each one limits
// independently.
type limiter struct {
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

func newLimiter(per time.Duration, count int, burst int) *limiter {
	return &limiter{rate: float64(count) / per.Seconds(), burst: float64(burst), buckets: map[string]*bucket{}}
}

// allow takes a token for key, or reports how long until one is available.
func (l *limiter) allow(key string) (bool, time.Duration) {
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

type limiters struct {
	loginIP, loginEmail     *limiter
	registerIP              *limiter
	resetIP, resetEmail     *limiter
	confirmIP, confirmEmail *limiter
	verifyUser              *limiter
	checkIP                 *limiter
	deviceUser              *limiter
}

func newLimiters() *limiters {
	return &limiters{
		loginIP:      newLimiter(time.Minute, 20, 10),
		loginEmail:   newLimiter(15*time.Minute, 10, 5),
		registerIP:   newLimiter(time.Hour, 10, 5),
		resetIP:      newLimiter(time.Hour, 10, 5),
		resetEmail:   newLimiter(time.Hour, 3, 3),
		confirmIP:    newLimiter(time.Hour, 30, 10),
		confirmEmail: newLimiter(time.Hour, 10, 5),
		verifyUser:   newLimiter(time.Hour, 10, 5),
		checkIP:      newLimiter(time.Minute, 60, 20),
		deviceUser:   newLimiter(time.Hour, 30, 10),
	}
}
