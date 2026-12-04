//go:build !windows

package control

import (
	"fmt"
	"net"
	"os"
	"syscall"
)

// secureDir creates dir (0700) if needed and refuses directories that other
// users can write to.
func secureDir(dir string) error {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return err
	}
	fi, err := os.Stat(dir)
	if err != nil {
		return err
	}
	if fi.Mode().Perm()&0o022 != 0 && fi.Mode()&os.ModeSticky == 0 {
		return fmt.Errorf("control directory %s is writable by others", dir)
	}
	return nil
}

// listenRestricted creates the socket with mode 0600 (umask during bind, so
// there is no window in which it is accessible).
func listenRestricted(path string) (net.Listener, error) {
	old := syscall.Umask(0o177)
	ln, err := net.Listen("unix", path)
	syscall.Umask(old)
	if err != nil {
		return nil, err
	}
	if err := os.Chmod(path, 0o600); err != nil {
		ln.Close()
		return nil, err
	}
	return ln, nil
}
