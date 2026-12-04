// Package tunnel adapts golang.zx2c4.com/wireguard/tun (Linux tun with
// GSO/GRO offloads, macOS utun, Windows Wintun) to core.TUN.
package tunnel

import (
	"github.com/noname0101-main/Claude-Code/vortex/internal/core"
	"golang.zx2c4.com/wireguard/tun"
)

// Device is a TUN device usable by core.Device.
type Device struct {
	tun.Device
	name string
}

var _ core.TUN = (*Device)(nil)

// Create creates a TUN device. On macOS the name must be "utun" (or
// "utunN"); on Windows it is the Wintun adapter name.
func Create(name string, mtu int) (*Device, error) {
	d, err := tun.CreateTUN(name, mtu)
	if err != nil {
		return nil, err
	}
	return wrap(d)
}

func wrap(d tun.Device) (*Device, error) {
	name, err := d.Name()
	if err != nil {
		d.Close()
		return nil, err
	}
	if ev := d.Events(); ev != nil {
		go func() {
			for range ev { // drain link events so the library never blocks
			}
		}()
	}
	return &Device{Device: d, name: name}, nil
}

// Name returns the OS interface name.
func (d *Device) Name() string { return d.name }

// Offloads reports whether the device does segmentation offload, in which
// case the engine should use 64 KiB receive buffers for GRO.
func (d *Device) Offloads() bool { return d.BatchSize() > 1 }
