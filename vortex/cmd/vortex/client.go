package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"os/signal"
	"runtime"
	"syscall"
	"time"

	"github.com/noname0101-main/Claude-Code/vortex/internal/config"
	"github.com/noname0101-main/Claude-Code/vortex/internal/control"
	"github.com/noname0101-main/Claude-Code/vortex/internal/core"
	"github.com/noname0101-main/Claude-Code/vortex/internal/netcfg"
	"github.com/noname0101-main/Claude-Code/vortex/internal/tunnel"
	"github.com/noname0101-main/Claude-Code/vortex/internal/udp"
)

const (
	refreshInterval = 5 * time.Second
	// reresolveAfter: re-resolve a hostname endpoint when no handshake
	// succeeded for this long (dynamic DNS, server moved).
	reresolveAfter = 2 * time.Minute
)

func cmdUp(args []string) error {
	fs := newFlagSet("up", "[-c FILE | FILE]")
	cfgPath := fs.String("c", defaultClientConfig(), "client config `file`")
	if err := parseFlags(fs, args); err != nil {
		return err
	}
	if fs.NArg() == 1 {
		*cfgPath = fs.Arg(0)
	} else if fs.NArg() > 1 {
		fs.Usage()
		return errUsage
	}
	if err := requireAdmin(); err != nil {
		return err
	}
	cfg, err := config.LoadClient(*cfgPath)
	if err != nil {
		return err
	}
	defer cfg.PrivateKey.Zero()
	log := newLogger(cfg.Client.LogLevel)
	ep, err := cfg.ResolveEndpoint()
	if err != nil {
		return err
	}
	ifname := cfg.Client.Interface
	if ifname == "" {
		ifname = defaultInterface
	}
	sockPath := cfg.Client.ControlSocket
	if sockPath == "" {
		sockPath = defaultClientSocket()
	}

	// Claim the control socket first: it detects a running instance before
	// anything touches the network.
	ln, err := control.Listen(sockPath)
	if err != nil {
		return err
	}
	var (
		srv  *control.Server
		tdev *tunnel.Device
		bind *udp.Bind
		nc   netcfg.Client
		ncUp bool
		dev  *core.Device
	)
	defer func() {
		// Network state first (routes, DNS, kill switch), then the device
		// (which owns the TUN interface and sockets), then the socket.
		if ncUp {
			if err := nc.Down(); err != nil {
				log.Warn("network teardown incomplete; run \"vortex cleanup\"", "err", err)
			}
		}
		if dev != nil {
			dev.Close()
		} else {
			if bind != nil {
				bind.Close()
			}
			if tdev != nil {
				tdev.Close()
			}
		}
		if srv != nil {
			srv.Close()
		} else {
			ln.Close()
		}
	}()

	if tdev, err = tunnel.Create(ifname, cfg.Client.MTU); err != nil {
		return fmt.Errorf("create tunnel interface: %w", err)
	}
	autoMTU := cfg.AutoMTUEnabled()
	bopts := udp.Options{DisablePMTUD: autoMTU}
	if runtime.GOOS == "linux" {
		bopts.Mark = uint32(cfg.Client.FwMark)
	}
	if bind, err = udp.Open(bopts); err != nil {
		return err
	}
	nc, err = netcfg.NewClient(netcfg.ClientSetup{
		Interface:  tdev.Name(),
		Addresses:  cfg.Client.Addresses,
		MTU:        cfg.Client.MTU,
		Routes:     cfg.Client.RoutePfx,
		DNS:        cfg.Client.DNSAddrs,
		Endpoint:   ep,
		FwMark:     uint32(cfg.Client.FwMark),
		Table:      cfg.Client.RouteTable,
		KillSwitch: cfg.Client.KillSwitch,
		AllowLAN:   cfg.AllowLANEnabled(),
		Log:        log,
	})
	if err != nil {
		return err
	}
	if err := nc.Up(); err != nil {
		return fmt.Errorf("configure network: %w", err)
	}
	ncUp = true

	dev, err = core.NewDevice(core.Config{
		Role:           core.RoleClient,
		PrivateKey:     cfg.PrivateKey,
		TUN:            tdev,
		Bind:           bind,
		Logger:         log,
		MTU:            cfg.Client.MTU,
		PadMultiple:    cfg.PadMultiple(),
		RandomPadding:  cfg.Client.RandomPadding,
		LargeRxBuffers: tdev.Offloads(),
		AutoMTU:        autoMTU,
		MinMTU:         1280,
		MaxMTU:         cfg.Client.MTU,
		SetMTU:         nc.SetMTU,
	})
	cfg.PrivateKey.Zero()
	if err != nil {
		dev = nil
		return err
	}
	peer, err := dev.AddPeer(core.PeerConfig{
		Name:                "server",
		PublicKey:           cfg.Server.Key,
		Endpoint:            ep,
		PersistentKeepalive: cfg.KeepaliveDuration(),
	})
	if err != nil {
		return err
	}
	if err := dev.Start(); err != nil {
		return err
	}
	started := time.Now()
	stop := make(chan struct{})
	srv = control.Serve(ln, control.Handler{
		Interface: tdev.Name(),
		Started:   started,
		Status:    dev.Status,
		Down:      func() { close(stop) },
		Extra: func() any {
			return map[string]any{"kill_switch": cfg.Client.KillSwitch, "dns": cfg.Client.DNS}
		},
	}, log)
	log.Info("vortex client up", "interface", tdev.Name(), "server", ep.String(),
		"kill_switch", cfg.Client.KillSwitch, "auto_mtu", autoMTU)

	sigs := make(chan os.Signal, 1)
	signal.Notify(sigs, os.Interrupt, syscall.SIGTERM)
	defer signal.Stop(sigs)
	tick := time.NewTicker(refreshInterval)
	defer tick.Stop()
	lastResolve := time.Now()
	for {
		select {
		case s := <-sigs:
			log.Info("shutting down", "signal", s.String())
			return nil
		case <-stop:
			return nil
		case <-tick.C:
			if changed, err := nc.Refresh(); err != nil {
				log.Warn("network refresh", "err", err)
			} else if changed {
				dev.NetworkChanged()
			}
			if time.Since(lastResolve) > reresolveAfter && handshakeStale(dev, started) {
				lastResolve = time.Now()
				if nep, err := cfg.ResolveEndpoint(); err == nil && nep != ep {
					log.Info("server address changed", "old", ep.String(), "new", nep.String())
					ep = nep
					if err := nc.SetEndpoint(ep); err != nil {
						log.Warn("update endpoint route", "err", err)
					}
					peer.SetEndpoint(ep)
				}
			}
		}
	}
}

// handshakeStale reports whether the client has had no handshake for
// reresolveAfter.
func handshakeStale(dev *core.Device, started time.Time) bool {
	st := dev.Status()
	if len(st.Peers) == 0 {
		return false
	}
	last := st.Peers[0].LastHandshake
	if last.IsZero() {
		last = started
	}
	return time.Since(last) > reresolveAfter
}

func cmdDown(args []string) error {
	fs := newFlagSet("down", "[-socket PATH]")
	sock := fs.String("socket", defaultClientSocket(), "control socket `path`")
	if err := parseFlags(fs, args); err != nil {
		return err
	}
	if _, err := control.Call(*sock, "down"); err != nil {
		if errors.Is(err, os.ErrNotExist) || errors.Is(err, syscall.ECONNREFUSED) || errors.Is(err, os.ErrPermission) {
			return fmt.Errorf("cannot reach a running client at %s (%v); if it crashed, run \"vortex cleanup\"", *sock, err)
		}
		return err
	}
	deadline := time.Now().Add(15 * time.Second)
	for time.Now().Before(deadline) {
		if _, err := os.Stat(*sock); errors.Is(err, os.ErrNotExist) {
			fmt.Println("disconnected")
			return nil
		}
		time.Sleep(100 * time.Millisecond)
	}
	return errors.New("client did not stop within 15s")
}

func cmdStatus(args []string) error {
	fs := newFlagSet("status", "[-json] [-socket PATH]")
	asJSON := fs.Bool("json", false, "print raw JSON")
	sock := fs.String("socket", "", "control socket `path` (default: client, then server)")
	if err := parseFlags(fs, args); err != nil {
		return err
	}
	paths := []string{*sock}
	if *sock == "" {
		paths = []string{defaultClientSocket(), defaultServerSocket}
	}
	var resp *control.Response
	var err error
	for _, p := range paths {
		if resp, err = control.Call(p, "status"); err == nil {
			break
		}
	}
	if err != nil {
		if errors.Is(err, os.ErrPermission) {
			return errors.New("permission denied: run as root/Administrator")
		}
		return fmt.Errorf("vortex is not running (%v)", err)
	}
	if *asJSON {
		enc := json.NewEncoder(os.Stdout)
		enc.SetIndent("", "  ")
		return enc.Encode(resp)
	}
	printStatus(resp)
	return nil
}

func printStatus(r *control.Response) {
	st := r.Status
	fmt.Printf("interface: %s (%s)\n", r.Interface, st.Role)
	fmt.Printf("  public key: %s\n", st.PublicKey)
	fmt.Printf("  mtu: %d\n", st.MTU)
	if !r.Started.IsZero() {
		fmt.Printf("  up for: %s\n", time.Since(r.Started).Round(time.Second))
	}
	if st.UnderLoad {
		fmt.Println("  handshake load: HIGH (cookie challenges active)")
	}
	if m, ok := r.Extra.(map[string]any); ok {
		if ks, ok := m["kill_switch"].(bool); ok {
			fmt.Printf("  kill switch: %s\n", onOff(ks))
		}
	}
	for _, p := range st.Peers {
		state := "waiting for handshake"
		if p.Connected {
			state = "connected"
		} else if !p.LastHandshake.IsZero() {
			state = "not responding"
		}
		fmt.Printf("\npeer: %s (%s): %s\n", p.Name, p.PublicKey, state)
		if p.Endpoint != "" {
			fmt.Printf("  endpoint: %s\n", p.Endpoint)
		}
		if len(p.AllowedIPs) > 0 {
			fmt.Printf("  allowed ips: %v\n", p.AllowedIPs)
		}
		if !p.LastHandshake.IsZero() {
			fmt.Printf("  latest handshake: %s ago\n", time.Since(p.LastHandshake).Round(time.Second))
		}
		fmt.Printf("  transfer: %s received (%d pkts), %s sent (%d pkts)", human(p.RxBytes), p.RxPackets, human(p.TxBytes), p.TxPackets)
		if p.Dropped > 0 {
			fmt.Printf(", %d dropped", p.Dropped)
		}
		fmt.Println()
	}
}

func onOff(b bool) string {
	if b {
		return "on"
	}
	return "off"
}

func human(n uint64) string {
	const unit = 1024
	if n < unit {
		return fmt.Sprintf("%d B", n)
	}
	div, exp := uint64(unit), 0
	for m := n / unit; m >= unit; m /= unit {
		div *= unit
		exp++
	}
	return fmt.Sprintf("%.2f %ciB", float64(n)/float64(div), "KMGTPE"[exp])
}

func cmdCleanup(args []string) error {
	fs := newFlagSet("cleanup", "[-server] [-table N]")
	server := fs.Bool("server", false, "remove leftover server NAT/firewall rules instead")
	table := fs.Int("table", config.DefaultTable, "client policy routing table (Linux)")
	verbose := fs.Bool("v", false, "log every command")
	if err := parseFlags(fs, args); err != nil {
		return err
	}
	if err := requireAdmin(); err != nil {
		return err
	}
	level := "info"
	if *verbose {
		level = "debug"
	}
	log := newLogger(level)
	if *server {
		return cleanupServer(log)
	}
	for _, p := range []string{defaultClientSocket()} {
		if _, err := control.Call(p, "status"); err == nil {
			return errors.New("a client is running; use \"vortex down\"")
		}
	}
	if err := netcfg.CleanupClient(*table, log); err != nil {
		return err
	}
	fmt.Println("client network state cleaned up")
	return nil
}
