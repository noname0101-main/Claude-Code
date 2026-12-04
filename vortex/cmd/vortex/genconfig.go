package main

import (
	"crypto/rand"
	"errors"
	"fmt"
	"net"
	"net/netip"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"

	"github.com/noname0101-main/Claude-Code/vortex/internal/config"
	"github.com/noname0101-main/Claude-Code/vortex/internal/core"
)

func cmdGenconfig(args []string) error {
	fs := newFlagSet("genconfig", "-endpoint HOST[:PORT] [options]")
	endpoint := fs.String("endpoint", "", "server address clients connect to (`host` or host:port), required")
	port := fs.Int("port", config.DefaultPort, "server UDP port")
	clients := fs.String("clients", "client1", "comma-separated client names")
	subnet := fs.String("subnet", "10.77.0.0/24", "IPv4 tunnel subnet (server gets .1)")
	subnet6 := fs.String("subnet6", "", "IPv6 tunnel subnet (default: random ULA /64)")
	noIPv6 := fs.Bool("no-ipv6", false, "IPv4 only inside the tunnel")
	dns := fs.String("dns", "9.9.9.9,2620:fe::fe", "comma-separated DNS servers for clients (queried through the tunnel)")
	killSwitch := fs.Bool("kill-switch", false, "enable the kill switch in client configs")
	outDir := fs.String("out", "vortex-config", "output directory")
	if err := parseFlags(fs, args); err != nil {
		return err
	}
	if *endpoint == "" {
		fs.Usage()
		return errUsage
	}
	ep := *endpoint
	if _, _, err := net.SplitHostPort(ep); err != nil {
		if strings.Count(ep, ":") > 1 && !strings.HasPrefix(ep, "[") {
			ep = "[" + ep + "]"
		}
		ep = ep + ":" + strconv.Itoa(*port)
	}
	if _, p, err := net.SplitHostPort(ep); err != nil {
		return fmt.Errorf("endpoint: %w", err)
	} else if pn, _ := strconv.Atoi(p); pn != *port {
		*port = pn
	}
	if *port < 1 || *port > 65535 {
		return errors.New("port out of range")
	}
	names := strings.Split(*clients, ",")
	for i := range names {
		names[i] = strings.TrimSpace(names[i])
		if names[i] == "" || strings.ContainsAny(names[i], "/\\ \t\"'") || names[i] == "server" {
			return fmt.Errorf("invalid client name %q", names[i])
		}
	}
	p4, err := netip.ParsePrefix(*subnet)
	if err != nil || !p4.Addr().Is4() || p4.Bits() > 30 {
		return errors.New("subnet must be an IPv4 prefix of /30 or larger")
	}
	p4 = p4.Masked()
	if len(names) > (1<<(32-p4.Bits()))-3 {
		return errors.New("subnet too small for the number of clients")
	}
	var p6 netip.Prefix
	if !*noIPv6 {
		if *subnet6 == "" {
			var b [16]byte
			if _, err := rand.Read(b[1:6]); err != nil {
				return err
			}
			b[0] = 0xfd // RFC 4193 unique local address, random global ID
			p6 = netip.PrefixFrom(netip.AddrFrom16(b), 64)
		} else if p6, err = netip.ParsePrefix(*subnet6); err != nil || !p6.Addr().Is6() || p6.Bits() > 120 {
			return errors.New("subnet6 must be an IPv6 prefix of /120 or larger")
		}
		p6 = p6.Masked()
	}
	var dnsList []string
	for _, d := range strings.Split(*dns, ",") {
		d = strings.TrimSpace(d)
		if d == "" {
			continue
		}
		a, err := netip.ParseAddr(d)
		if err != nil {
			return fmt.Errorf("dns: invalid address %q", d)
		}
		if a.Is6() && *noIPv6 {
			continue
		}
		dnsList = append(dnsList, a.String())
	}

	if err := os.MkdirAll(*outDir, 0o700); err != nil {
		return err
	}
	for _, n := range append([]string{"server"}, names...) {
		if _, err := os.Stat(filepath.Join(*outDir, n+".toml")); err == nil {
			return fmt.Errorf("%s already exists; refusing to overwrite", filepath.Join(*outDir, n+".toml"))
		}
	}

	srvKey, err := core.GeneratePrivateKey()
	if err != nil {
		return err
	}
	defer srvKey.Zero()
	host := func(p netip.Prefix, n int) netip.Addr {
		a := p.Addr()
		for range n {
			a = a.Next()
		}
		return a
	}
	srvAddrs := []string{netip.PrefixFrom(host(p4, 1), p4.Bits()).String()}
	if p6.IsValid() {
		srvAddrs = append(srvAddrs, netip.PrefixFrom(host(p6, 1), p6.Bits()).String())
	}
	now := time.Now().UTC().Format(time.RFC3339)

	var srv strings.Builder
	fmt.Fprintf(&srv, `# Vortex server configuration, generated %s.
# Contains the server's private key: keep it secret (mode 0600, owned by root).
# Install as /etc/vortex/server.toml and run "vortex server".

[server]
private_key = %q
listen_port = %d
interface = "vx0"
address = [%s]
mtu = %d

# NAT for traffic leaving the VPS:
#   "masquerade" uses the egress interface's address,
#   "snat" uses snat_ipv4/snat_ipv6 (an address from your own range),
#   "none" if your range is routed to the VPS and you route it yourself.
nat = "masquerade"
# egress_interface = "eth0"        # default: interface of the default route
# snat_ipv4 = "203.0.113.10"
# snat_ipv6 = "2001:db8::10"

firewall = "auto"                  # auto | nftables | iptables | none
user = "nobody"                    # the packet engine drops to this user
allow_peer_to_peer = false
log_level = "info"
`, now, srvKey.String(), *port, quoteList(srvAddrs), config.DefaultMTU)

	type clientOut struct{ name, body string }
	var outs []clientOut
	for i, name := range names {
		ck, err := core.GeneratePrivateKey()
		if err != nil {
			return err
		}
		addrs := []string{netip.PrefixFrom(host(p4, i+2), 32).String()}
		if p6.IsValid() {
			addrs = append(addrs, netip.PrefixFrom(host(p6, i+2), 128).String())
		}
		fmt.Fprintf(&srv, `
[[peer]]
name = %q
public_key = %q
allowed_ips = [%s]
# egress_ipv4 = "203.0.113.11"     # optional per-peer exit address (from your range)
`, name, ck.PublicKey().String(), quoteList(addrs))

		routes := `["0.0.0.0/0", "::/0"]`
		var c strings.Builder
		fmt.Fprintf(&c, `# Vortex client configuration %q, generated %s.
# Contains this client's private key: keep it secret (mode 0600).
# Connect with: sudo vortex up -c %s.toml

[client]
private_key = %q
address = [%s]
dns = [%s]
# Send everything through the tunnel.
routes = %s
mtu = %d
# Probe the path and lower the MTU automatically if needed.
auto_mtu = true
# Block all traffic outside the tunnel (fail-closed, also if vortex crashes).
kill_switch = %t
# With kill_switch: still allow the local network (printers, NAS).
allow_lan = true
log_level = "info"

[server]
public_key = %q
endpoint = %q
keepalive = %d
`, name, now, name, ck.String(), quoteList(addrs), quoteList(dnsList), routes, config.DefaultMTU,
			*killSwitch, srvKey.PublicKey().String(), ep, config.DefaultKeepalive)
		ck.Zero()
		outs = append(outs, clientOut{name, c.String()})
	}
	if err := writeSecretFile(filepath.Join(*outDir, "server.toml"), []byte(srv.String())); err != nil {
		return err
	}
	for _, o := range outs {
		if err := writeSecretFile(filepath.Join(*outDir, o.name+".toml"), []byte(o.body)); err != nil {
			return err
		}
	}
	fmt.Printf("Wrote %s (server) and %d client config(s) to %s/\n", "server.toml", len(outs), *outDir)
	fmt.Printf("Server public key: %s\n", srvKey.PublicKey().String())
	return nil
}

func quoteList(xs []string) string {
	q := make([]string, len(xs))
	for i, x := range xs {
		q[i] = strconv.Quote(x)
	}
	return strings.Join(q, ", ")
}
