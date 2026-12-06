//go:build !windows

package main

import (
	"errors"
	"os"
	"runtime"
)

const defaultServerSocket = "/run/nover/server.sock"

var defaultInterface = func() string {
	if runtime.GOOS == "darwin" {
		return "utun" // macOS picks the next free utunN
	}
	return "vx0"
}()

func defaultClientConfig() string { return "/etc/nover/client.toml" }

func defaultClientSocket() string {
	if runtime.GOOS == "darwin" {
		return "/var/run/nover/client.sock"
	}
	return "/run/nover/client.sock"
}

func requireAdmin() error {
	if os.Geteuid() != 0 {
		return errors.New("this command needs root (run it with sudo)")
	}
	return nil
}
