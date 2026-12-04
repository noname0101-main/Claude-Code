//go:build linux

package main

import (
	"context"
	"crypto/tls"
	"crypto/x509"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net"
	"net/http"
	"net/netip"
	"os"
	"os/exec"
	"os/signal"
	"os/user"
	"runtime"
	"strconv"
	"syscall"
	"time"

	"golang.org/x/sys/unix"

	"github.com/noname0101-main/Claude-Code/nover/internal/config"
	"github.com/noname0101-main/Claude-Code/nover/internal/control"
	"github.com/noname0101-main/Claude-Code/nover/internal/core"
	"github.com/noname0101-main/Claude-Code/nover/internal/netcfg"
	"github.com/noname0101-main/Claude-Code/nover/internal/node"
	"github.com/noname0101-main/Claude-Code/nover/internal/tunnel"
	"github.com/noname0101-main/Claude-Code/nover/internal/udp"
)

// Privilege separation: the root parent creates the TUN interface, the UDP
// sockets, the NAT/firewall rules and the control socket, then re-executes
// itself as an unprivileged user ("worker") that runs the packet engine
// with no capabilities and no_new_privs. The worker inherits the open file
// descriptors and receives the private key and peer list over a pipe (it
// cannot read the 0600 config file). When the worker exits, the parent
// removes the NAT/firewall rules and exits too.

const workerCmd = "__server-worker"

// File descriptors inherited by the worker.
const (
	fdConfig  = 3
	fdTUN     = 4
	fdControl = 5
	fdUDP     = 6
)

type workerConfig struct {
	Managed       *workerManaged `json:"managed,omitempty"`
	Interface     string         `json:"interface"`
	MTU           int            `json:"mtu"`
	PadMultiple   int            `json:"pad_multiple"`
	RandomPadding int            `json:"random_padding"`
	LogLevel      string         `json:"log_level"`
	HideEndpoints bool           `json:"hide_endpoints"`
	Started       time.Time      `json:"started"`
	NumUDP        int            `json:"num_udp"`
	Peers         []workerPeer   `json:"peers"`
}

// workerManaged carries the [managed] settings (the node token is read by
// the root parent; the worker cannot read the 0600 file).
type workerManaged struct {
	APIURL            string   `json:"api_url"`
	Token             string   `json:"token"`
	Pools             []string `json:"pools"`
	SyncInterval      int      `json:"sync_interval"`
	HeartbeatInterval int      `json:"heartbeat_interval"`
	CAPEM             []byte   `json:"ca_pem,omitempty"`
}

type workerPeer struct {
	Name       string   `json:"name"`
	PublicKey  string   `json:"public_key"`
	AllowedIPs []string `json:"allowed_ips"`
}

func cmdServer(args []string) error {
	fs := newFlagSet("server", "[-c FILE]")
	cfgPath := fs.String("c", "/etc/nover/server.toml", "server config `file`")
	noDrop := fs.Bool("no-drop", false, "run the packet engine as root (debugging only)")
	if err := parseFlags(fs, args); err != nil {
		return err
	}
	if fs.NArg() == 1 {
		*cfgPath = fs.Arg(0)
	}
	if err := requireAdmin(); err != nil {
		return err
	}
	cfg, err := config.LoadServer(*cfgPath)
	if err != nil {
		return err
	}
	defer cfg.PrivateKey.Zero()
	s := &cfg.Server
	log := newLogger(s.LogLevel)

	// Resolve the unprivileged user before touching anything.
	var cred *syscall.Credential
	if !*noDrop && s.User != "root" {
		u, err := user.Lookup(s.User)
		if err != nil {
			return fmt.Errorf("user %q: %w", s.User, err)
		}
		uid, err1 := strconv.ParseUint(u.Uid, 10, 32)
		gid, err2 := strconv.ParseUint(u.Gid, 10, 32)
		if err1 != nil || err2 != nil {
			return fmt.Errorf("user %q: bad uid/gid", s.User)
		}
		if uid == 0 || gid == 0 {
			return fmt.Errorf("user %q has uid/gid 0; use an unprivileged user (or user = \"root\" to disable privilege separation)", s.User)
		}
		cred = &syscall.Credential{Uid: uint32(uid), Gid: uint32(gid), Groups: []uint32{}}
	} else {
		log.Warn("privilege separation disabled: the packet engine runs as root")
	}

	// The control socket doubles as the single-instance lock: claim it
	// before changing any network state.
	ln, err := control.Listen(s.ControlSocket)
	if err != nil {
		return err
	}
	lnOwned := true
	defer func() {
		if lnOwned {
			ln.Close()
		}
		os.Remove(s.ControlSocket)
	}()

	tdev, err := tunnel.Create(s.Interface, s.MTU)
	if err != nil {
		return fmt.Errorf("create tunnel interface %s: %w", s.Interface, err)
	}
	defer tdev.Close()
	bind, err := udp.Open(udp.Options{Port: uint16(s.ListenPort), ListenAddrs: s.Listen})
	if err != nil {
		return err
	}
	bindOwned := true
	defer func() {
		if bindOwned {
			bind.Close()
		}
	}()

	wc := workerConfig{
		Interface:     tdev.Name(),
		MTU:           s.MTU,
		PadMultiple:   cfg.PadMultiple(),
		RandomPadding: s.RandomPadding,
		LogLevel:      s.LogLevel,
		HideEndpoints: cfg.Managed != nil,
		Started:       time.Now(),
	}
	if s.LogPeerAddresses != nil {
		wc.HideEndpoints = !*s.LogPeerAddresses
	}
	if m := cfg.Managed; m != nil {
		wm := &workerManaged{APIURL: m.APIURL, Token: m.Token, SyncInterval: m.SyncInterval,
			HeartbeatInterval: m.HeartbeatInterval, CAPEM: m.CAPEM}
		for _, a := range s.Addresses {
			wm.Pools = append(wm.Pools, a.Masked().String())
		}
		wc.Managed = wm
	}
	var pn []netcfg.PeerNet
	for _, p := range cfg.Peers {
		wc.Peers = append(wc.Peers, workerPeer{Name: p.Name, PublicKey: p.Key.String(), AllowedIPs: p.AllowedIPs})
		pn = append(pn, netcfg.PeerNet{Name: p.Name, Prefixes: p.Prefixes, Egress4: p.Egress4, Egress6: p.Egress6})
	}
	ns, err := netcfg.NewServer(netcfg.ServerSetup{
		Interface:       tdev.Name(),
		Addresses:       s.Addresses,
		MTU:             s.MTU,
		Egress:          s.EgressInterface,
		NAT:             s.NAT,
		SNAT4:           s.SNAT4,
		SNAT6:           s.SNAT6,
		Firewall:        s.Firewall,
		AllowPeerToPeer: s.AllowPeerToPeer,
		Peers:           pn,
		Log:             log,
	})
	if err != nil {
		return err
	}
	if err := ns.Up(); err != nil {
		return fmt.Errorf("configure network: %w", err)
	}
	defer func() {
		if err := ns.Down(); err != nil {
			log.Warn("network teardown incomplete; run \"nover cleanup -server\"", "err", err)
		} else {
			log.Info("network configuration removed")
		}
	}()
	log.Info("nover server listening", "port", bind.LocalPort(), "interface", tdev.Name(), "peers", len(cfg.Peers),
		"managed", cfg.Managed != nil)

	if cred == nil {
		lnOwned, bindOwned = false, false
		return runServerEngine(log, &cfg.PrivateKey, tdev, bind, ln, wc, true)
	}
	lnOwned, bindOwned = false, false
	return superviseWorker(log, &cfg.PrivateKey, s.User, cred, tdev, bind, ln, wc)
}

func superviseWorker(log *slog.Logger, priv *core.PrivateKey, userName string, cred *syscall.Credential,
	tdev *tunnel.Device, bind *udp.Bind, ln net.Listener, wc workerConfig) error {
	// Pdeathsig is delivered when the *thread* that started the child
	// exits; pin this goroutine to its thread for the child's lifetime.
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()

	ul, ok := ln.(*net.UnixListener)
	if !ok {
		ln.Close()
		bind.Close()
		return errors.New("control listener is not a unix socket")
	}
	lnFile, err := ul.File()
	ul.SetUnlinkOnClose(false) // the child keeps serving on this path
	ul.Close()
	if err != nil {
		bind.Close()
		return err
	}
	defer lnFile.Close()
	udpFiles, err := bind.Files()
	bind.Close()
	if err != nil {
		return err
	}
	defer func() {
		for _, f := range udpFiles {
			f.Close()
		}
	}()
	wc.NumUDP = len(udpFiles)
	pr, pw, err := os.Pipe()
	if err != nil {
		return err
	}
	defer pw.Close()

	cmd := exec.Command("/proc/self/exe", workerCmd)
	cmd.Args[0] = "nover"
	cmd.ExtraFiles = append([]*os.File{pr, tdev.File(), lnFile}, udpFiles...)
	cmd.Stdout, cmd.Stderr = os.Stdout, os.Stderr
	cmd.Env = []string{"PATH=/usr/sbin:/usr/bin:/sbin:/bin"}
	cmd.Dir = "/"
	cmd.SysProcAttr = &syscall.SysProcAttr{Credential: cred, Pdeathsig: syscall.SIGKILL}
	sigs := make(chan os.Signal, 2)
	signal.Notify(sigs, os.Interrupt, syscall.SIGTERM, syscall.SIGHUP)
	defer signal.Stop(sigs)
	if err := cmd.Start(); err != nil {
		pr.Close()
		return fmt.Errorf("start packet engine as %q (is the nover binary readable and executable by that user?): %w", userName, err)
	}
	pr.Close()
	for _, f := range udpFiles {
		f.Close()
	}
	udpFiles = nil

	js, err := json.Marshal(wc)
	if err != nil {
		cmd.Process.Kill()
		cmd.Wait()
		return err
	}
	payload := make([]byte, core.KeySize+len(js))
	copy(payload, priv[:])
	copy(payload[core.KeySize:], js)
	_, werr := pw.Write(payload)
	clear(payload)
	priv.Zero()
	pw.Close()
	if werr != nil {
		cmd.Process.Kill()
		cmd.Wait()
		return fmt.Errorf("send configuration to packet engine: %w", werr)
	}
	log.Info("packet engine started", "pid", cmd.Process.Pid, "user", userName)

	done := make(chan error, 1)
	go func() { done <- cmd.Wait() }()
	var kill <-chan time.Time
	stopping := false
	for {
		select {
		case sig := <-sigs:
			if sig == syscall.SIGHUP {
				log.Info("SIGHUP ignored: restart the service to apply configuration changes")
				continue
			}
			if !stopping {
				log.Info("shutting down", "signal", sig.String())
				stopping = true
				_ = cmd.Process.Signal(syscall.SIGTERM)
				kill = time.After(10 * time.Second)
			}
		case <-kill:
			log.Warn("packet engine did not stop; killing it")
			_ = cmd.Process.Kill()
		case err := <-done:
			if stopping {
				return nil
			}
			if err == nil {
				return errors.New("packet engine exited unexpectedly")
			}
			return fmt.Errorf("packet engine failed: %w", err)
		}
	}
}

func cmdServerWorker([]string) error {
	// Nothing in the worker may ever regain privileges.
	if err := unix.Prctl(unix.PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0); err != nil {
		return fmt.Errorf("no_new_privs: %w", err)
	}
	if os.Geteuid() == 0 {
		return errors.New("the packet engine must not run as root")
	}
	cf := os.NewFile(fdConfig, "config")
	if cf == nil {
		return errors.New("worker: missing configuration pipe (this command is internal)")
	}
	data, err := io.ReadAll(io.LimitReader(cf, 1<<22))
	cf.Close()
	if err != nil {
		return err
	}
	if len(data) <= core.KeySize {
		return errors.New("worker: truncated configuration")
	}
	var priv core.PrivateKey
	copy(priv[:], data[:core.KeySize])
	clear(data[:core.KeySize])
	var wc workerConfig
	if err := json.Unmarshal(data[core.KeySize:], &wc); err != nil {
		priv.Zero()
		return fmt.Errorf("worker: configuration: %w", err)
	}
	log := newLogger(wc.LogLevel)
	tdev, err := tunnel.FromFD(fdTUN)
	if err != nil {
		priv.Zero()
		return fmt.Errorf("worker: tun: %w", err)
	}
	lf := os.NewFile(fdControl, "control")
	ln, err := net.FileListener(lf)
	lf.Close()
	if err != nil {
		priv.Zero()
		tdev.Close()
		return fmt.Errorf("worker: control socket: %w", err)
	}
	var files []*os.File
	for i := range wc.NumUDP {
		files = append(files, os.NewFile(uintptr(fdUDP+i), "udp"))
	}
	bind, err := udp.FromFiles(files, udp.Options{})
	if err != nil {
		priv.Zero()
		tdev.Close()
		ln.Close()
		return fmt.Errorf("worker: udp: %w", err)
	}
	return runServerEngine(log, &priv, tdev, bind, ln, wc, false)
}

// runServerEngine runs the packet engine until SIGINT/SIGTERM. It takes
// ownership of tdev, bind and ln, and zeroes *priv.
func runServerEngine(log *slog.Logger, priv *core.PrivateKey, tdev *tunnel.Device, bind *udp.Bind,
	ln net.Listener, wc workerConfig, unlinkSocket bool) error {
	sigs := make(chan os.Signal, 1)
	signal.Notify(sigs, os.Interrupt, syscall.SIGTERM)
	defer signal.Stop(sigs)
	if ul, ok := ln.(*net.UnixListener); ok {
		ul.SetUnlinkOnClose(unlinkSocket)
	}
	dev, err := core.NewDevice(core.Config{
		Role:          core.RoleServer,
		PrivateKey:    *priv,
		TUN:           tdev,
		Bind:          bind,
		Logger:        log,
		MTU:           wc.MTU,
		PadMultiple:   wc.PadMultiple,
		RandomPadding: wc.RandomPadding,
		HideEndpoints: wc.HideEndpoints,
	})
	priv.Zero()
	if err != nil {
		tdev.Close()
		bind.Close()
		ln.Close()
		return err
	}
	defer dev.Close()
	var static []core.PeerConfig
	for _, p := range wc.Peers {
		key, err := core.ParsePublicKey(p.PublicKey)
		if err != nil {
			ln.Close()
			return fmt.Errorf("peer %q: %w", p.Name, err)
		}
		var pfx []netip.Prefix
		for _, s := range p.AllowedIPs {
			pp, err := netip.ParsePrefix(s)
			if err != nil {
				if a, err2 := netip.ParseAddr(s); err2 == nil {
					pp = netip.PrefixFrom(a, a.BitLen())
				} else {
					ln.Close()
					return fmt.Errorf("peer %q: %w", p.Name, err)
				}
			}
			pfx = append(pfx, pp)
		}
		pc := core.PeerConfig{Name: p.Name, PublicKey: key, AllowedIPs: pfx}
		if _, err := dev.AddPeer(pc); err != nil {
			ln.Close()
			return fmt.Errorf("peer %q: %w", p.Name, err)
		}
		static = append(static, pc)
	}
	if err := dev.Start(); err != nil {
		ln.Close()
		return err
	}
	if wc.Managed != nil {
		stop, err := startNodeSync(log, dev, wc, static)
		if err != nil {
			ln.Close()
			return err
		}
		defer stop()
	}
	srv := control.Serve(ln, control.Handler{Interface: wc.Interface, Started: wc.Started, Status: dev.Status}, log)
	defer srv.Close()
	log.Info("packet engine running", "uid", os.Geteuid(), "peers", len(wc.Peers), "tun_batch", tdev.BatchSize())
	s := <-sigs
	log.Info("packet engine stopping", "signal", s.String())
	return nil
}

// startNodeSync runs the API peer sync and heartbeats (managed mode).
func startNodeSync(log *slog.Logger, dev *core.Device, wc workerConfig, static []core.PeerConfig) (func(), error) {
	m := wc.Managed
	var pools []netip.Prefix
	for _, s := range m.Pools {
		p, err := netip.ParsePrefix(s)
		if err != nil {
			return nil, fmt.Errorf("managed: pool %q: %w", s, err)
		}
		pools = append(pools, p)
	}
	tlsCfg := &tls.Config{MinVersion: tls.VersionTLS12}
	if len(m.CAPEM) > 0 {
		roots, err := x509.SystemCertPool()
		if err != nil {
			roots = x509.NewCertPool()
		}
		if !roots.AppendCertsFromPEM(m.CAPEM) {
			return nil, errors.New("managed: ca_file contains no PEM certificates")
		}
		tlsCfg.RootCAs = roots
	}
	tr := http.DefaultTransport.(*http.Transport).Clone()
	tr.TLSClientConfig = tlsCfg
	n, err := node.New(node.Options{
		APIURL: m.APIURL, Token: m.Token, Pools: pools, Static: static,
		SyncInterval:      time.Duration(m.SyncInterval) * time.Second,
		HeartbeatInterval: time.Duration(m.HeartbeatInterval) * time.Second,
		Version:           version, Started: wc.Started, Logger: log.With("component", "node"),
		Client: &http.Client{Timeout: 20 * time.Second, Transport: tr},
	}, dev)
	if err != nil {
		return nil, fmt.Errorf("managed: %w", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	done := make(chan struct{})
	go func() {
		defer close(done)
		n.Run(ctx)
	}()
	log.Info("managed mode: syncing peers from the API", "api", m.APIURL, "interval_s", m.SyncInterval)
	return func() { cancel(); <-done }, nil
}

func cleanupServer(log *slog.Logger) error {
	netcfg.RemoveServerFirewall(log)
	fmt.Println("server firewall/NAT rules removed")
	return nil
}
