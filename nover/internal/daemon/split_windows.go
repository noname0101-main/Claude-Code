//go:build windows

package daemon

import (
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"path/filepath"
	"strings"

	"golang.org/x/sys/windows"

	"github.com/noname0101-main/Claude-Code/nover/internal/core"
	"github.com/noname0101-main/Claude-Code/nover/internal/netcfg"
	"github.com/noname0101-main/Claude-Code/nover/internal/splittun"
	"github.com/noname0101-main/Claude-Code/nover/internal/tunnel"
	"github.com/noname0101-main/Claude-Code/nover/internal/wfp"
)

// Split tunnelling: programs the user chooses bypass the tunnel (see
// internal/splittun).

const splitSupported = true

// splitProtected are folders whose programs always use the tunnel: the
// Windows folder (system services, including the DNS client, so DNS stays
// in the tunnel) and NOVER's own folder.
func splitProtected() []string {
	var out []string
	if dir, err := windows.GetSystemWindowsDirectory(); err == nil && dir != "" {
		out = append(out, dir)
	} else if root := os.Getenv("SystemRoot"); root != "" {
		out = append(out, root)
	} else {
		out = append(out, `C:\Windows`)
	}
	if exe, err := os.Executable(); err == nil {
		out = append(out, filepath.Dir(exe))
	}
	return out
}

// validSplitApps checks and tidies the programs and folders the user chose.
func validSplitApps(in []string) ([]string, *Error) {
	if len(in) > splittun.MaxRules {
		return nil, errf("bad_request", "At most %d programs and folders.", splittun.MaxRules)
	}
	protected := splitProtected()
	var out []string
	seen := map[string]bool{}
	for _, p := range in {
		c, err := splittun.CleanPath(p, protected)
		switch {
		case errors.Is(err, splittun.ErrProtected):
			return nil, errf("split_protected", "%s cannot bypass the VPN: it is or holds Windows or NOVER, or is a whole drive.", p)
		case err != nil:
			return nil, errf("bad_request", "%s: %s.", p, err.Error())
		}
		if k := strings.ToLower(c); !seen[k] {
			seen[k] = true
			out = append(out, c)
		}
	}
	return out, nil
}

// openSplit puts the split tunnel between the tunnel device and the
// engine, and lets noverd's connections for the chosen programs through
// the kill switch while the session lasts.
func openSplit(c SessionConfig, tdev *tunnel.Device) (core.TUN, io.Closer, error) {
	ifi, err := net.InterfaceByName(tdev.Name())
	if err != nil {
		return nil, nil, fmt.Errorf("tunnel interface: %w", err)
	}
	tunnelIndex := uint32(ifi.Index)
	exe, err := os.Executable()
	if err != nil {
		return nil, nil, err
	}
	permit, err := wfp.PermitProgram(exe, "NOVER split tunnelling")
	if err != nil {
		return nil, nil, fmt.Errorf("firewall exception: %w", err)
	}
	dev, err := splittun.New(splittun.Options{
		TUN: tdev, MTU: c.MTU, Rules: splittun.NewRules(c.SplitApps), Owner: splittun.NewOwner(),
		Dialer: splittun.NewDialer(func(v6 bool) (uint32, error) { return netcfg.PhysicalInterface(v6, tunnelIndex) }),
		Log:    c.Log,
	})
	if err != nil {
		permit.Close()
		return nil, nil, err
	}
	c.Log.Info("split tunnel on", "rules", len(c.SplitApps))
	return dev, permit, nil
}
