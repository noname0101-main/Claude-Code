// Package node connects a NOVER server to the NOVER API ("managed mode"):
// it keeps the server's peer set in sync with the devices the API allows
// and reports aggregate health in heartbeats.
//
// Every peer from the API is validated on its own. A peer with an unusable
// key, an address outside the server's pools or a duplicate key/address is
// skipped, so one bad record cannot stop the node from serving everyone
// else. When the API is unreachable the node keeps its current peer set.
package node

import (
	"bufio"
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log/slog"
	"net/http"
	"net/netip"
	"os"
	"strconv"
	"strings"
	"time"

	"github.com/noname0101-main/Claude-Code/nover/internal/core"
)

// Device is the part of core.Device the node needs.
type Device interface {
	SetPeers([]core.PeerConfig) (added, removed int, err error)
	Stats() core.Stats
}

// Options configure the sync loop.
type Options struct {
	APIURL            string // e.g. https://api.example.com
	Token             string // node token (nvn_...)
	Pools             []netip.Prefix
	Static            []core.PeerConfig // peers from the config file, always kept
	SyncInterval      time.Duration     // default 15s
	HeartbeatInterval time.Duration     // default 30s
	Version           string
	Started           time.Time
	Client            *http.Client
	Logger            *slog.Logger
	// CPU returns the host CPU utilisation in percent since the previous
	// call (default: /proc/stat on Linux).
	CPU func() (int, bool)
}

// Node runs the sync and heartbeat loops.
type Node struct {
	o       Options
	dev     Device
	version string // ETag of the applied peer set
	synced  bool
}

// New validates the options.
func New(o Options, dev Device) (*Node, error) {
	if !strings.HasPrefix(o.APIURL, "https://") && !strings.HasPrefix(o.APIURL, "http://127.0.0.1") &&
		!strings.HasPrefix(o.APIURL, "http://[::1]") && !strings.HasPrefix(o.APIURL, "http://localhost") {
		return nil, errors.New("api_url must be an https:// URL")
	}
	o.APIURL = strings.TrimRight(o.APIURL, "/")
	if !strings.HasPrefix(o.Token, "nvn_") {
		return nil, errors.New("node token must start with nvn_")
	}
	if len(o.Pools) == 0 {
		return nil, errors.New("no address pools: set the server's address to the pool prefixes")
	}
	if o.SyncInterval <= 0 {
		o.SyncInterval = 15 * time.Second
	}
	if o.HeartbeatInterval <= 0 {
		o.HeartbeatInterval = 30 * time.Second
	}
	if o.Client == nil {
		o.Client = &http.Client{Timeout: 20 * time.Second}
	}
	if o.Logger == nil {
		o.Logger = slog.New(slog.DiscardHandler)
	}
	if o.CPU == nil {
		o.CPU = newCPUSampler()
	}
	if o.Started.IsZero() {
		o.Started = time.Now()
	}
	return &Node{o: o, dev: dev}, nil
}

// Run syncs and sends heartbeats until ctx is done. Errors are logged and
// retried with backoff; Run only returns when ctx ends.
func (n *Node) Run(ctx context.Context) {
	n.o.CPU() // start the first CPU interval
	syncT := time.NewTimer(0)
	hbT := time.NewTimer(2 * time.Second)
	defer syncT.Stop()
	defer hbT.Stop()
	fails := 0
	for {
		select {
		case <-ctx.Done():
			return
		case <-syncT.C:
			if err := n.SyncOnce(ctx); err != nil {
				if ctx.Err() != nil {
					return
				}
				fails++
				wait := min(n.o.SyncInterval*time.Duration(1<<min(fails-1, 4)), 5*time.Minute)
				n.o.Logger.Warn("peer sync failed; keeping the current peer set", "err", err, "retry_in", wait)
				syncT.Reset(wait)
				continue
			}
			fails = 0
			syncT.Reset(n.o.SyncInterval)
		case <-hbT.C:
			if err := n.Heartbeat(ctx); err != nil && ctx.Err() == nil {
				n.o.Logger.Warn("heartbeat failed", "err", err)
			}
			hbT.Reset(n.o.HeartbeatInterval)
		}
	}
}

type apiPeer struct {
	PublicKey  string   `json:"public_key"`
	AllowedIPs []string `json:"allowed_ips"`
}

// SyncOnce fetches the peer set and applies it if it changed.
func (n *Node) SyncOnce(ctx context.Context) error {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, n.o.APIURL+"/v1/node/peers", nil)
	if err != nil {
		return err
	}
	req.Header.Set("Authorization", "Bearer "+n.o.Token)
	req.Header.Set("User-Agent", "nover-node/"+n.o.Version)
	if n.synced && n.version != "" {
		req.Header.Set("If-None-Match", n.version)
	}
	res, err := n.o.Client.Do(req)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	switch res.StatusCode {
	case http.StatusNotModified:
		return nil
	case http.StatusOK:
	case http.StatusUnauthorized:
		return errors.New("the API rejected the node token (was it rotated?)")
	default:
		return fmt.Errorf("API answered %s", res.Status)
	}
	var body struct {
		Version string    `json:"version"`
		Peers   []apiPeer `json:"peers"`
	}
	if err := json.NewDecoder(io.LimitReader(res.Body, 64<<20)).Decode(&body); err != nil {
		return fmt.Errorf("peer list: %w", err)
	}
	peers, skipped := Validate(body.Peers, n.o.Pools, n.o.Static)
	added, removed, err := n.dev.SetPeers(peers)
	if err != nil {
		return fmt.Errorf("apply peer set: %w", err)
	}
	n.version, n.synced = res.Header.Get("ETag"), true
	if added > 0 || removed > 0 || skipped > 0 {
		n.o.Logger.Info("peer set updated", "version", body.Version, "peers", len(peers), "added", added,
			"removed", removed, "skipped_invalid", skipped)
	}
	return nil
}

// Validate turns API peers into peer configs. Static peers come first and
// win conflicts. Each API peer must have a usable key and only host
// addresses (/32, /128) inside the pools; peers that fail, or that repeat
// a key or address, are skipped and counted.
func Validate(list []apiPeer, pools []netip.Prefix, static []core.PeerConfig) ([]core.PeerConfig, int) {
	out := make([]core.PeerConfig, 0, len(static)+len(list))
	keys := map[core.PublicKey]bool{}
	addrs := map[netip.Prefix]bool{}
	for _, p := range static {
		out = append(out, p)
		keys[p.PublicKey] = true
		for _, a := range p.AllowedIPs {
			addrs[a.Masked()] = true
		}
	}
	skipped := 0
next:
	for _, p := range list {
		k, err := core.ParsePublicKey(p.PublicKey)
		if err != nil || !k.Usable() || keys[k] || len(p.AllowedIPs) == 0 || len(p.AllowedIPs) > 4 {
			skipped++
			continue
		}
		pfx := make([]netip.Prefix, 0, len(p.AllowedIPs))
		for _, s := range p.AllowedIPs {
			a, err := netip.ParsePrefix(s)
			if err != nil || a.Bits() != a.Addr().BitLen() || addrs[a] || !inPools(a.Addr(), pools) {
				skipped++
				continue next
			}
			pfx = append(pfx, a)
		}
		keys[k] = true
		for _, a := range pfx {
			addrs[a] = true
		}
		out = append(out, core.PeerConfig{PublicKey: k, AllowedIPs: pfx})
	}
	return out, skipped
}

func inPools(a netip.Addr, pools []netip.Prefix) bool {
	for _, p := range pools {
		// The pool's own network and first address belong to the node.
		if p.Contains(a) && a != p.Masked().Addr() && a != p.Masked().Addr().Next() {
			return true
		}
	}
	return false
}

// Heartbeat reports aggregate numbers (never per-device data).
func (n *Node) Heartbeat(ctx context.Context) error {
	st := n.dev.Stats()
	load, ok := n.o.CPU()
	if !ok {
		load = 0
	}
	body, _ := json.Marshal(map[string]any{
		"version":         n.o.Version,
		"peers":           st.Peers,
		"active_peers":    st.ActivePeers,
		"connected_peers": st.ConnectedPeers,
		"rx_bytes":        st.RxBytes,
		"tx_bytes":        st.TxBytes,
		"load":            min(max(load, 0), 100),
		"uptime_s":        int64(time.Since(n.o.Started).Seconds()),
	})
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, n.o.APIURL+"/v1/node/heartbeat", bytes.NewReader(body))
	if err != nil {
		return err
	}
	req.Header.Set("Authorization", "Bearer "+n.o.Token)
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("User-Agent", "nover-node/"+n.o.Version)
	res, err := n.o.Client.Do(req)
	if err != nil {
		return err
	}
	defer res.Body.Close()
	_, _ = io.Copy(io.Discard, io.LimitReader(res.Body, 4096))
	if res.StatusCode != http.StatusNoContent {
		return fmt.Errorf("API answered %s", res.Status)
	}
	return nil
}

// newCPUSampler returns host CPU utilisation from /proc/stat between calls.
func newCPUSampler() func() (int, bool) {
	var lastIdle, lastTotal uint64
	return func() (int, bool) {
		f, err := os.Open("/proc/stat")
		if err != nil {
			return 0, false
		}
		defer f.Close()
		line, err := bufio.NewReader(f).ReadString('\n')
		if err != nil || !strings.HasPrefix(line, "cpu ") {
			return 0, false
		}
		var vals []uint64
		for _, s := range strings.Fields(line)[1:] {
			v, err := strconv.ParseUint(s, 10, 64)
			if err != nil {
				return 0, false
			}
			vals = append(vals, v)
		}
		if len(vals) < 4 {
			return 0, false
		}
		var total uint64
		for _, v := range vals {
			total += v
		}
		idle := vals[3]
		if len(vals) > 4 {
			idle += vals[4] // iowait
		}
		dt, di := total-lastTotal, idle-lastIdle
		first := lastTotal == 0
		lastIdle, lastTotal = idle, total
		if first || dt == 0 {
			return 0, false
		}
		return int((dt - di) * 100 / dt), true
	}
}
