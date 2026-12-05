package tunnel

import (
	"encoding/binary"
	"errors"
	"fmt"
	"os"
	"strconv"
	"strings"
	"sync/atomic"

	"golang.org/x/sys/unix"
)

const (
	sysprotoControl = 2 // SYSPROTO_CONTROL
	utunOptIfname   = 2 // UTUN_OPT_IFNAME
	utunControl     = "com.apple.net.utun_control"
	afHeaderLen     = 4 // utun packets start with the address family
)

// Device is a macOS utun device.
type Device struct {
	f      *os.File
	name   string
	closed atomic.Bool
}

// Create creates a utun interface. name must be "utun" (the kernel picks
// the unit) or "utunN".
func Create(name string, mtu int) (*Device, error) {
	unit := uint32(0)
	if name != "utun" {
		n, err := strconv.ParseUint(strings.TrimPrefix(name, "utun"), 10, 31)
		if !strings.HasPrefix(name, "utun") || err != nil {
			return nil, fmt.Errorf("tun name %q: must be utun or utunN", name)
		}
		unit = uint32(n) + 1
	}
	fd, err := unix.Socket(unix.AF_SYSTEM, unix.SOCK_DGRAM, sysprotoControl)
	if err != nil {
		return nil, fmt.Errorf("utun socket: %w", err)
	}
	unix.CloseOnExec(fd)
	info := &unix.CtlInfo{}
	copy(info.Name[:], utunControl)
	if err := unix.IoctlCtlInfo(fd, info); err != nil {
		unix.Close(fd)
		return nil, fmt.Errorf("utun control info: %w", err)
	}
	if err := unix.Connect(fd, &unix.SockaddrCtl{ID: info.Id, Unit: unit}); err != nil {
		unix.Close(fd)
		return nil, fmt.Errorf("create %s: %w", name, err)
	}
	ifname, err := unix.GetsockoptString(fd, sysprotoControl, utunOptIfname)
	if err != nil {
		unix.Close(fd)
		return nil, fmt.Errorf("utun name: %w", err)
	}
	if err := unix.SetNonblock(fd, true); err != nil {
		unix.Close(fd)
		return nil, err
	}
	d := &Device{f: os.NewFile(uintptr(fd), ifname), name: ifname}
	if mtu > 0 {
		if err := setMTU(ifname, mtu); err != nil {
			d.Close()
			return nil, err
		}
	}
	return d, nil
}

func setMTU(name string, mtu int) error {
	s, err := unix.Socket(unix.AF_INET, unix.SOCK_DGRAM, 0)
	if err != nil {
		return err
	}
	defer unix.Close(s)
	var ifr unix.IfreqMTU
	if len(name) >= len(ifr.Name) {
		return fmt.Errorf("interface name %q too long", name)
	}
	copy(ifr.Name[:], name)
	ifr.MTU = int32(mtu)
	if err := unix.IoctlSetIfreqMTU(s, &ifr); err != nil {
		return fmt.Errorf("set mtu %d on %s: %w", mtu, name, err)
	}
	return nil
}

// Name returns the OS interface name.
func (d *Device) Name() string { return d.name }

// BatchSize is the maximum number of packets one Read returns.
func (d *Device) BatchSize() int { return 1 }

// Read reads one packet into bufs[0][offset:]. offset must be at least 4.
func (d *Device) Read(bufs [][]byte, sizes []int, offset int) (int, error) {
	if offset < afHeaderLen {
		return 0, errors.New("tunnel: read offset too small")
	}
	n, err := d.f.Read(bufs[0][offset-afHeaderLen:])
	if err != nil {
		if d.closed.Load() || errors.Is(err, os.ErrClosed) {
			return 0, ErrClosed
		}
		return 0, err
	}
	if n <= afHeaderLen {
		return 0, nil
	}
	sizes[0] = n - afHeaderLen
	return 1, nil
}

// Write writes each bufs[i][offset:] as one packet. offset must be at
// least 4: the address family header goes into the headroom.
func (d *Device) Write(bufs [][]byte, offset int) (int, error) {
	if offset < afHeaderLen {
		return 0, errors.New("tunnel: write offset too small")
	}
	var first error
	written := 0
	for _, b := range bufs {
		if len(b) <= offset {
			continue
		}
		af := uint32(unix.AF_INET)
		if b[offset]>>4 == 6 {
			af = unix.AF_INET6
		}
		binary.BigEndian.PutUint32(b[offset-afHeaderLen:], af)
		if _, err := d.f.Write(b[offset-afHeaderLen:]); err != nil {
			if d.closed.Load() || errors.Is(err, os.ErrClosed) {
				return written, ErrClosed
			}
			if first == nil {
				first = err
			}
			continue
		}
		written++
	}
	return written, first
}

// Close closes the device.
func (d *Device) Close() error {
	if !d.closed.CompareAndSwap(false, true) {
		return nil
	}
	return d.f.Close()
}
