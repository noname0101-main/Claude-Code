package tunnel

import (
	"os"

	"golang.org/x/sys/unix"
	"golang.zx2c4.com/wireguard/tun"
)

// FromFD wraps an already-configured TUN file descriptor (inherited from a
// privileged parent). It needs no privileges: MTU and addresses are not
// touched.
func FromFD(fd int) (*Device, error) {
	d, _, err := tun.CreateUnmonitoredTUNFromFD(fd)
	if err != nil {
		return nil, err
	}
	return wrap(d)
}

// File returns the TUN file so it can be passed to a child process.
func (d *Device) File() *os.File { return d.Device.File() }

// DupFD duplicates the TUN file descriptor (for handing to a child).
func (d *Device) DupFD() (int, error) {
	sc, err := d.Device.File().SyscallConn()
	if err != nil {
		return -1, err
	}
	var nfd int
	var derr error
	if err := sc.Control(func(fd uintptr) { nfd, derr = unix.Dup(int(fd)) }); err != nil {
		return -1, err
	}
	return nfd, derr
}
