//go:build !windows

package core

import "time"

var clockBase = time.Now()

// preciseNanos returns a monotonic timestamp in nanoseconds for measuring
// short intervals.
func preciseNanos() int64 { return int64(time.Since(clockBase)) }
