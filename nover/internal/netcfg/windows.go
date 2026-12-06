//go:build windows

package netcfg

import (
	"encoding/base64"
	"errors"
	"fmt"
	"log/slog"
	"net"
	"net/netip"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"unicode/utf16"
	"unsafe"

	"golang.org/x/sys/windows"

	"github.com/noname0101-main/Claude-Code/nover/internal/wfp"
)

// Windows: addresses, MTU, routes and DNS via netsh on the Wintun adapter
// (which disappears with all its settings when the tunnel closes). The
// server endpoint gets a host route via the best physical default route,
// found with GetIpForwardTable2 and re-checked by Refresh.
//
// Kill switch and DNS leak protection use Windows Defender Firewall block
// rules (group "NOVER"). Block rules win over every allow rule, so other
// software's allow rules cannot open holes. The rules match on the *local*
// address: anything not sourced from the tunnel addresses (or loopback,
// link-local, unspecified) is blocked unless it goes to the server endpoint
// (or, with allow_lan, to a local network). The rules are persistent, so a
// crash leaves the machine fail-closed until `nover cleanup`.

const (
	fwGroup     = "NOVER"
	fwKSName    = "NOVER-KillSwitch"
	fwDNSPrefix = "NOVER-DNS"
)

func stateDir() string {
	pd := os.Getenv("ProgramData")
	if pd == "" {
		pd = `C:\ProgramData`
	}
	return filepath.Join(pd, "NOVER")
}

func profileBackupFile() string { return filepath.Join(stateDir(), "firewall-profiles.backup") }

type defRoute struct {
	ifIndex uint32
	nextHop netip.Addr // invalid for on-link default routes
}

type windowsClient struct {
	cfg     ClientSetup
	log     *slog.Logger
	u       undoStack
	ks      undoStack
	ifIndex uint32
	def4    defRoute
	def6    defRoute
	epRoute []string // netsh args that delete the endpoint route
	ksOn    bool
}

// NewClient returns the Windows client configurator.
func NewClient(cfg ClientSetup) (Client, error) {
	if cfg.Log == nil {
		cfg.Log = slog.New(slog.DiscardHandler)
	}
	c := &windowsClient{cfg: cfg, log: cfg.Log}
	c.u.log, c.ks.log = cfg.Log, cfg.Log
	return c, nil
}

func sockaddrInetAddr(sa *windows.RawSockaddrInet) netip.Addr {
	switch sa.Family {
	case windows.AF_INET:
		s4 := (*windows.RawSockaddrInet4)(unsafe.Pointer(sa))
		return netip.AddrFrom4(s4.Addr)
	case windows.AF_INET6:
		s6 := (*windows.RawSockaddrInet6)(unsafe.Pointer(sa))
		return netip.AddrFrom16(s6.Addr)
	}
	return netip.Addr{}
}

// bestDefaultRoute returns the default route with the lowest effective
// metric (route + interface), ignoring the tunnel interface.
func bestDefaultRoute(family uint16, exclude uint32) (defRoute, bool) {
	var table *windows.MibIpForwardTable2
	if err := windows.GetIpForwardTable2(family, &table); err != nil {
		return defRoute{}, false
	}
	defer windows.FreeMibTable(unsafe.Pointer(table))
	best, bestMetric, found := defRoute{}, uint64(1<<63), false
	for _, r := range table.Rows() {
		if r.DestinationPrefix.PrefixLength != 0 || r.InterfaceIndex == exclude {
			continue
		}
		row := windows.MibIpInterfaceRow{Family: family, InterfaceIndex: r.InterfaceIndex}
		if windows.GetIpInterfaceEntry(&row) != nil || row.Connected == 0 {
			continue
		}
		m := uint64(r.Metric) + uint64(row.Metric)
		if m < bestMetric {
			nh := sockaddrInetAddr(&r.NextHop)
			if nh.IsUnspecified() {
				nh = netip.Addr{}
			}
			best, bestMetric, found = defRoute{ifIndex: r.InterfaceIndex, nextHop: nh}, m, true
		}
	}
	return best, found
}

// PhysicalInterface returns the index of the interface with the best
// default route, ignoring the tunnel interface (index tunnel). Split
// tunnelling binds the sockets of programs that bypass the tunnel to it.
func PhysicalInterface(v6 bool, tunnel uint32) (uint32, error) {
	fam := uint16(windows.AF_INET)
	if v6 {
		fam = windows.AF_INET6
	}
	d, ok := bestDefaultRoute(fam, tunnel)
	if !ok {
		if v6 {
			return 0, errors.New("no IPv6 internet connection outside the tunnel")
		}
		return 0, errors.New("no internet connection outside the tunnel")
	}
	return d.ifIndex, nil
}

func (c *windowsClient) netsh(args ...string) error {
	_, err := run(c.log, "", "netsh", args...)
	return err
}

func (c *windowsClient) Up() error {
	ifi, err := net.InterfaceByName(c.cfg.Interface)
	if err != nil {
		return fmt.Errorf("tunnel interface: %w", err)
	}
	c.ifIndex = uint32(ifi.Index)
	c.def4, _ = bestDefaultRoute(windows.AF_INET, c.ifIndex)
	c.def6, _ = bestDefaultRoute(windows.AF_INET6, c.ifIndex)
	if c.cfg.KillSwitch {
		if err := c.killSwitchOn(); err != nil {
			c.Down()
			return fmt.Errorf("kill switch: %w", err)
		}
	}
	if err := c.up(); err != nil {
		c.Down()
		return err
	}
	return nil
}

func (c *windowsClient) up() error {
	cfg := c.cfg
	idx := strconv.Itoa(int(c.ifIndex))
	has6 := false
	for _, a := range cfg.Addresses {
		if a.Addr().Is4() {
			if err := c.netsh("interface", "ipv4", "add", "address", "name="+idx, "address="+a.Addr().String(), "mask="+cidrMask4(a.Bits()), "store=active"); err != nil {
				return err
			}
		} else {
			has6 = true
			if err := c.netsh("interface", "ipv6", "add", "address", "interface="+idx, "address="+a.String(), "store=active"); err != nil {
				return err
			}
		}
	}
	if err := c.SetMTU(cfg.MTU); err != nil {
		return err
	}
	// Prefer the tunnel for DNS and routing ties.
	_ = c.netsh("interface", "ipv4", "set", "interface", "interface="+idx, "metric=1")
	if has6 {
		_ = c.netsh("interface", "ipv6", "set", "interface", "interface="+idx, "metric=1")
	}
	if err := c.SetEndpoint(cfg.Endpoint); err != nil {
		return err
	}
	for _, r := range cfg.Routes {
		if r.Addr().Is6() && !has6 {
			continue // no IPv6 in the tunnel: the kill switch (if on) blocks v6
		}
		for _, half := range splitDefault(r) {
			fam := "ipv4"
			if half.Addr().Is6() {
				fam = "ipv6"
			}
			if err := c.netsh("interface", fam, "add", "route", "prefix="+half.String(), "interface="+idx, "metric=0", "store=active"); err != nil {
				return err
			}
		}
	}
	if len(cfg.DNS) > 0 {
		if err := c.dnsUp(idx); err != nil {
			return fmt.Errorf("dns: %w", err)
		}
	}
	return nil
}

func (c *windowsClient) SetMTU(mtu int) error {
	idx := strconv.Itoa(int(c.ifIndex))
	if err := c.netsh("interface", "ipv4", "set", "subinterface", "interface="+idx, "mtu="+strconv.Itoa(mtu), "store=active"); err != nil {
		return err
	}
	for _, a := range c.cfg.Addresses {
		if a.Addr().Is6() {
			return c.netsh("interface", "ipv6", "set", "subinterface", "interface="+idx, "mtu="+strconv.Itoa(mtu), "store=active")
		}
	}
	return nil
}

func (c *windowsClient) dnsUp(idx string) error {
	n4, n6 := 0, 0
	for _, d := range c.cfg.DNS {
		fam, n := "ipv4", &n4
		if d.Is6() {
			fam, n = "ipv6", &n6
		}
		*n++
		var err error
		if *n == 1 {
			err = c.netsh("interface", fam, "set", "dnsservers", "name="+idx, "source=static", "address="+d.String(), "register=none", "validate=no")
		} else {
			err = c.netsh("interface", fam, "add", "dnsservers", "name="+idx, "address="+d.String(), "index="+strconv.Itoa(*n), "validate=no")
		}
		if err != nil {
			return err
		}
	}
	// Windows asks every interface's resolvers in parallel ("smart
	// multi-homed name resolution"); block DNS outside the tunnel so
	// queries cannot leak even without the kill switch.
	local := c.nonTunnelLocal()
	var stmts []string
	for _, proto := range []string{"UDP", "TCP"} {
		stmts = append(stmts, fmt.Sprintf("New-NetFirewallRule -Name '%s-%s' -DisplayName 'NOVER DNS leak protection (%s)' -Group '%s' -Direction Outbound -Action Block -Protocol %s -RemotePort 53 -LocalAddress %s -Profile Any | Out-Null",
			fwDNSPrefix, proto, proto, fwGroup, proto, psArray(local)))
	}
	if err := powershell(c.log, stmts...); err != nil {
		return err
	}
	c.u.push("dns firewall rules", func() error {
		return powershell(c.log, fmt.Sprintf("Remove-NetFirewallRule -Name '%s-UDP','%s-TCP' -ErrorAction SilentlyContinue", fwDNSPrefix, fwDNSPrefix))
	})
	return nil
}

// SetEndpoint installs the endpoint host route via the physical default
// route and, with the kill switch on, re-targets its exception.
func (c *windowsClient) SetEndpoint(ep netip.AddrPort) error {
	changed := ep.Addr() != c.cfg.Endpoint.Addr()
	c.cfg.Endpoint = ep
	if c.epRoute != nil {
		_ = c.netsh(c.epRoute...)
		c.epRoute = nil
	}
	if changed && c.ksOn {
		var err error
		if c.cfg.KillSwitchExempt != "" {
			err = wfp.Set(c.wfpKillSwitch())
		} else {
			err = powershell(c.log, fmt.Sprintf("Set-NetFirewallRule -Name '%s' -RemoteAddress %s", fwKSName, psArray(c.ksRemote())))
		}
		if err != nil {
			return err
		}
	}
	fam, def := "ipv4", c.def4
	if ep.Addr().Is6() {
		fam, def = "ipv6", c.def6
	}
	if def.ifIndex == 0 {
		c.log.Warn("no default route; endpoint route not installed")
		return nil
	}
	args := []string{"interface", fam, "add", "route", "prefix=" + hostPrefix(ep.Addr()).String(),
		"interface=" + strconv.Itoa(int(def.ifIndex))}
	if def.nextHop.IsValid() {
		args = append(args, "nexthop="+def.nextHop.String())
	}
	args = append(args, "metric=0", "store=active")
	if err := c.netsh(args...); err != nil {
		return err
	}
	del := append([]string(nil), args[:len(args)-2]...)
	del[2] = "delete"
	c.epRoute = append(del, "store=active")
	return nil
}

// Refresh re-points the endpoint route if the physical default route moved.
func (c *windowsClient) Refresh() (bool, error) {
	d4, _ := bestDefaultRoute(windows.AF_INET, c.ifIndex)
	d6, _ := bestDefaultRoute(windows.AF_INET6, c.ifIndex)
	if d4 == c.def4 && d6 == c.def6 {
		return false, nil
	}
	c.def4, c.def6 = d4, d6
	c.log.Info("network changed", "if4", d4.ifIndex, "if6", d6.ifIndex)
	return true, c.SetEndpoint(c.cfg.Endpoint)
}

// nonTunnelLocal lists local (source) addresses that are not the tunnel's
// own, loopback, link-local or unspecified.
func (c *windowsClient) nonTunnelLocal() []string { return rangeList(c.nonTunnelLocalRanges()) }

func (c *windowsClient) nonTunnelLocalRanges() []addrRange {
	excl := []netip.Prefix{
		netip.MustParsePrefix("0.0.0.0/32"), netip.MustParsePrefix("127.0.0.0/8"),
		netip.MustParsePrefix("169.254.0.0/16"),
		netip.MustParsePrefix("::/128"), netip.MustParsePrefix("::1/128"), netip.MustParsePrefix("fe80::/10"),
	}
	for _, a := range c.cfg.Addresses {
		excl = append(excl, hostPrefix(a.Addr()))
	}
	return append(complement(excl, false), complement(excl, true)...)
}

// ksRemote lists the destinations the kill switch blocks: everything except
// the server endpoint, limited broadcast (DHCP), loopback, link-local
// multicast and, with allow_lan, local networks.
func (c *windowsClient) ksRemote() []string { return rangeList(c.ksRemoteRanges()) }

func (c *windowsClient) ksRemoteRanges() []addrRange {
	excl := []netip.Prefix{
		hostPrefix(c.cfg.Endpoint.Addr()),
		netip.MustParsePrefix("255.255.255.255/32"), netip.MustParsePrefix("127.0.0.0/8"),
		netip.MustParsePrefix("::1/128"), netip.MustParsePrefix("ff02::/16"),
	}
	if c.cfg.AllowLAN {
		for _, s := range append(append([]string(nil), lanPrefixes4...), lanPrefixes6...) {
			excl = append(excl, netip.MustParsePrefix(s))
		}
	}
	return append(complement(excl, false), complement(excl, true)...)
}

// wfpKillSwitch is the kill switch rule as WFP filters, for split
// tunnelling.
func (c *windowsClient) wfpKillSwitch() wfp.KillSwitch {
	conv := func(rs []addrRange) []wfp.Range {
		out := make([]wfp.Range, len(rs))
		for i, r := range rs {
			out[i] = wfp.Range{From: r.from, To: r.to}
		}
		return out
	}
	return wfp.KillSwitch{Program: c.cfg.KillSwitchExempt,
		Local: conv(c.nonTunnelLocalRanges()), Remote: conv(c.ksRemoteRanges())}
}

func (c *windowsClient) killSwitchOn() error {
	if err := os.MkdirAll(stateDir(), 0o700); err != nil {
		return err
	}
	// Firewall rules only apply on profiles where the firewall is on:
	// enable all profiles and remember which were off.
	out, err := runPS(c.log, "Get-NetFirewallProfile | Where-Object { -not $_.Enabled } | ForEach-Object { $_.Name }")
	if err != nil {
		return err
	}
	var disabled []string
	for _, f := range strings.Fields(out) {
		if f == "Domain" || f == "Private" || f == "Public" {
			disabled = append(disabled, f)
		}
	}
	if _, err := os.Stat(profileBackupFile()); os.IsNotExist(err) {
		if err := os.WriteFile(profileBackupFile(), []byte(strings.Join(disabled, ",")), 0o600); err != nil {
			return err
		}
	}
	var stmts []string
	backend := "windows-firewall"
	if c.cfg.KillSwitchExempt != "" {
		backend = "wfp"
		if err := wfp.Set(c.wfpKillSwitch()); err != nil {
			return err
		}
	} else {
		stmts = append(stmts, fmt.Sprintf("New-NetFirewallRule -Name '%s' -DisplayName 'NOVER kill switch' -Group '%s' -Direction Outbound -Action Block -Protocol Any -LocalAddress %s -RemoteAddress %s -Profile Any | Out-Null",
			fwKSName, fwGroup, psArray(c.nonTunnelLocal()), psArray(c.ksRemote())))
	}
	if c.cfg.AllowLAN {
		// LAN is allowed, but DNS to LAN resolvers would leak queries.
		for _, proto := range []string{"UDP", "TCP"} {
			stmts = append(stmts, fmt.Sprintf("New-NetFirewallRule -Name '%s-LAN%s' -DisplayName 'NOVER kill switch DNS (%s)' -Group '%s' -Direction Outbound -Action Block -Protocol %s -RemotePort 53 -LocalAddress %s -Profile Any | Out-Null",
				fwKSName, proto, proto, fwGroup, proto, psArray(c.nonTunnelLocal())))
		}
	}
	if len(disabled) > 0 {
		stmts = append(stmts, "Set-NetFirewallProfile -Profile "+strings.Join(disabled, ",")+" -Enabled True")
	}
	if len(stmts) > 0 {
		if err := powershell(c.log, stmts...); err != nil {
			_ = removeFirewall(c.log)
			return err
		}
	}
	c.ksOn = true
	c.ks.push("kill switch", func() error { c.ksOn = false; return removeFirewall(c.log) })
	c.log.Info("kill switch engaged", "backend", backend)
	return nil
}

// removeFirewall deletes all NOVER rules and WFP filters and restores
// firewall profiles.
func removeFirewall(log *slog.Logger) error {
	wfpErr := wfp.Remove()
	if wfpErr != nil {
		log.Warn("remove the WFP kill switch", "err", wfpErr)
	}
	stmts := []string{fmt.Sprintf("Remove-NetFirewallRule -Group '%s' -ErrorAction SilentlyContinue", fwGroup)}
	data, err := os.ReadFile(profileBackupFile())
	if err == nil {
		var profs []string
		for _, p := range strings.Split(strings.TrimSpace(string(data)), ",") {
			if p == "Domain" || p == "Private" || p == "Public" {
				profs = append(profs, p)
			}
		}
		if len(profs) > 0 {
			stmts = append(stmts, "Set-NetFirewallProfile -Profile "+strings.Join(profs, ",")+" -Enabled False")
		}
	}
	if err := powershell(log, stmts...); err != nil {
		return err
	}
	if err := os.Remove(profileBackupFile()); err != nil && !errors.Is(err, os.ErrNotExist) {
		return err
	}
	return wfpErr
}

func (c *windowsClient) Down() error {
	if c.epRoute != nil {
		_ = c.netsh(c.epRoute...)
		c.epRoute = nil
	}
	err := c.u.run()
	if e := c.ks.run(); e != nil && err == nil {
		err = e
	}
	return err
}

// CleanupClient removes leftover NOVER firewall rules and WFP filters
// (kill switch, DNS leak protection) after a crash.
func CleanupClient(table int, log *slog.Logger) error {
	if log == nil {
		log = slog.New(slog.DiscardHandler)
	}
	return removeFirewall(log)
}

// psArray formats values as a PowerShell array of single-quoted strings.
// Values are addresses/ranges built by this package; quotes are escaped
// anyway.
func psArray(vals []string) string {
	q := make([]string, len(vals))
	for i, v := range vals {
		q[i] = "'" + strings.ReplaceAll(v, "'", "''") + "'"
	}
	return "@(" + strings.Join(q, ",") + ")"
}

// runPS runs a PowerShell script (passed base64-encoded, so no quoting
// issues) and returns its output; a failing statement fails the script.
func runPS(log *slog.Logger, stmts ...string) (string, error) {
	script := "$ErrorActionPreference = 'Stop'; $ProgressPreference = 'SilentlyContinue'; try { " +
		strings.Join(stmts, "; ") + " } catch { [Console]::Error.WriteLine($_.ToString()); exit 1 }"
	u := utf16.Encode([]rune(script))
	b := make([]byte, 2*len(u))
	for i, r := range u {
		b[2*i], b[2*i+1] = byte(r), byte(r>>8)
	}
	return run(log, "", "powershell.exe", "-NoLogo", "-NoProfile", "-NonInteractive",
		"-ExecutionPolicy", "Bypass", "-EncodedCommand", base64.StdEncoding.EncodeToString(b))
}

func powershell(log *slog.Logger, stmts ...string) error {
	_, err := runPS(log, stmts...)
	return err
}

// hostPrefix returns the single-address prefix for a.
func hostPrefix(a netip.Addr) netip.Prefix {
	return netip.PrefixFrom(a, a.BitLen())
}
