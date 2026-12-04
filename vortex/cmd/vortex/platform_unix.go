//go:build !windows

package main

import (
	"errors"
	"os"
	"runtime"
)

const defaultServerSocket = "/run/vortex/server.sock"

var defaultInterface = func() string {
	if runtime.GOOS == "darwin" {
		return "utun" // macOS picks the next free utunN
	}
	return "vx0"
}()

func defaultClientConfig() string { return "/etc/vortex/client.toml" }

func defaultClientSocket() string {
	if runtime.GOOS == "darwin" {
		return "/var/run/vortex/client.sock"
	}
	return "/run/vortex/client.sock"
}

func requireAdmin() error {
	if os.Geteuid() != 0 {
		return errors.New("this command needs root (run it with sudo)")
	}
	return nil
}

// restrictFile makes sure a new secret file is 0600 regardless of umask.
func restrictFile(f *os.File) error { return f.Chmod(0o600) }
