//go:build !windows

package daemon

import (
	"errors"

	"github.com/noname0101-main/Claude-Code/nover/internal/core"
	"github.com/noname0101-main/Claude-Code/nover/internal/tunnel"
)

// Split tunnelling is only implemented on Windows (Android has its own).
const splitSupported = false

func validSplitApps(in []string) ([]string, *Error) {
	if len(in) > 0 {
		return nil, errf("unsupported", "Split tunnelling is only available on Windows.")
	}
	return nil, nil
}

func openSplit(SessionConfig, *tunnel.Device) (core.TUN, string, error) {
	return nil, "", errors.New("split tunnelling is only available on Windows")
}

func splitProtected() []string { return nil }
