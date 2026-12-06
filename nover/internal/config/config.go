// Package config loads and validates NOVER TOML configuration files.
//
// Files containing private keys must not be readable by group/others
// (mode 0600 or 0400 on Unix; on Windows the ACL must not grant access to
// Everyone/Users/Authenticated Users). Loading fails otherwise.
package config

import (
	"bytes"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"github.com/BurntSushi/toml"
	"github.com/noname0101-main/Claude-Code/nover/internal/core"
)

// Defaults.
const (
	DefaultPort       = 51443
	DefaultMTU        = 1420
	DefaultKeepalive  = 25
	DefaultPadMultple = 16
	DefaultMark       = 0x4e56 // "NV"
	DefaultTable      = 0x4e56
)

// Server is the server configuration file.
type Server struct {
	Server  ServerSection   `toml:"server"`
	Managed *ManagedSection `toml:"managed"`
	Peers   []ServerPeer    `toml:"peer"`

	PrivateKey core.PrivateKey `toml:"-"`
}

// ManagedSection is the optional [managed] table: the server takes its
// peers from the NOVER API and reports heartbeats to it.
type ManagedSection struct {
	APIURL            string `toml:"api_url"`
	NodeTokenFile     string `toml:"node_token_file"`
	SyncInterval      int    `toml:"sync_interval"`      // seconds, default 15
	HeartbeatInterval int    `toml:"heartbeat_interval"` // seconds, default 30
	CAFile            string `toml:"ca_file"`            // extra trusted CA (PEM), optional

	Token string `toml:"-"`
	CAPEM []byte `toml:"-"`
}

// ServerSection is the [server] table.
type ServerSection struct {
	PrivateKey      string   `toml:"private_key"`
	PrivateKeyFile  string   `toml:"private_key_file"`
	ListenPort      int      `toml:"listen_port"`
	ListenAddresses []string `toml:"listen_addresses"`
	Interface       string   `toml:"interface"`
	Address         []string `toml:"address"`
	MTU             int      `toml:"mtu"`
	EgressInterface string   `toml:"egress_interface"`
	NAT             string   `toml:"nat"` // masquerade | snat | none
	SNATIPv4        string   `toml:"snat_ipv4"`
	SNATIPv6        string   `toml:"snat_ipv6"`
	Firewall        string   `toml:"firewall"` // auto | nftables | iptables | none
	AllowPeerToPeer bool     `toml:"allow_peer_to_peer"`
	User            string   `toml:"user"`
	ControlSocket   string   `toml:"control_socket"`
	LogLevel        string   `toml:"log_level"`
	PadMultiple     *int     `toml:"pad_multiple"`
	RandomPadding   int      `toml:"random_padding"`
	// LogPeerAddresses writes clients' real IP addresses to the log.
	// Default: false in managed mode (a VPN service), true otherwise.
	LogPeerAddresses *bool `toml:"log_peer_addresses"`

	Addresses []netip.Prefix `toml:"-"`
	Listen    []netip.Addr   `toml:"-"`
	SNAT4     netip.Addr     `toml:"-"`
	SNAT6     netip.Addr     `toml:"-"`
}

// ServerPeer is a [[peer]] table.
type ServerPeer struct {
	Name       string   `toml:"name"`
	PublicKey  string   `toml:"public_key"`
	AllowedIPs []string `toml:"allowed_ips"`
	EgressIPv4 string   `toml:"egress_ipv4"`
	EgressIPv6 string   `toml:"egress_ipv6"`

	Key      core.PublicKey `toml:"-"`
	Prefixes []netip.Prefix `toml:"-"`
	Egress4  netip.Addr     `toml:"-"`
	Egress6  netip.Addr     `toml:"-"`
}

// Client is the client configuration file.
type Client struct {
	Client     ClientSection `toml:"client"`
	Server     ClientServer  `toml:"server"`
	PrivateKey core.PrivateKey
}

// ClientSection is the [client] table.
type ClientSection struct {
	PrivateKey     string   `toml:"private_key"`
	PrivateKeyFile string   `toml:"private_key_file"`
	Address        []string `toml:"address"`
	DNS            []string `toml:"dns"`
	MTU            int      `toml:"mtu"`
	AutoMTU        *bool    `toml:"auto_mtu"`
	Interface      string   `toml:"interface"`
	KillSwitch     bool     `toml:"kill_switch"`
	AllowLAN       *bool    `toml:"allow_lan"`
	Routes         []string `toml:"routes"`
	ControlSocket  string   `toml:"control_socket"`
	LogLevel       string   `toml:"log_level"`
	PadMultiple    *int     `toml:"pad_multiple"`
	RandomPadding  int      `toml:"random_padding"`
	FwMark         int      `toml:"fwmark"`
	RouteTable     int      `toml:"route_table"`

	Addresses []netip.Prefix `toml:"-"`
	DNSAddrs  []netip.Addr   `toml:"-"`
	RoutePfx  []netip.Prefix `toml:"-"`
}

// ClientServer is the client's [server] table.
type ClientServer struct {
	PublicKey string `toml:"public_key"`
	Endpoint  string `toml:"endpoint"`
	Keepalive *int   `toml:"keepalive"`

	Key core.PublicKey `toml:"-"`
}

// AutoMTUEnabled reports whether path MTU discovery is on (default true).
func (c *Client) AutoMTUEnabled() bool { return c.Client.AutoMTU == nil || *c.Client.AutoMTU }

// AllowLANEnabled reports whether the kill switch permits LAN traffic
// (default true).
func (c *Client) AllowLANEnabled() bool { return c.Client.AllowLAN == nil || *c.Client.AllowLAN }

// KeepaliveDuration returns the persistent keepalive interval.
func (c *Client) KeepaliveDuration() time.Duration {
	if c.Server.Keepalive == nil {
		return DefaultKeepalive * time.Second
	}
	return time.Duration(*c.Server.Keepalive) * time.Second
}

// PadMultiple returns the configured padding multiple (default 16).
func padMultiple(p *int) int {
	if p == nil {
		return DefaultPadMultple
	}
	return *p
}

// PadMultiple returns the data padding multiple.
func (s *Server) PadMultiple() int { return padMultiple(s.Server.PadMultiple) }

// PadMultiple returns the data padding multiple.
func (c *Client) PadMultiple() int { return padMultiple(c.Client.PadMultiple) }

// readSecretFile reads a file after verifying its permissions.
func readSecretFile(path string) ([]byte, error) {
	if err := CheckPermissions(path); err != nil {
		return nil, err
	}
	data, err := os.ReadFile(path)
	if err != nil {
		return nil, err
	}
	return data, nil
}

func decodeStrict(data []byte, v any, path string) error {
	md, err := toml.NewDecoder(bytes.NewReader(data)).Decode(v)
	if err != nil {
		return fmt.Errorf("%s: %w", path, err)
	}
	if und := md.Undecoded(); len(und) > 0 {
		keys := make([]string, len(und))
		for i, k := range und {
			keys[i] = k.String()
		}
		return fmt.Errorf("%s: unknown keys: %s", path, strings.Join(keys, ", "))
	}
	return nil
}

func loadPrivateKey(inline, file, cfgPath string) (core.PrivateKey, error) {
	switch {
	case inline != "" && file != "":
		return core.PrivateKey{}, errors.New("set only one of private_key and private_key_file")
	case inline != "":
		return core.ParsePrivateKey(inline)
	case file != "":
		if !filepath.IsAbs(file) {
			file = filepath.Join(filepath.Dir(cfgPath), file)
		}
		data, err := readSecretFile(file)
		if err != nil {
			return core.PrivateKey{}, err
		}
		k, err := core.ParsePrivateKey(string(data))
		clear(data)
		return k, err
	}
	return core.PrivateKey{}, errors.New("private_key or private_key_file is required")
}

func parsePrefixes(list []string, what string, hostOK bool) ([]netip.Prefix, error) {
	var out []netip.Prefix
	for _, s := range list {
		s = strings.TrimSpace(s)
		p, err := netip.ParsePrefix(s)
		if err != nil && hostOK {
			var a netip.Addr
			if a, err = netip.ParseAddr(s); err == nil {
				p = netip.PrefixFrom(a, a.BitLen())
			}
		}
		if err != nil {
			return nil, fmt.Errorf("%s: invalid prefix %q", what, s)
		}
		out = append(out, p)
	}
	return out, nil
}

func parseLogLevel(s string) error {
	switch strings.ToLower(s) {
	case "", "debug", "info", "warn", "error":
		return nil
	}
	return fmt.Errorf("log_level: unknown level %q", s)
}

func validatePadding(pad *int, random int) error {
	if pad != nil && (*pad < 0 || *pad > 256) {
		return errors.New("pad_multiple must be between 0 and 256")
	}
	if random < 0 || random > 1024 {
		return errors.New("random_padding must be between 0 and 1024")
	}
	return nil
}

func validateIfName(name string) error {
	if name == "" {
		return nil
	}
	if len(name) > 15 {
		return fmt.Errorf("interface: name %q too long (max 15)", name)
	}
	for _, r := range name {
		ok := r >= 'a' && r <= 'z' || r >= 'A' && r <= 'Z' || r >= '0' && r <= '9' || r == '-' || r == '_' || r == '.'
		if !ok {
			return fmt.Errorf("interface: invalid name %q (allowed: letters, digits, - _ .)", name)
		}
	}
	return nil
}

// LoadServer reads and validates a server config.
func LoadServer(path string) (*Server, error) {
	data, err := readSecretFile(path)
	if err != nil {
		return nil, err
	}
	defer clear(data)
	var c Server
	if err := decodeStrict(data, &c, path); err != nil {
		return nil, err
	}
	s := &c.Server
	if c.PrivateKey, err = loadPrivateKey(s.PrivateKey, s.PrivateKeyFile, path); err != nil {
		return nil, fmt.Errorf("%s: %w", path, err)
	}
	s.PrivateKey = ""
	if err := c.validate(); err != nil {
		return nil, fmt.Errorf("%s: %w", path, err)
	}
	if m := c.Managed; m != nil {
		if err := m.load(path); err != nil {
			return nil, fmt.Errorf("%s: [managed] %w", path, err)
		}
	}
	return &c, nil
}

func (m *ManagedSection) load(cfgPath string) error {
	if !strings.HasPrefix(m.APIURL, "https://") && !strings.HasPrefix(m.APIURL, "http://127.0.0.1") {
		return errors.New("api_url must be an https:// URL")
	}
	if m.SyncInterval == 0 {
		m.SyncInterval = 15
	}
	if m.HeartbeatInterval == 0 {
		m.HeartbeatInterval = 30
	}
	if m.SyncInterval < 5 || m.SyncInterval > 3600 || m.HeartbeatInterval < 5 || m.HeartbeatInterval > 80 {
		return errors.New("sync_interval must be 5..3600 and heartbeat_interval 5..80 seconds (the API marks a node offline after 90 s)")
	}
	abs := func(f string) string {
		if f != "" && !filepath.IsAbs(f) {
			return filepath.Join(filepath.Dir(cfgPath), f)
		}
		return f
	}
	if m.NodeTokenFile == "" {
		return errors.New("node_token_file is required")
	}
	tok, err := readSecretFile(abs(m.NodeTokenFile))
	if err != nil {
		return fmt.Errorf("node_token_file: %w", err)
	}
	m.Token = strings.TrimSpace(string(tok))
	if !strings.HasPrefix(m.Token, "nvn_") || len(m.Token) != 47 {
		return errors.New("node_token_file does not contain a node token (nvn_...)")
	}
	if m.CAFile != "" {
		if m.CAPEM, err = os.ReadFile(abs(m.CAFile)); err != nil {
			return fmt.Errorf("ca_file: %w", err)
		}
	}
	return nil
}

func (c *Server) validate() error {
	s := &c.Server
	var err error
	if s.ListenPort == 0 {
		s.ListenPort = DefaultPort
	}
	if s.ListenPort < 1 || s.ListenPort > 65535 {
		return errors.New("listen_port out of range")
	}
	for _, a := range s.ListenAddresses {
		ip, err := netip.ParseAddr(a)
		if err != nil {
			return fmt.Errorf("listen_addresses: invalid address %q", a)
		}
		s.Listen = append(s.Listen, ip)
	}
	if s.Interface == "" {
		s.Interface = "vx0"
	}
	if err := validateIfName(s.Interface); err != nil {
		return err
	}
	if s.EgressInterface != "" {
		if err := validateIfName(s.EgressInterface); err != nil {
			return err
		}
	}
	if len(s.Address) == 0 {
		return errors.New("address is required (e.g. [\"10.77.0.1/24\", \"fd77::1/64\"])")
	}
	if s.Addresses, err = parsePrefixes(s.Address, "address", false); err != nil {
		return err
	}
	if s.MTU == 0 {
		s.MTU = DefaultMTU
	}
	if s.MTU < 1280 || s.MTU > 9000 {
		return errors.New("mtu must be between 1280 and 9000")
	}
	switch s.NAT {
	case "":
		s.NAT = "masquerade"
	case "masquerade", "none":
	case "snat":
		if s.SNATIPv4 == "" && s.SNATIPv6 == "" {
			return errors.New("nat = \"snat\" requires snat_ipv4 and/or snat_ipv6")
		}
	default:
		return fmt.Errorf("nat: unknown mode %q", s.NAT)
	}
	if s.SNATIPv4 != "" {
		if s.SNAT4, err = netip.ParseAddr(s.SNATIPv4); err != nil || !s.SNAT4.Is4() {
			return errors.New("snat_ipv4: invalid IPv4 address")
		}
	}
	if s.SNATIPv6 != "" {
		if s.SNAT6, err = netip.ParseAddr(s.SNATIPv6); err != nil || !s.SNAT6.Is6() {
			return errors.New("snat_ipv6: invalid IPv6 address")
		}
	}
	switch s.Firewall {
	case "":
		s.Firewall = "auto"
	case "auto", "nftables", "iptables", "none":
	default:
		return fmt.Errorf("firewall: unknown backend %q", s.Firewall)
	}
	if s.User == "" {
		s.User = "nobody"
	}
	if s.ControlSocket == "" {
		s.ControlSocket = "/run/nover/server.sock"
	}
	if err := parseLogLevel(s.LogLevel); err != nil {
		return err
	}
	if err := validatePadding(s.PadMultiple, s.RandomPadding); err != nil {
		return err
	}
	if len(c.Peers) == 0 && c.Managed == nil {
		return errors.New("at least one [[peer]] (or a [managed] section) is required")
	}
	seenKeys := map[core.PublicKey]string{}
	seenNames := map[string]bool{}
	for i := range c.Peers {
		p := &c.Peers[i]
		if p.Name == "" {
			p.Name = "peer" + strconv.Itoa(i+1)
		}
		if seenNames[p.Name] {
			return fmt.Errorf("peer %q: duplicate name", p.Name)
		}
		seenNames[p.Name] = true
		if p.Key, err = core.ParsePublicKey(p.PublicKey); err != nil {
			return fmt.Errorf("peer %q: %w", p.Name, err)
		}
		if other, dup := seenKeys[p.Key]; dup {
			return fmt.Errorf("peer %q: same public key as %q", p.Name, other)
		}
		seenKeys[p.Key] = p.Name
		if len(p.AllowedIPs) == 0 {
			return fmt.Errorf("peer %q: allowed_ips is required", p.Name)
		}
		if p.Prefixes, err = parsePrefixes(p.AllowedIPs, "peer "+p.Name+" allowed_ips", true); err != nil {
			return err
		}
		if p.EgressIPv4 != "" {
			if p.Egress4, err = netip.ParseAddr(p.EgressIPv4); err != nil || !p.Egress4.Is4() {
				return fmt.Errorf("peer %q: invalid egress_ipv4", p.Name)
			}
		}
		if p.EgressIPv6 != "" {
			if p.Egress6, err = netip.ParseAddr(p.EgressIPv6); err != nil || !p.Egress6.Is6() {
				return fmt.Errorf("peer %q: invalid egress_ipv6", p.Name)
			}
		}
	}
	return nil
}

// LoadClient reads and validates a client config.
func LoadClient(path string) (*Client, error) {
	data, err := readSecretFile(path)
	if err != nil {
		return nil, err
	}
	defer clear(data)
	var c Client
	if err := decodeStrict(data, &c, path); err != nil {
		return nil, err
	}
	if c.PrivateKey, err = loadPrivateKey(c.Client.PrivateKey, c.Client.PrivateKeyFile, path); err != nil {
		return nil, fmt.Errorf("%s: %w", path, err)
	}
	c.Client.PrivateKey = ""
	if err := c.validate(); err != nil {
		return nil, fmt.Errorf("%s: %w", path, err)
	}
	return &c, nil
}

func (c *Client) validate() error {
	s := &c.Client
	var err error
	if len(s.Address) == 0 {
		return errors.New("address is required (e.g. [\"10.77.0.2/32\"])")
	}
	if s.Addresses, err = parsePrefixes(s.Address, "address", true); err != nil {
		return err
	}
	for _, d := range s.DNS {
		a, err := netip.ParseAddr(strings.TrimSpace(d))
		if err != nil {
			return fmt.Errorf("dns: invalid address %q", d)
		}
		s.DNSAddrs = append(s.DNSAddrs, a)
	}
	if s.MTU == 0 {
		s.MTU = DefaultMTU
	}
	if s.MTU < 1280 || s.MTU > 9000 {
		return errors.New("mtu must be between 1280 and 9000")
	}
	if err := validateIfName(s.Interface); err != nil {
		return err
	}
	if len(s.Routes) == 0 {
		s.Routes = []string{"0.0.0.0/0", "::/0"}
	}
	if s.RoutePfx, err = parsePrefixes(s.Routes, "routes", false); err != nil {
		return err
	}
	if s.FwMark == 0 {
		s.FwMark = DefaultMark
	}
	if s.RouteTable == 0 {
		s.RouteTable = DefaultTable
	}
	if err := parseLogLevel(s.LogLevel); err != nil {
		return err
	}
	if err := validatePadding(s.PadMultiple, s.RandomPadding); err != nil {
		return err
	}
	if c.Server.Key, err = core.ParsePublicKey(c.Server.PublicKey); err != nil {
		return fmt.Errorf("server: %w", err)
	}
	if c.Server.Endpoint == "" {
		return errors.New("server.endpoint is required (host:port)")
	}
	if _, _, err := net.SplitHostPort(c.Server.Endpoint); err != nil {
		return fmt.Errorf("server.endpoint: %w", err)
	}
	if c.Server.Keepalive != nil && (*c.Server.Keepalive < 0 || *c.Server.Keepalive > 3600) {
		return errors.New("server.keepalive must be between 0 and 3600 seconds")
	}
	return nil
}

// ResolveEndpoint resolves the server endpoint (host:port) to an address,
// preferring IPv4 when both families resolve.
func (c *Client) ResolveEndpoint() (netip.AddrPort, error) {
	host, port, err := net.SplitHostPort(c.Server.Endpoint)
	if err != nil {
		return netip.AddrPort{}, err
	}
	pn, err := strconv.ParseUint(port, 10, 16)
	if err != nil || pn == 0 {
		return netip.AddrPort{}, fmt.Errorf("endpoint: invalid port %q", port)
	}
	if a, err := netip.ParseAddr(host); err == nil {
		return netip.AddrPortFrom(a.Unmap(), uint16(pn)), nil
	}
	addrs, err := net.LookupHost(host)
	if err != nil {
		return netip.AddrPort{}, fmt.Errorf("resolve %s: %w", host, err)
	}
	var best netip.Addr
	for _, s := range addrs {
		a, err := netip.ParseAddr(s)
		if err != nil {
			continue
		}
		a = a.Unmap()
		if !best.IsValid() || (a.Is4() && !best.Is4()) {
			best = a
		}
	}
	if !best.IsValid() {
		return netip.AddrPort{}, fmt.Errorf("resolve %s: no usable address", host)
	}
	return netip.AddrPortFrom(best, uint16(pn)), nil
}
