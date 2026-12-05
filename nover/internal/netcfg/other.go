//go:build !linux && !darwin && !windows

package netcfg

import (
	"errors"
	"log/slog"
)

var errUnsupported = errors.New("netcfg: unsupported operating system")

// NewClient is not implemented on this platform.
func NewClient(ClientSetup) (Client, error) { return nil, errUnsupported }

// CleanupClient is not implemented on this platform.
func CleanupClient(int, *slog.Logger) error { return errUnsupported }
