package daemon

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/netip"
	"runtime"
	"strconv"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/config"
	"github.com/noname0101-main/Claude-Code/nover/internal/core"
	"github.com/noname0101-main/Claude-Code/nover/internal/netcfg"
	"github.com/noname0101-main/Claude-Code/nover/internal/tunnel"
	"github.com/noname0101-main/Claude-Code/nover/internal/udp"
)

// SessionConfig is everything needed to bring a tunnel up.
type SessionConfig struct {
	Interface  string
	Endpoint   netip.AddrPort
	ServerKey  core.PublicKey
	Private    core.PrivateKey
	Addresses  []netip.Prefix
	Routes     []netip.Prefix
	DNS        []netip.Addr
	MTU        int
	Keepalive  time.Duration
	KillSwitch bool
	AllowLAN   bool
	SplitApps  []string // programs and folders that bypass the tunnel
	Log        *slog.Logger
}

// Session is a running tunnel with its OS network configuration.
type Session interface {
	// Snapshot reports whether traffic is flowing and the counters.
	Snapshot() SessionStats
	// Maintain re-checks the underlay network; call it every few seconds.
	Maintain()
	// KillSwitch reports whether the kill switch is engaged.
	KillSwitch() bool
	// SplitApps is the number of programs and folders that bypass the
	// tunnel in this session.
	SplitApps() int
	// Close tears everything down (routes, DNS, kill switch, interface).
	Close() error
}

// SessionStats is a snapshot of a session.
type SessionStats struct {
	Connected     bool
	LastHandshake time.Time
	RxBytes       uint64
	TxBytes       uint64
}

// OpenSession brings up a real tunnel on this computer.
func OpenSession(c SessionConfig) (Session, error) {
	s := &osSession{cfg: c, log: c.Log}
	ok := false
	defer func() {
		if !ok {
			s.Close()
		}
	}()
	var err error
	if s.tdev, err = tunnel.Create(c.Interface, c.MTU); err != nil {
		return nil, fmt.Errorf("create the tunnel interface: %w", err)
	}
	var tun core.TUN = s.tdev
	if len(c.SplitApps) > 0 {
		if s.split, s.permit, err = openSplit(c, s.tdev); err != nil {
			return nil, fmt.Errorf("split tunnelling: %w", err)
		}
		tun = s.split
	}
	bopts := udp.Options{DisablePMTUD: true}
	if runtime.GOOS == "linux" {
		bopts.Mark = config.DefaultMark
	}
	if s.bind, err = udp.Open(bopts); err != nil {
		return nil, err
	}
	s.nc, err = netcfg.NewClient(netcfg.ClientSetup{
		Interface: s.tdev.Name(), Addresses: c.Addresses, MTU: c.MTU, Routes: c.Routes, DNS: c.DNS,
		Endpoint: c.Endpoint, FwMark: config.DefaultMark, Table: config.DefaultTable,
		KillSwitch: c.KillSwitch, AllowLAN: c.AllowLAN, Log: c.Log,
	})
	if err != nil {
		return nil, err
	}
	if err := s.nc.Up(); err != nil {
		return nil, fmt.Errorf("configure the network: %w", err)
	}
	s.ncUp = true
	s.dev, err = core.NewDevice(core.Config{
		Role: core.RoleClient, PrivateKey: c.Private, TUN: tun, Bind: s.bind, Logger: c.Log,
		MTU: c.MTU, PadMultiple: config.DefaultPadMultple, AutoMTU: true, MinMTU: 1280, MaxMTU: c.MTU,
		SetMTU: s.nc.SetMTU,
	})
	if err != nil {
		s.dev = nil
		return nil, err
	}
	if _, err := s.dev.AddPeer(core.PeerConfig{Name: "server", PublicKey: c.ServerKey, Endpoint: c.Endpoint,
		PersistentKeepalive: c.Keepalive}); err != nil {
		return nil, err
	}
	if err := s.dev.Start(); err != nil {
		return nil, err
	}
	ok = true
	return s, nil
}

type osSession struct {
	cfg  SessionConfig
	log  *slog.Logger
	tdev *tunnel.Device
	bind *udp.Bind
	nc   netcfg.Client
	ncUp bool
	dev  *core.Device
	// With split tunnelling: the device between tdev and the engine, and
	// the firewall exception for its connections.
	split  core.TUN
	permit io.Closer
}

func (s *osSession) Snapshot() SessionStats {
	st := s.dev.Status()
	if len(st.Peers) == 0 {
		return SessionStats{}
	}
	p := st.Peers[0]
	return SessionStats{Connected: p.Connected, LastHandshake: p.LastHandshake, RxBytes: p.RxBytes, TxBytes: p.TxBytes}
}

func (s *osSession) Maintain() {
	if changed, err := s.nc.Refresh(); err != nil {
		s.log.Warn("network refresh", "err", err)
	} else if changed {
		s.dev.NetworkChanged()
	}
}

func (s *osSession) KillSwitch() bool { return s.ncUp && s.cfg.KillSwitch }

func (s *osSession) SplitApps() int {
	if s.split == nil {
		return 0
	}
	return len(s.cfg.SplitApps)
}

func (s *osSession) Close() error {
	var first error
	if s.permit != nil {
		// First, so nothing of noverd's passes the firewall once the
		// session ends.
		if err := s.permit.Close(); err != nil {
			s.log.Warn("split tunnel: firewall exception", "err", err)
		}
		s.permit = nil
	}
	if s.ncUp {
		if err := s.nc.Down(); err != nil {
			first = err
			s.log.Warn("network teardown incomplete", "err", err)
		}
		s.ncUp = false
	}
	if s.dev != nil {
		s.dev.Close()
		s.dev = nil
	} else {
		if s.bind != nil {
			s.bind.Close()
		}
		if s.split != nil {
			s.split.Close() // closes tdev too
		} else if s.tdev != nil {
			s.tdev.Close()
		}
	}
	s.bind, s.tdev, s.split = nil, nil, nil
	return first
}

// sessionConfigFrom builds a SessionConfig from an API TunnelConfig.
func sessionConfigFrom(tc TunnelConfig, ep netip.AddrPort, priv core.PrivateKey, set Settings, ifname string, log *slog.Logger) (SessionConfig, error) {
	key, err := core.ParsePublicKey(tc.Server.PublicKey)
	if err != nil || !key.Usable() {
		return SessionConfig{}, errors.New("the server's public key is invalid")
	}
	c := SessionConfig{Interface: ifname, Endpoint: ep, ServerKey: key, Private: priv, MTU: tc.MTU,
		Keepalive: time.Duration(tc.Keepalive) * time.Second, KillSwitch: set.KillSwitch, AllowLAN: set.AllowLAN, Log: log}
	if splitSupported {
		c.SplitApps = append([]string(nil), set.SplitApps...)
	}
	if c.MTU < 1280 || c.MTU > 1500 {
		c.MTU = config.DefaultMTU
	}
	if c.Keepalive <= 0 || c.Keepalive > 120*time.Second {
		c.Keepalive = config.DefaultKeepalive * time.Second
	}
	for _, a := range tc.Addresses {
		p, err := netip.ParsePrefix(a)
		if err != nil {
			return SessionConfig{}, fmt.Errorf("invalid tunnel address %q", a)
		}
		c.Addresses = append(c.Addresses, p)
	}
	if len(c.Addresses) == 0 {
		return SessionConfig{}, errors.New("the tunnel configuration has no address")
	}
	// Always route both families into the tunnel so IPv6 cannot leak,
	// whatever the server sent.
	c.Routes = []netip.Prefix{netip.MustParsePrefix("0.0.0.0/0"), netip.MustParsePrefix("::/0")}
	dns := tc.DNS
	if set.DNS == "custom" && len(set.CustomDNS) > 0 {
		dns = set.CustomDNS
	}
	for _, d := range dns {
		a, err := netip.ParseAddr(d)
		if err != nil {
			return SessionConfig{}, fmt.Errorf("invalid DNS server %q", d)
		}
		c.DNS = append(c.DNS, a)
	}
	return c, nil
}

// resolveEndpoint resolves host:port, preferring IPv4.
func resolveEndpoint(ctx context.Context, s string) (netip.AddrPort, error) {
	if ap, err := netip.ParseAddrPort(s); err == nil {
		return ap, nil
	}
	host, port, err := net.SplitHostPort(s)
	if err != nil {
		return netip.AddrPort{}, fmt.Errorf("invalid server endpoint %q", s)
	}
	p, err := strconv.ParseUint(port, 10, 16)
	if err != nil {
		return netip.AddrPort{}, fmt.Errorf("invalid server endpoint %q", s)
	}
	ctx, cancel := context.WithTimeout(ctx, 10*time.Second)
	defer cancel()
	addrs, err := net.DefaultResolver.LookupNetIP(ctx, "ip", host)
	if err != nil || len(addrs) == 0 {
		return netip.AddrPort{}, fmt.Errorf("cannot resolve %s", host)
	}
	best := addrs[0]
	for _, a := range addrs {
		if a.Unmap().Is4() {
			best = a
			break
		}
	}
	return netip.AddrPortFrom(best.Unmap(), uint16(p)), nil
}

// CheckThroughTunnel performs the connection check. It uses a fresh
// connection without proxies so the request takes the system route, which
// is the tunnel once the session is up.
func CheckThroughTunnel(ctx context.Context, url string) (CheckResult, error) {
	tr := &http.Transport{Proxy: nil, DisableKeepAlives: true, ForceAttemptHTTP2: false,
		TLSHandshakeTimeout: 8 * time.Second, ResponseHeaderTimeout: 8 * time.Second}
	defer tr.CloseIdleConnections()
	hc := &http.Client{Transport: tr, Timeout: 10 * time.Second}
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, url, nil)
	if err != nil {
		return CheckResult{}, err
	}
	res, err := hc.Do(req)
	if err != nil {
		return CheckResult{}, err
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return CheckResult{}, fmt.Errorf("connection check answered %s", res.Status)
	}
	var r CheckResult
	if err := json.NewDecoder(io.LimitReader(res.Body, 4096)).Decode(&r); err != nil {
		return CheckResult{}, err
	}
	return r, nil
}
