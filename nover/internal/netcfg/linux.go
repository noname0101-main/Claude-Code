//go:build linux

package netcfg

import (
	"encoding/json"
	"errors"
	"fmt"
	"log/slog"
	"net/netip"
	"os"
	"path/filepath"
	"strconv"
	"strings"

	"golang.org/x/sys/unix"
)

const (
	rulePrefSuppress = 10000
	rulePrefTunnel   = 10001
	ksTable          = "nover_killswitch"
	srvTable         = "nover"
	runDir           = "/run/nover"
	resolvConf       = "/etc/resolv.conf"
	resolvBackup     = runDir + "/resolv.conf.backup"
)

func ipv6Available() bool {
	_, err := os.Stat("/proc/sys/net/ipv6")
	return err == nil
}

func readSysctl(key string) (string, error) {
	b, err := os.ReadFile("/proc/sys/" + strings.ReplaceAll(key, ".", "/"))
	return strings.TrimSpace(string(b)), err
}

func writeSysctl(key, val string) error {
	return os.WriteFile("/proc/sys/"+strings.ReplaceAll(key, ".", "/"), []byte(val), 0o644)
}

// setSysctl sets key and registers a revert to its previous value.
func setSysctl(u *undoStack, key, val string) error {
	old, err := readSysctl(key)
	if err != nil {
		return err
	}
	if old == val {
		return nil
	}
	if err := writeSysctl(key, val); err != nil {
		return err
	}
	u.push("sysctl "+key, func() error { return writeSysctl(key, old) })
	return nil
}

func family(p netip.Prefix) string {
	if p.Addr().Is4() {
		return "-4"
	}
	return "-6"
}

// linkUp sets the MTU, brings the link up and adds addresses.
func linkUp(log *slog.Logger, iface string, mtu int, addrs []netip.Prefix) error {
	if _, err := run(log, "", "ip", "link", "set", "dev", iface, "mtu", strconv.Itoa(mtu), "up"); err != nil {
		return err
	}
	for _, a := range addrs {
		if a.Addr().Is6() && !ipv6Available() {
			log.Warn("IPv6 is not available on this host; skipping address", "address", a.String())
			continue
		}
		if _, err := run(log, "", "ip", family(a), "addr", "add", a.String(), "dev", iface); err != nil {
			return err
		}
	}
	return nil
}

type route struct {
	Dst string `json:"dst"`
	Dev string `json:"dev"`
}

// defaultEgress returns the interface of the main default route.
func defaultEgress(log *slog.Logger, fam string) string {
	out, err := run(log, "", "ip", "-j", fam, "route", "show", "default")
	if err != nil {
		return ""
	}
	var rs []route
	if json.Unmarshal([]byte(out), &rs) != nil {
		return ""
	}
	for _, r := range rs {
		if r.Dev != "" {
			return r.Dev
		}
	}
	return ""
}

// firewallBackend picks nftables or iptables.
func firewallBackend(pref string) (string, error) {
	switch pref {
	case "none":
		return "none", nil
	case "nftables":
		if !has("nft") {
			return "", errors.New("firewall = nftables but the nft binary is missing")
		}
		return "nftables", nil
	case "iptables":
		if !has("iptables") {
			return "", errors.New("firewall = iptables but the iptables binary is missing")
		}
		return "iptables", nil
	}
	if has("nft") {
		return "nftables", nil
	}
	if has("iptables") {
		return "iptables", nil
	}
	return "", errors.New("neither nft nor iptables found; install nftables or set firewall = \"none\"")
}

func quoteIf(name string) string { return strconv.Quote(name) }

// ------------------------------------------------------------------ client

type linuxClient struct {
	cfg ClientSetup
	log *slog.Logger
	u   undoStack
	ks  undoStack
}

// NewClient returns the Linux client configurator.
func NewClient(cfg ClientSetup) (Client, error) {
	if cfg.Log == nil {
		cfg.Log = slog.New(slog.DiscardHandler)
	}
	c := &linuxClient{cfg: cfg, log: cfg.Log}
	c.u.log, c.ks.log = cfg.Log, cfg.Log
	return c, nil
}

func (c *linuxClient) Up() error {
	cfg := c.cfg
	if cfg.KillSwitch {
		// Engage first so nothing leaks while the tunnel comes up.
		if err := c.killSwitchOn(); err != nil {
			return fmt.Errorf("kill switch: %w", err)
		}
	}
	if err := linkUp(c.log, cfg.Interface, cfg.MTU, cfg.Addresses); err != nil {
		c.Down()
		return err
	}
	if err := c.routesUp(); err != nil {
		c.Down()
		return err
	}
	if len(cfg.DNS) > 0 {
		if err := c.dnsUp(); err != nil {
			c.Down()
			return fmt.Errorf("dns: %w", err)
		}
	}
	return nil
}

func (c *linuxClient) routesUp() error {
	cfg := c.cfg
	v4, v6 := splitFamilies(cfg.Routes)
	table := strconv.Itoa(cfg.Table)
	mark := "0x" + strconv.FormatUint(uint64(cfg.FwMark), 16)
	for _, fam := range []struct {
		flag   string
		routes []netip.Prefix
		key    string
	}{{"-4", v4, "net.ipv4.conf.all.src_valid_mark"}, {"-6", v6, ""}} {
		if len(fam.routes) == 0 {
			continue
		}
		if fam.flag == "-6" && !ipv6Available() {
			c.log.Warn("IPv6 is not available on this host; IPv6 routes skipped")
			continue
		}
		for _, r := range fam.routes {
			if _, err := run(c.log, "", "ip", fam.flag, "route", "add", r.String(), "dev", cfg.Interface, "table", table); err != nil {
				return err
			}
		}
		// Unmarked traffic uses the tunnel table; the tunnel's own UDP
		// packets carry the mark and fall through to the main table. The
		// suppress rule keeps more specific main-table routes (LAN) working.
		flag := fam.flag
		if _, err := run(c.log, "", "ip", flag, "rule", "add", "table", "main", "suppress_prefixlength", "0", "pref", strconv.Itoa(rulePrefSuppress)); err != nil {
			return err
		}
		c.u.push("rule suppress", func() error {
			_, err := run(c.log, "", "ip", flag, "rule", "del", "pref", strconv.Itoa(rulePrefSuppress))
			return err
		})
		if _, err := run(c.log, "", "ip", flag, "rule", "add", "not", "fwmark", mark, "table", table, "pref", strconv.Itoa(rulePrefTunnel)); err != nil {
			return err
		}
		c.u.push("rule tunnel", func() error {
			_, err := run(c.log, "", "ip", flag, "rule", "del", "pref", strconv.Itoa(rulePrefTunnel))
			return err
		})
		c.u.push("flush table", func() error {
			_, err := run(c.log, "", "ip", flag, "route", "flush", "table", table)
			return err
		})
		if fam.key != "" {
			if err := setSysctl(&c.u, fam.key, "1"); err != nil {
				c.log.Warn("cannot set sysctl", "key", fam.key, "err", err)
			}
		}
	}
	return nil
}

// inInitNetNS reports whether this process runs in the host's network
// namespace. A named namespace ("ip netns add", bind-mounted under
// /run/netns, as "ip netns identify" checks) or one that differs from
// PID 1's is not. If it cannot tell, it assumes the host's.
func inInitNetNS() bool {
	var self unix.Stat_t
	if err := unix.Stat("/proc/self/ns/net", &self); err != nil {
		return true
	}
	same := func(path string) bool {
		var st unix.Stat_t
		return unix.Stat(path, &st) == nil && st.Dev == self.Dev && st.Ino == self.Ino
	}
	if ents, err := os.ReadDir("/run/netns"); err == nil {
		for _, e := range ents {
			if same(filepath.Join("/run/netns", e.Name())) {
				return false
			}
		}
	}
	var init unix.Stat_t
	if err := unix.Stat("/proc/1/ns/net", &init); err == nil {
		return init.Dev == self.Dev && init.Ino == self.Ino
	}
	return true
}

// resolvedActive reports whether DNS should be configured through
// systemd-resolved. Never inside another network namespace: resolved serves
// the host's namespace, and interface indexes differ between namespaces.
func resolvedActive() bool {
	if !has("resolvectl") || !inInitNetNS() {
		return false
	}
	target, err := os.Readlink(resolvConf)
	return err == nil && strings.Contains(target, "systemd/resolve")
}

func (c *linuxClient) dnsUp() error {
	cfg := c.cfg
	var servers []string
	for _, d := range cfg.DNS {
		servers = append(servers, d.String())
	}
	if resolvedActive() {
		args := append([]string{"dns", cfg.Interface}, servers...)
		if _, err := run(c.log, "", "resolvectl", args...); err != nil {
			return err
		}
		c.u.push("resolvectl revert", func() error {
			_, err := run(c.log, "", "resolvectl", "revert", cfg.Interface)
			return err
		})
		if _, err := run(c.log, "", "resolvectl", "domain", cfg.Interface, "~."); err != nil {
			return err
		}
		_, _ = run(c.log, "", "resolvectl", "default-route", cfg.Interface, "true")
		return nil
	}
	// Plain resolv.conf: back it up (content or symlink) and replace it.
	if err := os.MkdirAll(runDir, 0o700); err != nil {
		return err
	}
	if err := backupResolvConf(); err != nil {
		return err
	}
	c.u.push("restore resolv.conf", restoreResolvConf)
	var b strings.Builder
	b.WriteString("# Generated by nover; the original is restored on disconnect.\n")
	for _, s := range servers {
		b.WriteString("nameserver " + s + "\n")
	}
	b.WriteString("options edns0 trust-ad\n")
	return writeResolvConf([]byte(b.String()))
}

// writeResolvConf replaces resolv.conf atomically, or in place when it is a
// bind mount (containers, "ip netns exec"), where rename fails with EBUSY.
// Inside another network namespace it always writes in place: /etc is
// shared with the host there, and replacing the file (or the symlink to
// it) would change the host's DNS.
func writeResolvConf(data []byte) error {
	if !inInitNetNS() {
		return writeInPlace(data)
	}
	tmp := resolvConf + ".nover-tmp"
	if err := os.WriteFile(tmp, data, 0o644); err != nil {
		return err
	}
	err := os.Rename(tmp, resolvConf)
	if err == nil {
		return nil
	}
	os.Remove(tmp)
	if !errors.Is(err, unix.EBUSY) && !errors.Is(err, unix.EXDEV) {
		return err
	}
	return writeInPlace(data)
}

// writeInPlace overwrites resolv.conf (following a symlink) without
// replacing it.
func writeInPlace(data []byte) error {
	f, err := os.OpenFile(resolvConf, os.O_WRONLY|os.O_TRUNC, 0)
	if err != nil {
		return err
	}
	if _, err := f.Write(data); err != nil {
		f.Close()
		return err
	}
	return f.Close()
}

func backupResolvConf() error {
	if _, err := os.Lstat(resolvBackup); err == nil {
		return nil // keep the oldest backup (from before a crash)
	}
	fi, err := os.Lstat(resolvConf)
	if err != nil {
		if os.IsNotExist(err) {
			return os.WriteFile(resolvBackup, []byte("absent:"), 0o600)
		}
		return err
	}
	if fi.Mode()&os.ModeSymlink != 0 && inInitNetNS() {
		target, err := os.Readlink(resolvConf)
		if err != nil {
			return err
		}
		return os.WriteFile(resolvBackup, []byte("link:"+target), 0o600)
	}
	data, err := os.ReadFile(resolvConf)
	if err != nil {
		return err
	}
	return os.WriteFile(resolvBackup, append([]byte("file:"), data...), 0o600)
}

func restoreResolvConf() error {
	data, err := os.ReadFile(resolvBackup)
	if err != nil {
		if os.IsNotExist(err) {
			return nil
		}
		return err
	}
	s := string(data)
	switch {
	case strings.HasPrefix(s, "link:"):
		tmp := resolvConf + ".nover-tmp"
		os.Remove(tmp)
		if err := os.Symlink(strings.TrimPrefix(s, "link:"), tmp); err != nil {
			return err
		}
		if err := os.Rename(tmp, resolvConf); err != nil {
			return err
		}
	case strings.HasPrefix(s, "file:"):
		if err := writeResolvConf([]byte(strings.TrimPrefix(s, "file:"))); err != nil {
			return err
		}
	case s == "absent:":
		os.Remove(resolvConf)
	}
	return os.Remove(resolvBackup)
}

func (c *linuxClient) killSwitchOn() error {
	cfg := c.cfg
	backend, err := firewallBackend("auto")
	if err != nil {
		return err
	}
	removeKillSwitch(c.log) // clear leftovers from a previous crash
	ifq := quoteIf(cfg.Interface)
	mark := "0x" + strconv.FormatUint(uint64(cfg.FwMark), 16)
	if backend == "nftables" {
		var b strings.Builder
		fmt.Fprintf(&b, "table inet %s {\n chain output {\n  type filter hook output priority filter; policy drop;\n", ksTable)
		b.WriteString("  oifname \"lo\" accept\n")
		fmt.Fprintf(&b, "  oifname %s accept\n", ifq)
		fmt.Fprintf(&b, "  meta mark %s accept\n", mark)
		b.WriteString("  udp sport 68 udp dport 67 accept\n  udp sport 546 udp dport 547 accept\n")
		b.WriteString("  icmpv6 type { nd-router-solicit, nd-neighbor-solicit, nd-neighbor-advert } accept\n")
		if cfg.AllowLAN {
			b.WriteString("  udp dport 53 drop\n  tcp dport 53 drop\n")
			fmt.Fprintf(&b, "  ip daddr { %s } accept\n", strings.Join(lanPrefixes4, ", "))
			fmt.Fprintf(&b, "  ip6 daddr { %s } accept\n", strings.Join(lanPrefixes6, ", "))
		}
		b.WriteString("  meta l4proto tcp reject with tcp reset\n  reject with icmpx type admin-prohibited\n }\n}\n")
		if _, err := run(c.log, b.String(), "nft", "-f", "-"); err != nil {
			return err
		}
	} else {
		for _, ipt := range []string{"iptables", "ip6tables"} {
			if !has(ipt) {
				continue
			}
			v6 := ipt == "ip6tables"
			rules := [][]string{
				{"-o", "lo", "-j", "ACCEPT"},
				{"-o", cfg.Interface, "-j", "ACCEPT"},
				{"-m", "mark", "--mark", mark, "-j", "ACCEPT"},
			}
			if v6 {
				rules = append(rules, []string{"-p", "udp", "--sport", "546", "--dport", "547", "-j", "ACCEPT"},
					[]string{"-p", "ipv6-icmp", "-j", "ACCEPT"})
			} else {
				rules = append(rules, []string{"-p", "udp", "--sport", "68", "--dport", "67", "-j", "ACCEPT"})
			}
			if cfg.AllowLAN {
				rules = append(rules, []string{"-p", "udp", "--dport", "53", "-j", "DROP"}, []string{"-p", "tcp", "--dport", "53", "-j", "DROP"})
				lan := lanPrefixes4
				if v6 {
					lan = lanPrefixes6
				}
				for _, p := range lan {
					rules = append(rules, []string{"-d", p, "-j", "ACCEPT"})
				}
			}
			rules = append(rules, []string{"-j", "REJECT"})
			if _, err := run(c.log, "", ipt, "-N", "NOVER-KS"); err != nil {
				return err
			}
			for _, r := range rules {
				if _, err := run(c.log, "", ipt, append([]string{"-A", "NOVER-KS"}, r...)...); err != nil {
					return err
				}
			}
			if _, err := run(c.log, "", ipt, "-I", "OUTPUT", "1", "-j", "NOVER-KS"); err != nil {
				return err
			}
		}
	}
	c.ks.push("kill switch", func() error { removeKillSwitch(c.log); return nil })
	c.log.Info("kill switch engaged", "backend", backend)
	return nil
}

func removeKillSwitch(log *slog.Logger) {
	if has("nft") {
		_, _ = run(log, "", "nft", "delete", "table", "inet", ksTable)
	}
	for _, ipt := range []string{"iptables", "ip6tables"} {
		if !has(ipt) {
			continue
		}
		for {
			if _, err := run(log, "", ipt, "-D", "OUTPUT", "-j", "NOVER-KS"); err != nil {
				break
			}
		}
		_, _ = run(log, "", ipt, "-F", "NOVER-KS")
		_, _ = run(log, "", ipt, "-X", "NOVER-KS")
	}
}

func (c *linuxClient) SetMTU(mtu int) error {
	_, err := run(c.log, "", "ip", "link", "set", "dev", c.cfg.Interface, "mtu", strconv.Itoa(mtu))
	return err
}

// Refresh is a no-op on Linux: fwmark policy routing follows the main
// routing table automatically when the underlying network changes.
func (c *linuxClient) Refresh() (bool, error) { return false, nil }

func (c *linuxClient) SetEndpoint(netip.AddrPort) error { return nil }

func (c *linuxClient) Down() error {
	err := c.u.run()
	if e := c.ks.run(); e != nil && err == nil {
		err = e
	}
	return err
}

// CleanupClient removes state a crashed client may have left behind: the
// kill switch, policy rules, the tunnel routing table and a replaced
// resolv.conf.
func CleanupClient(table int, log *slog.Logger) error {
	if log == nil {
		log = slog.New(slog.DiscardHandler)
	}
	removeKillSwitch(log)
	for _, fam := range []string{"-4", "-6"} {
		if fam == "-6" && !ipv6Available() {
			continue
		}
		for _, pref := range []int{rulePrefSuppress, rulePrefTunnel} {
			_, _ = run(log, "", "ip", fam, "rule", "del", "pref", strconv.Itoa(pref))
		}
		_, _ = run(log, "", "ip", fam, "route", "flush", "table", strconv.Itoa(table))
	}
	return restoreResolvConf()
}

// ------------------------------------------------------------------ server

type linuxServer struct {
	cfg     ServerSetup
	log     *slog.Logger
	u       undoStack
	backend string
}

// NewServer returns the Linux server configurator.
func NewServer(cfg ServerSetup) (Server, error) {
	if cfg.Log == nil {
		cfg.Log = slog.New(slog.DiscardHandler)
	}
	s := &linuxServer{cfg: cfg, log: cfg.Log}
	s.u.log = cfg.Log
	return s, nil
}

func (s *linuxServer) Up() error {
	cfg := s.cfg
	if err := linkUp(s.log, cfg.Interface, cfg.MTU, cfg.Addresses); err != nil {
		return err
	}
	v4, v6 := splitFamilies(cfg.Addresses)
	if len(v4) > 0 {
		if err := setSysctl(&s.u, "net.ipv4.ip_forward", "1"); err != nil {
			s.Down()
			return fmt.Errorf("enable IPv4 forwarding: %w", err)
		}
	}
	if len(v6) > 0 && ipv6Available() {
		if err := setSysctl(&s.u, "net.ipv6.conf.all.forwarding", "1"); err != nil {
			s.Down()
			return fmt.Errorf("enable IPv6 forwarding: %w", err)
		}
	}
	backend, err := firewallBackend(cfg.Firewall)
	if err != nil {
		s.Down()
		return err
	}
	s.backend = backend
	if cfg.Egress == "" {
		cfg.Egress = defaultEgress(s.log, "-4")
		if cfg.Egress == "" {
			s.log.Warn("no default route found; NAT applies to every non-tunnel interface")
		}
		s.cfg.Egress = cfg.Egress
	}
	switch backend {
	case "nftables":
		RemoveServerFirewall(s.log) // leftovers from a crash
		if _, err := run(s.log, s.nftRules(), "nft", "-f", "-"); err != nil {
			s.Down()
			return err
		}
		s.u.push("nft table", func() error {
			_, err := run(s.log, "", "nft", "delete", "table", "inet", srvTable)
			return err
		})
		// Hosts with an iptables FORWARD policy of DROP (ufw, Docker) would
		// still drop forwarded traffic; add narrowly scoped accept rules.
		if err := s.iptablesCompat(); err != nil {
			s.log.Warn("iptables FORWARD compatibility rules failed", "err", err)
		}
	case "iptables":
		RemoveServerFirewall(s.log)
		if err := s.iptablesUp(); err != nil {
			s.Down()
			return err
		}
	}
	s.log.Info("server network configured", "interface", cfg.Interface, "egress", cfg.Egress,
		"nat", cfg.NAT, "firewall", backend)
	return nil
}

// natSources are the inner source prefixes NAT applies to.
func (s *linuxServer) natSources() (v4, v6 []netip.Prefix) {
	seen := map[netip.Prefix]bool{}
	add := func(p netip.Prefix) {
		p = p.Masked()
		if seen[p] {
			return
		}
		seen[p] = true
		if p.Addr().Is4() {
			v4 = append(v4, p)
		} else {
			v6 = append(v6, p)
		}
	}
	for _, a := range s.cfg.Addresses {
		add(a)
	}
	for _, p := range s.cfg.Peers {
		for _, pfx := range p.Prefixes {
			add(pfx)
		}
	}
	return
}

func joinPrefixes(ps []netip.Prefix) string {
	parts := make([]string, len(ps))
	for i, p := range ps {
		parts[i] = p.String()
	}
	return strings.Join(parts, ", ")
}

func (s *linuxServer) nftRules() string {
	cfg := s.cfg
	ifq := quoteIf(cfg.Interface)
	oif := "oifname != " + ifq
	if cfg.Egress != "" {
		oif = "oifname " + quoteIf(cfg.Egress)
	}
	var b strings.Builder
	fmt.Fprintf(&b, "table inet %s {\n", srvTable)
	b.WriteString(" chain forward {\n  type filter hook forward priority filter; policy accept;\n")
	if cfg.AllowPeerToPeer {
		fmt.Fprintf(&b, "  iifname %s oifname %s accept\n", ifq, ifq)
	} else {
		fmt.Fprintf(&b, "  iifname %s oifname %s drop\n", ifq, ifq)
	}
	fmt.Fprintf(&b, "  iifname %s accept\n", ifq)
	fmt.Fprintf(&b, "  oifname %s ct state established,related accept\n", ifq)
	fmt.Fprintf(&b, "  oifname %s drop\n }\n", ifq)
	b.WriteString(" chain mss {\n  type filter hook forward priority mangle; policy accept;\n")
	fmt.Fprintf(&b, "  oifname %s tcp flags syn tcp option maxseg size set rt mtu\n", ifq)
	fmt.Fprintf(&b, "  iifname %s tcp flags syn tcp option maxseg size set rt mtu\n }\n", ifq)
	if cfg.NAT != "none" || hasPeerEgress(cfg.Peers) {
		b.WriteString(" chain postrouting {\n  type nat hook postrouting priority srcnat; policy accept;\n")
		for _, p := range cfg.Peers {
			for _, pfx := range p.Prefixes {
				if pfx.Addr().Is4() && p.Egress4.IsValid() {
					fmt.Fprintf(&b, "  ip saddr %s %s snat ip to %s\n", pfx, oif, p.Egress4)
				}
				if pfx.Addr().Is6() && p.Egress6.IsValid() {
					fmt.Fprintf(&b, "  ip6 saddr %s %s snat ip6 to %s\n", pfx, oif, p.Egress6)
				}
			}
		}
		v4, v6 := s.natSources()
		switch cfg.NAT {
		case "masquerade":
			if len(v4) > 0 {
				fmt.Fprintf(&b, "  ip saddr { %s } %s masquerade\n", joinPrefixes(v4), oif)
			}
			if len(v6) > 0 {
				fmt.Fprintf(&b, "  ip6 saddr { %s } %s masquerade\n", joinPrefixes(v6), oif)
			}
		case "snat":
			if len(v4) > 0 && cfg.SNAT4.IsValid() {
				fmt.Fprintf(&b, "  ip saddr { %s } %s snat ip to %s\n", joinPrefixes(v4), oif, cfg.SNAT4)
			}
			if len(v6) > 0 && cfg.SNAT6.IsValid() {
				fmt.Fprintf(&b, "  ip6 saddr { %s } %s snat ip6 to %s\n", joinPrefixes(v6), oif, cfg.SNAT6)
			}
		}
		b.WriteString(" }\n")
	}
	b.WriteString("}\n")
	return b.String()
}

func hasPeerEgress(peers []PeerNet) bool {
	for _, p := range peers {
		if p.Egress4.IsValid() || p.Egress6.IsValid() {
			return true
		}
	}
	return false
}

func iptablesForwardDrops(ipt string) bool {
	out, err := run(nil, "", ipt, "-S", "FORWARD")
	return err == nil && strings.Contains(out, "-P FORWARD DROP")
}

func (s *linuxServer) iptablesCompat() error {
	for _, ipt := range []string{"iptables", "ip6tables"} {
		if !has(ipt) || !iptablesForwardDrops(ipt) {
			continue
		}
		if err := s.iptablesFwdChain(ipt); err != nil {
			return err
		}
		s.log.Info("iptables FORWARD policy is DROP; added NOVER accept rules", "tool", ipt)
	}
	return nil
}

func (s *linuxServer) iptablesFwdChain(ipt string) error {
	cfg := s.cfg
	rules := [][]string{}
	if cfg.AllowPeerToPeer {
		rules = append(rules, []string{"-i", cfg.Interface, "-o", cfg.Interface, "-j", "ACCEPT"})
	} else {
		rules = append(rules, []string{"-i", cfg.Interface, "-o", cfg.Interface, "-j", "DROP"})
	}
	rules = append(rules,
		[]string{"-i", cfg.Interface, "-j", "ACCEPT"},
		[]string{"-o", cfg.Interface, "-m", "conntrack", "--ctstate", "RELATED,ESTABLISHED", "-j", "ACCEPT"},
		[]string{"-o", cfg.Interface, "-j", "DROP"})
	if _, err := run(s.log, "", ipt, "-N", "NOVER-FWD"); err != nil {
		return err
	}
	s.u.push(ipt+" fwd chain", func() error {
		_, _ = run(s.log, "", ipt, "-D", "FORWARD", "-j", "NOVER-FWD")
		_, _ = run(s.log, "", ipt, "-F", "NOVER-FWD")
		_, err := run(s.log, "", ipt, "-X", "NOVER-FWD")
		return err
	})
	for _, r := range rules {
		if _, err := run(s.log, "", ipt, append([]string{"-A", "NOVER-FWD"}, r...)...); err != nil {
			return err
		}
	}
	_, err := run(s.log, "", ipt, "-I", "FORWARD", "1", "-j", "NOVER-FWD")
	return err
}

func (s *linuxServer) iptablesUp() error {
	cfg := s.cfg
	v4, v6 := s.natSources()
	for _, fam := range []struct {
		ipt  string
		srcs []netip.Prefix
		snat netip.Addr
	}{{"iptables", v4, cfg.SNAT4}, {"ip6tables", v6, cfg.SNAT6}} {
		if !has(fam.ipt) || len(fam.srcs) == 0 {
			continue
		}
		if fam.ipt == "ip6tables" && !ipv6Available() {
			continue
		}
		ipt := fam.ipt
		if err := s.iptablesFwdChain(ipt); err != nil {
			return err
		}
		// MSS clamping.
		if _, err := run(s.log, "", ipt, "-t", "mangle", "-N", "NOVER-MSS"); err != nil {
			return err
		}
		s.u.push(ipt+" mss chain", func() error {
			_, _ = run(s.log, "", ipt, "-t", "mangle", "-D", "FORWARD", "-j", "NOVER-MSS")
			_, _ = run(s.log, "", ipt, "-t", "mangle", "-F", "NOVER-MSS")
			_, err := run(s.log, "", ipt, "-t", "mangle", "-X", "NOVER-MSS")
			return err
		})
		for _, dir := range []string{"-i", "-o"} {
			if _, err := run(s.log, "", ipt, "-t", "mangle", "-A", "NOVER-MSS", dir, cfg.Interface, "-p", "tcp",
				"--tcp-flags", "SYN,RST", "SYN", "-j", "TCPMSS", "--clamp-mss-to-pmtu"); err != nil {
				return err
			}
		}
		if _, err := run(s.log, "", ipt, "-t", "mangle", "-I", "FORWARD", "1", "-j", "NOVER-MSS"); err != nil {
			return err
		}
		// NAT.
		if _, err := run(s.log, "", ipt, "-t", "nat", "-N", "NOVER-NAT"); err != nil {
			return err
		}
		s.u.push(ipt+" nat chain", func() error {
			_, _ = run(s.log, "", ipt, "-t", "nat", "-D", "POSTROUTING", "-j", "NOVER-NAT")
			_, _ = run(s.log, "", ipt, "-t", "nat", "-F", "NOVER-NAT")
			_, err := run(s.log, "", ipt, "-t", "nat", "-X", "NOVER-NAT")
			return err
		})
		oif := []string{"!", "-o", cfg.Interface}
		if cfg.Egress != "" {
			oif = []string{"-o", cfg.Egress}
		}
		is6 := ipt == "ip6tables"
		for _, p := range cfg.Peers {
			eg := p.Egress4
			if is6 {
				eg = p.Egress6
			}
			if !eg.IsValid() {
				continue
			}
			for _, pfx := range p.Prefixes {
				if pfx.Addr().Is6() != is6 {
					continue
				}
				args := append([]string{"-t", "nat", "-A", "NOVER-NAT", "-s", pfx.String()}, oif...)
				if _, err := run(s.log, "", ipt, append(args, "-j", "SNAT", "--to-source", eg.String())...); err != nil {
					return err
				}
			}
		}
		for _, src := range fam.srcs {
			args := append([]string{"-t", "nat", "-A", "NOVER-NAT", "-s", src.String()}, oif...)
			switch {
			case cfg.NAT == "masquerade":
				args = append(args, "-j", "MASQUERADE")
			case cfg.NAT == "snat" && fam.snat.IsValid():
				args = append(args, "-j", "SNAT", "--to-source", fam.snat.String())
			default:
				continue
			}
			if _, err := run(s.log, "", ipt, args...); err != nil {
				return err
			}
		}
		if _, err := run(s.log, "", ipt, "-t", "nat", "-I", "POSTROUTING", "1", "-j", "NOVER-NAT"); err != nil {
			return err
		}
	}
	return nil
}

// Down reverts forwarding sysctls and firewall rules.
func (s *linuxServer) Down() error { return s.u.run() }

// RemoveServerFirewall deletes NOVER server firewall state (crash cleanup).
func RemoveServerFirewall(log *slog.Logger) {
	if log == nil {
		log = slog.New(slog.DiscardHandler)
	}
	if has("nft") {
		_, _ = run(log, "", "nft", "delete", "table", "inet", srvTable)
	}
	for _, ipt := range []string{"iptables", "ip6tables"} {
		if !has(ipt) {
			continue
		}
		for _, c := range []struct{ table, parent, chain string }{
			{"filter", "FORWARD", "NOVER-FWD"}, {"mangle", "FORWARD", "NOVER-MSS"}, {"nat", "POSTROUTING", "NOVER-NAT"}} {
			for {
				if _, err := run(log, "", ipt, "-t", c.table, "-D", c.parent, "-j", c.chain); err != nil {
					break
				}
			}
			_, _ = run(log, "", ipt, "-t", c.table, "-F", c.chain)
			_, _ = run(log, "", ipt, "-t", c.table, "-X", c.chain)
		}
	}
}

// EnsureRunDir creates /run/nover with restrictive permissions.
func EnsureRunDir(path string) error {
	dir := filepath.Dir(path)
	if err := os.MkdirAll(dir, 0o755); err != nil {
		return err
	}
	return nil
}
