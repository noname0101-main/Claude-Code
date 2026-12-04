package tunnel

import (
	"errors"
	"fmt"
	"os"
	"sync/atomic"

	"golang.org/x/sys/unix"
)

// batchSize is how many packets one offloaded read can turn into.
const batchSize = 128

// Device is a Linux TUN device (also used for Android VpnService fds).
type Device struct {
	f      *os.File
	name   string
	vnet   bool   // packets carry a virtio-net header
	rbuf   []byte // read buffer for offloaded packets (single reader)
	closed atomic.Bool
}

// Create creates (or attaches to) the TUN interface name and sets its MTU.
// TCP segmentation offload is enabled when the kernel supports it: the
// kernel then hands over large TCP segments, which are split here, so the
// guest TCP stack does much less per-packet work.
func Create(name string, mtu int) (*Device, error) {
	fd, err := unix.Open("/dev/net/tun", unix.O_RDWR|unix.O_CLOEXEC, 0)
	if err != nil {
		return nil, fmt.Errorf("open /dev/net/tun: %w", err)
	}
	ifr, err := unix.NewIfreq(name)
	if err != nil {
		unix.Close(fd)
		return nil, fmt.Errorf("tun name %q: %w", name, err)
	}
	ifr.SetUint16(unix.IFF_TUN | unix.IFF_NO_PI | unix.IFF_VNET_HDR)
	if err := unix.IoctlIfreq(fd, unix.TUNSETIFF, ifr); err != nil {
		unix.Close(fd)
		return nil, fmt.Errorf("create tun %q: %w", name, err)
	}
	// Offloads are an optimisation: without them the kernel simply sends
	// ordinary packets with complete checksums.
	if err := unix.IoctlSetInt(fd, unix.TUNSETOFFLOAD, unix.TUN_F_CSUM|unix.TUN_F_TSO4|unix.TUN_F_TSO6); err != nil {
		_ = unix.IoctlSetInt(fd, unix.TUNSETOFFLOAD, 0)
	}
	d, err := fromFD(fd)
	if err != nil {
		return nil, err
	}
	if mtu > 0 {
		if err := setMTU(d.name, mtu); err != nil {
			d.Close()
			return nil, err
		}
	}
	return d, nil
}

// FromFD wraps an already-configured TUN file descriptor (inherited from a
// privileged parent, or from Android's VpnService). It needs no privileges.
// The Device owns fd afterwards.
func FromFD(fd int) (*Device, error) { return fromFD(fd) }

func fromFD(fd int) (*Device, error) {
	ifr, err := unix.NewIfreq("")
	if err != nil {
		unix.Close(fd)
		return nil, err
	}
	if err := unix.IoctlIfreq(fd, unix.TUNGETIFF, ifr); err != nil {
		unix.Close(fd)
		return nil, fmt.Errorf("not a tun device: %w", err)
	}
	if err := unix.SetNonblock(fd, true); err != nil {
		unix.Close(fd)
		return nil, err
	}
	d := &Device{
		f:    os.NewFile(uintptr(fd), "/dev/net/tun"),
		name: ifr.Name(),
		vnet: ifr.Uint16()&unix.IFF_VNET_HDR != 0,
	}
	if d.vnet {
		d.rbuf = make([]byte, vnetHdrLen+65535)
	}
	return d, nil
}

func setMTU(name string, mtu int) error {
	s, err := unix.Socket(unix.AF_INET, unix.SOCK_DGRAM|unix.SOCK_CLOEXEC, 0)
	if err != nil {
		return err
	}
	defer unix.Close(s)
	ifr, err := unix.NewIfreq(name)
	if err != nil {
		return err
	}
	ifr.SetUint32(uint32(mtu))
	if err := unix.IoctlIfreq(s, unix.SIOCSIFMTU, ifr); err != nil {
		return fmt.Errorf("set mtu %d on %s: %w", mtu, name, err)
	}
	return nil
}

// Name returns the OS interface name.
func (d *Device) Name() string { return d.name }

// BatchSize is the maximum number of packets one Read returns.
func (d *Device) BatchSize() int {
	if d.vnet {
		return batchSize
	}
	return 1
}

// Read reads one packet, or the segments of one offloaded TCP packet, into
// bufs[i][offset:].
func (d *Device) Read(bufs [][]byte, sizes []int, offset int) (int, error) {
	if !d.vnet {
		n, err := d.f.Read(bufs[0][offset:])
		if err != nil {
			return 0, d.mapErr(err)
		}
		sizes[0] = n
		return 1, nil
	}
	n, err := d.f.Read(d.rbuf)
	if err != nil {
		return 0, d.mapErr(err)
	}
	if n < vnetHdrLen {
		return 0, nil
	}
	cnt, err := splitGSO(d.rbuf[vnetHdrLen:n], parseVnetHdr(d.rbuf), bufs, sizes, offset)
	if err != nil {
		return 0, nil // drop the malformed packet; not a device error
	}
	return cnt, nil
}

// Write writes each bufs[i][offset:] as one packet. With a virtio-net
// header, the header (all zero: complete checksum, no segmentation) is put
// into the headroom before offset, which must be at least 10 bytes.
func (d *Device) Write(bufs [][]byte, offset int) (int, error) {
	if d.vnet && offset < vnetHdrLen {
		return 0, errors.New("tunnel: write offset too small for vnet header")
	}
	var first error
	written := 0
	for _, b := range bufs {
		pkt := b[offset:]
		if d.vnet {
			pkt = b[offset-vnetHdrLen:]
			clear(pkt[:vnetHdrLen])
		}
		if _, err := d.f.Write(pkt); err != nil {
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

func (d *Device) mapErr(err error) error {
	if d.closed.Load() || errors.Is(err, os.ErrClosed) {
		return ErrClosed
	}
	return err
}

// Close closes the device; blocked reads return.
func (d *Device) Close() error {
	if !d.closed.CompareAndSwap(false, true) {
		return nil
	}
	return d.f.Close()
}

// File returns the TUN file so it can be passed to a child process.
func (d *Device) File() *os.File { return d.f }
