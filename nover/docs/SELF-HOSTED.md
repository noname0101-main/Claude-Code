# NOVER self-hosted mode

The `nover` command can run a tunnel between your own machines without the
NOVER service: no accounts, no API, peers and keys in config files. This is
the mode to use for a single personal server. For the full service (apps,
accounts, many nodes) see [DEPLOYMENT.md](DEPLOYMENT.md).

Clients on Linux, macOS and Windows tunnel all their IPv4/IPv6 traffic over
UDP to a Linux server (for example a VPS with its own public IP range),
where it leaves for the internet. Commands below are run from the `nover/`
directory.

* **Crypto:** Noise `IK` handshake (X25519, ChaCha20-Poly1305, BLAKE2s), with
  mutual authentication by static keys and forward secrecy. Transport uses
  ChaCha20-Poly1305 with 64-bit counters and an 8128-packet replay window.
  Keys are rotated every 2 minutes and wiped from memory after use. No
  homemade primitives: everything comes from `golang.org/x/crypto`.
* **Small attack surface:** cookie/MAC1 checks and per-IP rate limits run
  before any public-key operation. The server answers nothing to
  unauthenticated packets, and its packet engine runs as `nobody` with no
  capabilities.
* **Hard to fingerprint:** no fixed bytes on the wire (headers are masked),
  randomized handshake sizes, and data padded to multiples of 16 bytes.
* **Fast:** a zero-allocation batch pipeline (`recvmmsg`/`sendmmsg`, TUN
  segmentation offload on Linux) with parallel crypto and no locks on the
  packet path. It does 1.4 to 2.0 Gbit/s through a full
  client→server→internet path on 4 shared vCPUs (see
  [Benchmarks](#benchmarks)).
* **Features:** auto-reconnect, roaming, keepalives, kill switch (fail-closed),
  DNS through the tunnel, automatic MTU discovery, automatic NAT/forwarding on
  the server (removed again on exit), and `status`/`down` commands.

Read [SECURITY.md](../SECURITY.md) for what NOVER does and does not protect
against, and [PLAN.md](../PLAN.md) for the design and wire format.

> **Platform status:** the Linux server and Linux client are tested end to end
> (see [Testing](#testing)). The macOS and Windows clients compile and pass
> static analysis but have not been run on real machines yet, so treat them
> as beta.

---

## 1. Build

You need Go 1.26.11 or newer on any OS.

```sh
cd nover
scripts/build.sh                 # -> dist/nover-{linux-amd64,linux-arm64,windows-amd64.exe,darwin-arm64}
scripts/build.sh linux/amd64     # only one target
```

The Linux binaries are fully static. The macOS binary links only the system
libSystem, which Go always does on macOS. On Windows, also download
`wintun.dll` (amd64) from <https://www.wintun.net> and put it next to
`nover.exe`.

## 2. Install the server (Linux VPS)

Run these steps as root on the VPS.

```sh
# 1. Binary (must be world-executable: the packet engine re-executes it as "nobody")
install -m 0755 dist/nover-linux-amd64 /usr/local/bin/nover

# 2. Configuration directory
install -d -m 0700 /etc/nover
cd /etc/nover

# 3. Generate the server config plus one config per client.
#    -endpoint is the address clients dial: your VPS's public IP or DNS name.
nover genconfig -endpoint vpn.example.com -clients laptop,phone,desktop -out /etc/nover/generated
mv /etc/nover/generated/server.toml /etc/nover/server.toml
ls -l /etc/nover/generated      # laptop.toml, phone.toml, ... (mode 0600)
```

`genconfig` writes every file with mode `0600` and refuses to overwrite
existing ones. Defaults: tunnel network `10.77.0.0/24` plus a random IPv6 ULA
`/64`, port `51443/udp`, and DNS servers `9.9.9.9` and `2620:fe::fe`. All DNS
queries go through the tunnel. To change any of this, see
`nover genconfig -h` or edit the files ([reference](#configuration-reference)).

NOVER **refuses to start** if a config file containing a key is readable by
group or others. Fix it with `chmod 600 file`.

### Firewall on the VPS

NOVER sets up forwarding and NAT itself (an `nftables` table `inet nover`,
or iptables chains `NOVER-*`), and removes them when it stops. You only need
to allow the UDP port in:

```sh
# nftables (if you run your own ruleset with an input policy of drop)
nft add rule inet filter input udp dport 51443 accept
# or ufw
ufw allow 51443/udp
# or iptables
iptables -A INPUT -p udp --dport 51443 -j ACCEPT
```

Also open the port in your cloud provider's security group or firewall, if
it has one. If your host's iptables `FORWARD` policy is `DROP` (Docker, ufw),
NOVER adds narrowly scoped accept rules for its own interface.

### Using your own IP range

By default traffic is masqueraded behind the VPS's main address. Alternatives
in `server.toml`:

```toml
nat = "snat"                 # every client exits from this address of your range
snat_ipv4 = "203.0.113.10"
snat_ipv6 = "2001:db8:1::10"

[[peer]]                     # or: a dedicated exit address per client
name = "laptop"
egress_ipv4 = "203.0.113.11" # this address must be configured on the VPS (ip addr add ...)
```

Use `nat = "none"` if your range is routed to the VPS and you give clients
public addresses directly in `allowed_ips` and `address`.

### Run it with systemd

```sh
install -m 0644 deploy/nover-server.service /etc/systemd/system/
systemctl daemon-reload
systemctl enable --now nover-server
systemctl status nover-server
journalctl -u nover-server -f
nover status               # peers, endpoints, last handshake, traffic
```

The unit restricts the root parent process (capabilities limited to
`CAP_NET_ADMIN`, `CAP_NET_RAW`, `CAP_SETUID` and `CAP_SETGID`, a read-only
file system, and more). The packet engine always runs as the `user` from the
config (`nobody` by default) with no capabilities and `no_new_privs`. To
change the configuration, edit it and run `systemctl restart nover-server`.

To run it in the foreground for testing: `nover server -c /etc/nover/server.toml`.
If it ever gets killed hard, `nover cleanup -server` removes leftover NAT
rules. The systemd unit runs this automatically.

## 3. Install a client

Copy one of the generated client files (for example `laptop.toml`) to the
client securely, over `scp` or a USB stick, never over plain email or chat.
Each client needs its own file. Two devices must never share a key.

### Linux

```sh
sudo install -m 0755 nover-linux-amd64 /usr/local/bin/nover
sudo install -d -m 0700 /etc/nover
sudo install -m 0600 laptop.toml /etc/nover/client.toml
sudo nover up                 # foreground; Ctrl-C or "sudo nover down" disconnects
```

Full-tunnel routing uses policy routing with firewall mark `0x4e56` and
routing table `20054`, so roaming between networks needs no route changes.
DNS is set through `resolvectl` when systemd-resolved manages
`/etc/resolv.conf`. Otherwise NOVER replaces `/etc/resolv.conf` and restores
it on disconnect.

To run the client as a service, create a unit with
`ExecStart=/usr/local/bin/nover up -c /etc/nover/client.toml`.

### macOS

```sh
sudo install -m 0755 nover-darwin-arm64 /usr/local/bin/nover
sudo mkdir -p /etc/nover && sudo install -m 0600 laptop.toml /etc/nover/client.toml
sudo nover up
```

The interface is a `utunN` device. DNS is set on all network services through
`networksetup` and restored on disconnect. The kill switch is a `pf` anchor
(`com.apple/nover`).

### Windows (run in an elevated PowerShell)

```powershell
mkdir C:\ProgramData\NOVER
copy nover.exe, wintun.dll C:\ProgramData\NOVER\
copy laptop.toml C:\ProgramData\NOVER\client.toml
icacls C:\ProgramData\NOVER\client.toml /inheritance:r /grant:r "${env:USERNAME}:F" /grant:r Administrators:F /grant:r SYSTEM:F
C:\ProgramData\NOVER\nover.exe up
```

NOVER refuses config files that Everyone, Users or Authenticated Users can
read, which is why the `icacls` line is needed. The kill switch and the DNS
leak protection are Windows Firewall rules in the group "NOVER".

### Client commands

| Command | What it does |
|---|---|
| `nover up [-c FILE]` | connect and stay in the foreground; reconnects automatically |
| `nover down` | disconnect a running client and undo routes, DNS and kill switch |
| `nover status [-json]` | connection state, endpoint, last handshake, traffic, MTU |
| `nover cleanup` | after a crash: remove the kill switch, policy routes and DNS changes |

## 4. Kill switch, DNS, MTU

* **Kill switch** (`kill_switch = true`): all traffic that does not go
  through the tunnel is blocked, except traffic to the server's UDP port,
  DHCP and IPv6 neighbor discovery. With `allow_lan = true` the local network
  stays reachable, but DNS to LAN resolvers is still blocked. The switch is
  **fail-closed**: if NOVER crashes, the block stays in place until
  `nover cleanup` or the next `nover up`.
* **DNS**: the servers in `dns = [...]` are queried through the tunnel. On
  Windows, DNS outside the tunnel is blocked whenever the tunnel sets DNS,
  because Windows would otherwise also query the physical interfaces.
* **MTU**: the default is 1420. With `auto_mtu = true` (the default), the
  client probes the path with DF-flagged packets inside the tunnel. It lowers
  the MTU when the path is smaller (for example PPPoE or LTE), down to 1280,
  and raises it again when the path allows. Discovery takes a few round trips
  and reruns on network changes and every 10 minutes.
* **Auto-reconnect and roaming**: handshakes are retried forever, a dead peer
  is detected within about 15 s after the last reply, and the server follows
  clients when their IP address changes. A hostname endpoint is re-resolved
  when no handshake has succeeded for 2 minutes.

## 5. Testing your setup

On a connected client:

```sh
nover status                       # "connected", recent handshake, traffic counters
ping 10.77.0.1                      # the server's tunnel address
curl -4 https://ifconfig.me         # should print the VPS / your range's address
curl -6 https://ifconfig.me         # same for IPv6 (if configured)
iperf3 -c 10.77.0.1                 # throughput (run "iperf3 -s -B 10.77.0.1" on the server)
```

Check for DNS leaks with a public DNS leak test website. It should only show
the resolvers from your config, seen from the VPS address. To test the kill
switch, stop the server (`systemctl stop nover-server`): the client must
lose internet access until you run `nover down`.

### Automated tests (developers)

```sh
go test -race ./...                                  # unit tests (handshake, replay, rekey, cookies, malformed input, ...)
go test -run '^$' -fuzz FuzzServerReceive -fuzztime 60s ./internal/core   # also FuzzUnmask, FuzzIPPacketLength, FuzzReplayWindow
go test -run '^$' -bench . ./internal/core           # crypto and loopback benchmarks
go vet ./... && staticcheck ./...                    # also with GOOS=windows / GOOS=darwin
sudo scripts/netns-test.sh                           # end-to-end test in Linux network namespaces
```

`scripts/netns-test.sh` builds NOVER and creates client, router, server and
"internet" namespaces. It then checks 42 properties:

* the server refuses a world-readable config;
* the packet engine runs as `nobody` with no capabilities;
* handshake, ping, DNS rewrite, and the NAT exit address seen by the
  internet host;
* iperf3 throughput in both directions;
* roaming to a new client address;
* server restart with automatic reconnect;
* PMTU discovery over a 1400-byte path;
* the kill switch blocks bypass traffic and has no leak while the server is
  down, and it stays closed after a `kill -9` of the client;
* every route, rule, nft table, sysctl and resolv.conf change is removed
  afterwards, and no private key ever appears in the logs.

## Configuration reference

Server (`/etc/nover/server.toml`):

| Key | Default | Meaning |
|---|---|---|
| `private_key` / `private_key_file` | – | server key (inline, or a 0600 file relative to the config) |
| `listen_port` | `51443` | UDP port |
| `listen_addresses` | all | restrict to specific local addresses |
| `interface` | `vx0` | tunnel interface name |
| `address` | – | server tunnel addresses, e.g. `["10.77.0.1/24", "fd77::1/64"]` |
| `mtu` | `1420` | tunnel MTU (TCP MSS is clamped to match) |
| `nat` | `masquerade` | `masquerade`, `snat` or `none` |
| `snat_ipv4` / `snat_ipv6` | – | source address for `nat = "snat"` |
| `egress_interface` | auto | interface towards the internet (default route) |
| `firewall` | `auto` | `nftables`, `iptables`, `none` (`auto` prefers nftables) |
| `allow_peer_to_peer` | `false` | allow clients to reach each other |
| `user` | `nobody` | user the packet engine runs as (`root` disables privilege separation) |
| `control_socket` | `/run/nover/server.sock` | socket for `nover status` |
| `log_level` | `info` | `debug`, `info`, `warn`, `error` |
| `pad_multiple` | `16` | pad data packets to a multiple of N bytes (0 = off) |
| `random_padding` | `0` | add up to N random padding bytes per packet |

`[[peer]]`: `name`, `public_key`, `allowed_ips` (the client's tunnel
addresses; packets with any other source are dropped), and optionally
`egress_ipv4` / `egress_ipv6`.

Client (`client.toml`), `[client]` section:

| Key | Default | Meaning |
|---|---|---|
| `private_key` / `private_key_file` | – | client key |
| `address` | – | client tunnel addresses, e.g. `["10.77.0.2/32", "fd77::2/128"]` |
| `dns` | none | DNS servers to use through the tunnel |
| `routes` | `["0.0.0.0/0", "::/0"]` | what goes through the tunnel (split tunnel: list prefixes) |
| `mtu` | `1420` | maximum tunnel MTU |
| `auto_mtu` | `true` | path MTU discovery |
| `kill_switch` | `false` | block all traffic outside the tunnel |
| `allow_lan` | `true` | with the kill switch: allow local networks |
| `interface` | `vx0` / `utun` / `NOVER` | interface name (Linux / macOS / Windows) |
| `fwmark`, `route_table` | `0x4e56`, `20054` | Linux policy routing |
| `control_socket` | `/run/nover/client.sock` | socket for `status` / `down` |
| `log_level`, `pad_multiple`, `random_padding` | | as for the server |

`[server]` section: `public_key`, `endpoint` (`host:port`), and `keepalive`
(seconds, default 25, 0 = off; keeps NAT mappings alive).

Unknown keys are errors, so typos never pass silently.

## Benchmarks

Measured on an Intel Xeon @ 2.30 GHz VM with 4 vCPUs (Go 1.26, linux/amd64).

Crypto hot path (`go test -bench . ./internal/core`, per core):

| Benchmark | ns/op | throughput | allocs |
|---|---:|---:|---:|
| Encrypt 64 B | 354 | 181 MB/s | 0 |
| Encrypt 512 B | 582 | 880 MB/s | 0 |
| Encrypt 1420 B | 1117 | 1272 MB/s (≈10.2 Gbit/s) | 0 |
| Decrypt 64 B | 383 | 167 MB/s | 0 |
| Decrypt 512 B | 631 | 811 MB/s | 0 |
| Decrypt 1420 B | 1143 | 1242 MB/s (≈9.9 Gbit/s) | 0 |
| Encrypt batch of 128 × 1420 B | 152 580 | 1191 MB/s | 0 |
| Full handshake (both sides) | 720 715 (0.72 ms) | – | 87 |

* **Loopback throughput** (two complete NOVER devices exchanging 1420-byte
  packets over real UDP sockets on 127.0.0.1, sharing the 4 vCPUs):
  **4.96 Gbit/s**, 0% loss.
* **End to end** (`scripts/netns-test.sh`: TCP with iperf3 through
  client TUN → encrypt → UDP → router → server → decrypt → NAT → internet
  host; client, server, router and iperf3 all share the same 4 vCPUs):
  **1.37 Gbit/s** client → internet, **2.03 Gbit/s** internet → client,
  1.38 Gbit/s with 4 streams. The direct path without the tunnel does about
  16 Gbit/s. Round-trip latency through the tunnel is 0.51 ms against
  0.04 ms direct. Upload is slower than download because NOVER's TUN layer
  splits segmentation-offloaded packets but does not yet coalesce received
  ones (GRO).

On a real VPS, where the server has its own cores, expect more than these
shared-CPU numbers: one core encrypts about 10 Gbit/s of 1420-byte packets.
The 1 Gbit/s target is met with room to spare.

## Troubleshooting

* `permissions 0644; files containing keys must be 0600`: run `chmod 600 file`.
* `start packet engine as "nobody" ...: permission denied`: the binary (or a
  directory above it) is not executable by that user. Install it to
  `/usr/local/bin` with mode 0755.
* `control socket ... is in use`: another instance is running (`nover status`).
* No handshake: check that UDP 51443 is open on the VPS, in the cloud
  firewall, and on the path. Check the endpoint address and that the
  `public_key` values are crossed correctly (the client has the server's
  public key, and the server has the client's).
* No internet after a crash with the kill switch on: run `nover cleanup`.
* Debug logging: `log_level = "debug"`. Keys and packet contents are never logged.
