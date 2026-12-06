//go:build !windows

package main

import (
	"errors"
	"fmt"
	"log/slog"
	"net"
	"os"
	"os/user"
	"path/filepath"
	"runtime"
	"strconv"
	"syscall"
	"time"
)

const defaultInterface = "nover0"

var platform = runtime.GOOS

func defaultStatePath() string { return "/var/lib/nover/state.json" }
func defaultSocket() string    { return "/run/nover/daemon.sock" }

func isService() bool   { return false }
func runService() error { return nil }
func installService() error {
	return errors.New("on Linux, install the noverd systemd unit (deploy/noverd.service)")
}
func uninstallService() error { return errors.New("on Linux, disable the noverd systemd unit") }

func stopServiceCommand() error { return errors.New("on Linux, stop the noverd systemd unit") }

func requireAdmin() error {
	if os.Geteuid() != 0 {
		return errors.New("noverd must run as root (it configures the network)")
	}
	return nil
}

// listen creates the IPC socket: mode 0660, owned by root and the "nover"
// group so members of that group can control the VPN. Without that group
// only root can.
func listen(path string, log *slog.Logger) (net.Listener, error) {
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return nil, err
	}
	if c, err := net.DialTimeout("unix", path, time.Second); err == nil {
		c.Close()
		return nil, errors.New("another noverd is already running")
	}
	_ = os.Remove(path)
	old := syscall.Umask(0o177)
	ln, err := net.Listen("unix", path)
	syscall.Umask(old)
	if err != nil {
		return nil, err
	}
	gid := -1
	if g, err := user.LookupGroup("nover"); err == nil {
		gid, _ = strconv.Atoi(g.Gid)
	}
	if gid < 0 {
		log.Warn(`group "nover" does not exist; only root can use the NOVER app (create it and add users to it)`)
		return ln, nil
	}
	if err := os.Chown(path, 0, gid); err != nil {
		ln.Close()
		return nil, fmt.Errorf("chown socket: %w", err)
	}
	if err := os.Chmod(path, 0o660); err != nil {
		ln.Close()
		return nil, err
	}
	return ln, nil
}
