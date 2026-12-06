//go:build windows

package core

import (
	"sync"
	"unsafe"

	"golang.org/x/sys/windows"
)

// Go's monotonic clock on Windows follows the system timer tick (0.5 to
// 15.6 ms), too coarse for latency to a nearby server. The performance
// counter has sub-microsecond resolution.
var (
	procQPC  = windows.NewLazySystemDLL("kernel32.dll").NewProc("QueryPerformanceCounter")
	procQPF  = windows.NewLazySystemDLL("kernel32.dll").NewProc("QueryPerformanceFrequency")
	qpfOnce  sync.Once
	qpfHertz int64
)

// preciseNanos returns a monotonic timestamp in nanoseconds for measuring
// short intervals.
func preciseNanos() int64 {
	qpfOnce.Do(func() { procQPF.Call(uintptr(unsafe.Pointer(&qpfHertz))) })
	var c int64
	procQPC.Call(uintptr(unsafe.Pointer(&c)))
	if qpfHertz <= 0 {
		return 0
	}
	return c/qpfHertz*1e9 + c%qpfHertz*1e9/qpfHertz
}
