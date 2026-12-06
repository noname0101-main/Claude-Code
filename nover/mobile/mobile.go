//go:build linux

// Package mobile is the gomobile binding of the NOVER engine, used by the
// Android app (gomobile bind -target=android ./mobile). It runs the client
// engine on the TUN file descriptor from Android's VpnService.
//
// The Android app is responsible for the VpnService itself: addresses,
// routes (0.0.0.0/0 and ::/0), DNS and MTU are set on the
// VpnService.Builder before establish(), and the engine's UDP socket is
// excluded from the VPN through Protector.
package mobile

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net/netip"
	"sync"
	"syscall"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/core"
	"github.com/noname0101-main/Claude-Code/nover/internal/tunnel"
	"github.com/noname0101-main/Claude-Code/nover/internal/udp"
)

// Protector excludes a socket from the VPN (VpnService.protect).
type Protector interface {
	Protect(fd int) bool
}

// KeyPair is a device key pair in standard base64.
type KeyPair struct {
	PrivateKey string
	PublicKey  string
}

// GenerateKeyPair creates a new device key pair.
func GenerateKeyPair() (*KeyPair, error) {
	k, err := core.GeneratePrivateKey()
	if err != nil {
		return nil, err
	}
	defer k.Zero()
	return &KeyPair{PrivateKey: k.String(), PublicKey: k.PublicKey().String()}, nil
}

// PublicKeyOf returns the public key of a private key.
func PublicKeyOf(privateKey string) (string, error) {
	k, err := core.ParsePrivateKey(privateKey)
	if err != nil {
		return "", err
	}
	defer k.Zero()
	return k.PublicKey().String(), nil
}

// config is the JSON accepted by Start.
type config struct {
	PrivateKey      string `json:"private_key"`
	ServerPublicKey string `json:"server_public_key"`
	Endpoint        string `json:"endpoint"` // resolved "ip:port"
	MTU             int    `json:"mtu"`
	Keepalive       int    `json:"keepalive"` // seconds
}

// Tunnel is a running NOVER client tunnel.
type Tunnel struct {
	mu   sync.Mutex
	dev  *core.Device
	tun  *tunnel.Device
	done bool
}

// Start runs the engine on tunFD (ownership passes to the engine, which
// closes it on Stop). configJSON is
// {"private_key","server_public_key","endpoint":"ip:port","mtu","keepalive"}.
func Start(tunFD int, configJSON string, protector Protector) (*Tunnel, error) {
	var c config
	if err := json.Unmarshal([]byte(configJSON), &c); err != nil {
		return nil, fmt.Errorf("config: %w", err)
	}
	priv, err := core.ParsePrivateKey(c.PrivateKey)
	if err != nil {
		return nil, fmt.Errorf("private key: %w", err)
	}
	defer priv.Zero()
	srv, err := core.ParsePublicKey(c.ServerPublicKey)
	if err != nil {
		return nil, fmt.Errorf("server key: %w", err)
	}
	ep, err := netip.ParseAddrPort(c.Endpoint)
	if err != nil {
		return nil, fmt.Errorf("endpoint must be ip:port: %w", err)
	}
	if c.MTU == 0 {
		c.MTU = 1280
	}
	if c.Keepalive <= 0 {
		c.Keepalive = 25
	}
	if protector == nil {
		return nil, errors.New("protector required")
	}
	tdev, err := tunnel.FromFD(tunFD)
	if err != nil {
		return nil, err
	}
	bind, err := udp.Open(udp.Options{
		DisablePMTUD: true,
		Control: func(network string, rc syscall.RawConn) error {
			ok := false
			if err := rc.Control(func(fd uintptr) { ok = protector.Protect(int(fd)) }); err != nil {
				return err
			}
			if !ok {
				return errors.New("VpnService.protect failed")
			}
			return nil
		},
	})
	if err != nil {
		tdev.Close()
		return nil, err
	}
	dev, err := core.NewDevice(core.Config{Role: core.RoleClient, PrivateKey: priv, TUN: tdev, Bind: bind, MTU: c.MTU})
	if err != nil {
		tdev.Close()
		bind.Close()
		return nil, err
	}
	if _, err := dev.AddPeer(core.PeerConfig{Name: "server", PublicKey: srv, Endpoint: ep,
		PersistentKeepalive: time.Duration(c.Keepalive) * time.Second}); err != nil {
		dev.Close()
		return nil, err
	}
	if err := dev.Start(); err != nil {
		dev.Close()
		return nil, err
	}
	return &Tunnel{dev: dev, tun: tdev}, nil
}

// Stop shuts the tunnel down and wipes its keys.
func (t *Tunnel) Stop() {
	t.mu.Lock()
	defer t.mu.Unlock()
	if t.done {
		return
	}
	t.done = true
	t.dev.Close()
}

// NetworkChanged tells the engine the underlying network changed (Wi-Fi to
// mobile data and back); it re-validates the session at once.
func (t *Tunnel) NetworkChanged() { t.dev.NetworkChanged() }

// Status returns {"connected":bool,"last_handshake_unix":int,"rx_bytes":int,
// "tx_bytes":int,"mtu":int}. "connected" means a session exists and the
// server answered within the dead-peer timeout.
func (t *Tunnel) Status() string {
	st := t.dev.Status()
	out := struct {
		Connected     bool   `json:"connected"`
		LastHandshake int64  `json:"last_handshake_unix"`
		Rx            uint64 `json:"rx_bytes"`
		Tx            uint64 `json:"tx_bytes"`
		MTU           int    `json:"mtu"`
	}{MTU: st.MTU}
	if len(st.Peers) == 1 {
		p := st.Peers[0]
		out.Connected = p.Connected
		if !p.LastHandshake.IsZero() {
			out.LastHandshake = p.LastHandshake.Unix()
		}
		out.Rx, out.Tx = p.RxBytes, p.TxBytes
	}
	b, _ := json.Marshal(out)
	return string(b)
}

// ProbeRTT measures the latency to a server in milliseconds with one
// authenticated handshake. The probe socket is not protected, so call it
// only while the VPN is down (otherwise it measures through the tunnel).
func ProbeRTT(privateKey, serverPublicKey, endpoint string, timeoutMs int) (int, error) {
	priv, err := core.ParsePrivateKey(privateKey)
	if err != nil {
		return 0, err
	}
	defer priv.Zero()
	srv, err := core.ParsePublicKey(serverPublicKey)
	if err != nil {
		return 0, err
	}
	ep, err := netip.ParseAddrPort(endpoint)
	if err != nil {
		return 0, err
	}
	ctx, cancel := context.WithTimeout(context.Background(), time.Duration(max(timeoutMs, 100))*time.Millisecond)
	defer cancel()
	rtt, err := core.ProbeRTT(ctx, priv, srv, ep)
	if err != nil {
		return 0, err
	}
	return int(max(rtt.Milliseconds(), 1)), nil
}
