// Package netcfg applies the operating-system network configuration around
// a NOVER tunnel: interface addresses, MTU, routes, DNS and the kill switch
// on clients; forwarding and NAT on the Linux server. Every change is
// recorded and reverted by Down. External tools (ip, nft, iptables,
// route, networksetup, netsh, powershell) are run directly, never through a
// shell, with validated arguments.
package netcfg

import (
	"bytes"
	"context"
	"fmt"
	"log/slog"
	"net/netip"
	"os/exec"
	"strings"
	"time"
)

// ClientSetup describes the desired client network state.
type ClientSetup struct {
	Interface  string
	Addresses  []netip.Prefix
	MTU        int
	Routes     []netip.Prefix
	DNS        []netip.Addr
	Endpoint   netip.AddrPort
	FwMark     uint32 // Linux policy routing mark (also set on the UDP socket)
	Table      int    // Linux routing table for tunnel routes
	KillSwitch bool
	AllowLAN   bool
	// KillSwitchExempt is the full path of a program the kill switch lets
	// through: noverd itself while split tunnelling is on, so it can open
	// connections outside the tunnel for the programs the user chose.
	// Windows only (the kill switch is then built with WFP filters, see
	// internal/wfp).
	KillSwitchExempt string
	Log              *slog.Logger
}

// Client manages the client's OS network state.
type Client interface {
	// Up applies addresses, MTU, routes, DNS and (optionally) the kill switch.
	Up() error
	// SetMTU changes the tunnel interface MTU.
	SetMTU(mtu int) error
	// Refresh re-checks the underlay network (default gateway changes) and
	// keeps the server endpoint reachable outside the tunnel. It reports
	// whether the network changed.
	Refresh() (bool, error)
	// SetEndpoint updates the server address that must bypass the tunnel.
	SetEndpoint(ep netip.AddrPort) error
	// Down reverts everything Up did.
	Down() error
}

// ServerSetup describes the server's network state.
type ServerSetup struct {
	Interface       string
	Addresses       []netip.Prefix
	MTU             int
	Egress          string // egress interface; empty = auto-detect
	NAT             string // masquerade | snat | none
	SNAT4, SNAT6    netip.Addr
	Firewall        string // auto | nftables | iptables | none
	AllowPeerToPeer bool
	Peers           []PeerNet
	Log             *slog.Logger
}

// Server manages the server's OS network state (Linux only).
type Server interface {
	// Up creates addresses, enables forwarding and installs NAT/firewall
	// rules.
	Up() error
	// Down reverts everything Up did.
	Down() error
}

// PeerNet is the per-peer part of the server's NAT configuration.
type PeerNet struct {
	Name     string
	Prefixes []netip.Prefix
	Egress4  netip.Addr
	Egress6  netip.Addr
}

// undoStack records revert actions in order.
type undoStack struct {
	fns []func() error
	log *slog.Logger
}

func (u *undoStack) push(desc string, fn func() error) {
	u.fns = append(u.fns, func() error {
		if err := fn(); err != nil {
			u.log.Warn("revert failed", "step", desc, "err", err)
			return err
		}
		return nil
	})
}

func (u *undoStack) run() error {
	var first error
	for i := len(u.fns) - 1; i >= 0; i-- {
		if err := u.fns[i](); err != nil && first == nil {
			first = err
		}
	}
	u.fns = nil
	return first
}

// run executes a command with a timeout and returns its stdout.
func run(log *slog.Logger, stdin string, name string, args ...string) (string, error) {
	out, _, err := runFull(log, stdin, name, args...)
	return out, err
}

// runFull executes a command with a timeout and returns stdout and stderr.
func runFull(log *slog.Logger, stdin string, name string, args ...string) (string, string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, name, args...)
	if stdin != "" {
		cmd.Stdin = strings.NewReader(stdin)
	}
	var out, errb bytes.Buffer
	cmd.Stdout = &out
	cmd.Stderr = &errb
	hideWindow(cmd)
	err := cmd.Run()
	if log != nil {
		log.Debug("exec", "cmd", name+" "+strings.Join(args, " "), "err", err)
	}
	if err != nil {
		msg := strings.TrimSpace(errb.String())
		if msg == "" {
			msg = strings.TrimSpace(out.String())
		}
		return out.String(), errb.String(), fmt.Errorf("%s %s: %w: %s", name, strings.Join(args, " "), err, msg)
	}
	return out.String(), errb.String(), nil
}

// lanPrefixes are the destinations the kill switch permits with AllowLAN.
var lanPrefixes4 = []string{"10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "224.0.0.0/4", "255.255.255.255/32"}
var lanPrefixes6 = []string{"fe80::/10", "fc00::/7", "ff00::/8"}
