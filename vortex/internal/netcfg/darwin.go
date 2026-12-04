//go:build darwin

package netcfg

import (
	"bufio"
	"fmt"
	"log/slog"
	"net/netip"
	"os"
	"strconv"
	"strings"
)

// macOS: routes via `route`, addresses via `ifconfig`, DNS via
// `networksetup`, kill switch via a pf anchor under com.apple (which the
// stock pf.conf evaluates). Default routes are installed as two /1 halves so
// the system default route is kept; the server endpoint gets a host route
// via the physical gateway, re-pointed by Refresh when the network changes.

const (
	pfAnchor      = "com.apple/vortex"
	darwinRunDir  = "/var/run/vortex"
	dnsBackupFile = darwinRunDir + "/dns.backup"
)

type darwinClient struct {
	cfg      ClientSetup
	log      *slog.Logger
	u        undoStack
	ks       undoStack
	gw4, gw6 string
	epRoute  string // currently installed endpoint host route destination
	pfToken  string
	ksOn     bool
}

// NewClient returns the macOS client configurator.
func NewClient(cfg ClientSetup) (Client, error) {
	if cfg.Log == nil {
		cfg.Log = slog.New(slog.DiscardHandler)
	}
	c := &darwinClient{cfg: cfg, log: cfg.Log}
	c.u.log, c.ks.log = cfg.Log, cfg.Log
	return c, nil
}

func defaultGateway(log *slog.Logger, inet6 bool) (gw, iface string) {
	args := []string{"-n", "get", "default"}
	if inet6 {
		args = []string{"-n", "get", "-inet6", "default"}
	}
	out, err := run(log, "", "route", args...)
	if err != nil {
		return "", ""
	}
	sc := bufio.NewScanner(strings.NewReader(out))
	for sc.Scan() {
		k, v, ok := strings.Cut(strings.TrimSpace(sc.Text()), ":")
		if !ok {
			continue
		}
		switch strings.TrimSpace(k) {
		case "gateway":
			gw = strings.TrimSpace(v)
		case "interface":
			iface = strings.TrimSpace(v)
		}
	}
	return gw, iface
}

func (c *darwinClient) Up() error {
	cfg := c.cfg
	c.gw4, _ = defaultGateway(c.log, false)
	c.gw6, _ = defaultGateway(c.log, true)
	if cfg.KillSwitch {
		if err := c.killSwitchOn(); err != nil {
			return fmt.Errorf("kill switch: %w", err)
		}
	}
	if err := c.up(); err != nil {
		c.Down()
		return err
	}
	return nil
}

func (c *darwinClient) up() error {
	cfg := c.cfg
	ifn := cfg.Interface
	for _, a := range cfg.Addresses {
		if a.Addr().Is4() {
			if _, err := run(c.log, "", "ifconfig", ifn, "inet", a.Addr().String(), a.Addr().String(),
				"netmask", cidrMask4(a.Bits())); err != nil {
				return err
			}
		} else {
			if _, err := run(c.log, "", "ifconfig", ifn, "inet6", a.Addr().String(), "prefixlen", strconv.Itoa(a.Bits())); err != nil {
				return err
			}
		}
	}
	if _, err := run(c.log, "", "ifconfig", ifn, "mtu", strconv.Itoa(cfg.MTU), "up"); err != nil {
		return err
	}
	if err := c.SetEndpoint(cfg.Endpoint); err != nil {
		return err
	}
	for _, r := range cfg.Routes {
		for _, half := range splitDefault(r) {
			fam := "-inet"
			if half.Addr().Is6() {
				fam = "-inet6"
			}
			if _, err := run(c.log, "", "route", "-q", "-n", "add", fam, half.String(), "-interface", ifn); err != nil {
				return err
			}
			h := half
			c.u.push("route "+h.String(), func() error {
				_, err := run(c.log, "", "route", "-q", "-n", "delete", fam, h.String(), "-interface", ifn)
				return err
			})
		}
	}
	if len(cfg.DNS) > 0 {
		if err := c.dnsUp(); err != nil {
			return fmt.Errorf("dns: %w", err)
		}
	}
	return nil
}

// SetEndpoint pins the server address to the physical default gateway.
func (c *darwinClient) SetEndpoint(ep netip.AddrPort) error {
	changed := ep != c.cfg.Endpoint
	c.cfg.Endpoint = ep
	if changed && c.ksOn {
		// Loading an anchor replaces its rules atomically.
		if _, err := run(c.log, c.pfRules(), "pfctl", "-a", pfAnchor, "-f", "-"); err != nil {
			return err
		}
	}
	addr := ep.Addr()
	fam, gw, plen := "-inet", c.gw4, "/32"
	if addr.Is6() {
		fam, gw, plen = "-inet6", c.gw6, "/128"
	}
	if c.epRoute != "" {
		_, _ = run(c.log, "", "route", "-q", "-n", "delete", c.epFam(), c.epRoute)
		c.epRoute = ""
	}
	if gw == "" {
		c.log.Warn("no default gateway; endpoint route not installed")
		return nil
	}
	dst := addr.String() + plen
	if _, err := run(c.log, "", "route", "-q", "-n", "add", fam, dst, gw); err != nil {
		return err
	}
	c.epRoute = dst
	return nil
}

func (c *darwinClient) epFam() string {
	if strings.Contains(c.epRoute, ":") {
		return "-inet6"
	}
	return "-inet"
}

// Refresh re-points the endpoint route when the default gateway changes
// (e.g. switching from Wi-Fi to Ethernet).
func (c *darwinClient) Refresh() (bool, error) {
	gw4, _ := defaultGateway(c.log, false)
	gw6, _ := defaultGateway(c.log, true)
	if gw4 == c.gw4 && gw6 == c.gw6 {
		return false, nil
	}
	c.gw4, c.gw6 = gw4, gw6
	c.log.Info("network changed", "gateway4", gw4, "gateway6", gw6)
	return true, c.SetEndpoint(c.cfg.Endpoint)
}

func (c *darwinClient) SetMTU(mtu int) error {
	_, err := run(c.log, "", "ifconfig", c.cfg.Interface, "mtu", strconv.Itoa(mtu))
	return err
}

func networkServices(log *slog.Logger) []string {
	out, err := run(log, "", "networksetup", "-listallnetworkservices")
	if err != nil {
		return nil
	}
	var svcs []string
	for i, line := range strings.Split(out, "\n") {
		line = strings.TrimSpace(line)
		if i == 0 || line == "" || strings.HasPrefix(line, "*") {
			continue // header line / disabled services
		}
		svcs = append(svcs, line)
	}
	return svcs
}

func (c *darwinClient) dnsUp() error {
	if err := os.MkdirAll(darwinRunDir, 0o700); err != nil {
		return err
	}
	var backup strings.Builder
	servers := make([]string, 0, len(c.cfg.DNS))
	for _, d := range c.cfg.DNS {
		servers = append(servers, d.String())
	}
	for _, svc := range networkServices(c.log) {
		out, err := run(c.log, "", "networksetup", "-getdnsservers", svc)
		if err != nil {
			continue
		}
		old := "Empty"
		if !strings.Contains(out, "aren't any") {
			old = strings.Join(strings.Fields(out), " ")
		}
		fmt.Fprintf(&backup, "%s\t%s\n", svc, old)
		if _, err := run(c.log, "", "networksetup", append([]string{"-setdnsservers", svc}, servers...)...); err != nil {
			c.log.Warn("set DNS failed", "service", svc, "err", err)
		}
	}
	if _, err := os.Stat(dnsBackupFile); os.IsNotExist(err) {
		if err := os.WriteFile(dnsBackupFile, []byte(backup.String()), 0o600); err != nil {
			return err
		}
	}
	c.u.push("restore DNS", func() error { return restoreDNS(c.log) })
	return nil
}

func restoreDNS(log *slog.Logger) error {
	data, err := os.ReadFile(dnsBackupFile)
	if err != nil {
		if os.IsNotExist(err) {
			return nil
		}
		return err
	}
	for _, line := range strings.Split(string(data), "\n") {
		svc, old, ok := strings.Cut(line, "\t")
		if !ok {
			continue
		}
		_, _ = run(log, "", "networksetup", append([]string{"-setdnsservers", svc}, strings.Fields(old)...)...)
	}
	return os.Remove(dnsBackupFile)
}

// pfRules renders the kill switch anchor.
func (c *darwinClient) pfRules() string {
	cfg := c.cfg
	var b strings.Builder
	b.WriteString("pass out quick on lo0 all\n")
	fmt.Fprintf(&b, "pass out quick on %s all\n", cfg.Interface)
	ep := cfg.Endpoint
	fmt.Fprintf(&b, "pass out quick proto udp from any to %s port %d\n", ep.Addr(), ep.Port())
	b.WriteString("pass out quick inet proto udp from any port 68 to any port 67\n")
	b.WriteString("pass out quick inet6 proto udp from any port 546 to any port 547\n")
	b.WriteString("pass out quick inet6 proto icmp6 all\n")
	if cfg.AllowLAN {
		b.WriteString("block drop out quick proto { tcp, udp } from any to any port 53\n")
		fmt.Fprintf(&b, "pass out quick inet from any to { %s }\n", strings.Join(lanPrefixes4, ", "))
		fmt.Fprintf(&b, "pass out quick inet6 from any to { %s }\n", strings.Join(lanPrefixes6, ", "))
	}
	b.WriteString("block return out quick all\n")
	return b.String()
}

func (c *darwinClient) killSwitchOn() error {
	if _, err := run(c.log, c.pfRules(), "pfctl", "-a", pfAnchor, "-f", "-"); err != nil {
		return err
	}
	stdout, stderr, err := runFull(c.log, "", "pfctl", "-E")
	out := stdout + "\n" + stderr // the reference token is printed on stderr
	if err != nil {
		_, _ = run(c.log, "", "pfctl", "-a", pfAnchor, "-F", "all")
		return err
	}
	for _, line := range strings.Split(out, "\n") {
		if k, v, ok := strings.Cut(line, ":"); ok && strings.TrimSpace(k) == "Token" {
			c.pfToken = strings.TrimSpace(v)
		}
	}
	c.ksOn = true
	c.ks.push("pf anchor", func() error {
		c.ksOn = false
		_, err := run(c.log, "", "pfctl", "-a", pfAnchor, "-F", "all")
		if c.pfToken != "" {
			_, _ = run(c.log, "", "pfctl", "-X", c.pfToken)
		}
		return err
	})
	c.log.Info("kill switch engaged", "backend", "pf")
	return nil
}

func (c *darwinClient) Down() error {
	if c.epRoute != "" {
		_, _ = run(c.log, "", "route", "-q", "-n", "delete", c.epFam(), c.epRoute)
		c.epRoute = ""
	}
	err := c.u.run()
	if e := c.ks.run(); e != nil && err == nil {
		err = e
	}
	return err
}

// CleanupClient removes a leftover kill switch and restores DNS.
func CleanupClient(table int, log *slog.Logger) error {
	if log == nil {
		log = slog.New(slog.DiscardHandler)
	}
	_, _ = run(log, "", "pfctl", "-a", pfAnchor, "-F", "all")
	return restoreDNS(log)
}
