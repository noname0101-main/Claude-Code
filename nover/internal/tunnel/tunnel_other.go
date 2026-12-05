//go:build !linux && !darwin && !windows

package tunnel

import (
	"errors"
	"runtime"
)

// Device is unavailable on this platform.
type Device struct{}

// Create always fails on this platform.
func Create(name string, mtu int) (*Device, error) {
	return nil, errors.New("tunnel: TUN devices are not supported on " + runtime.GOOS)
}

func (d *Device) Name() string                                             { return "" }
func (d *Device) BatchSize() int                                           { return 1 }
func (d *Device) Read(bufs [][]byte, sizes []int, offset int) (int, error) { return 0, ErrClosed }
func (d *Device) Write(bufs [][]byte, offset int) (int, error)             { return 0, ErrClosed }
func (d *Device) Close() error                                             { return nil }
