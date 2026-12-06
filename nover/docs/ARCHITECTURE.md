# NOVER architecture

NOVER consists of six programs. They share one Go module (`nover/`), apart
from the two native apps.

```
                ┌─────────────────────────── NOVER service ───────────────────────────┐
                │                                                                      │
 Windows app ──IPC── noverd ──HTTPS──┐          ┌── admin dashboard (127.0.0.1:8081)   │
 (WinUI 3)          (service)        │          │                                      │
                                     ▼          │                                      │
 Android app ──────────HTTPS──────▶ nover-api ──┴── PostgreSQL                         │
 (Compose + engine)                  ▲                                                 │
                                     │ HTTPS (node token): peer list, heartbeats       │
                                     │                                                 │
 clients ═══════ NOVER protocol (UDP 51443) ═══▶ nover server (managed node) ══▶ internet
                └──────────────────────────────────────────────────────────────────────┘
```

| Program | Path | Runs as | Role |
|---|---|---|---|
| `nover-api` | `cmd/nover-api`, `internal/api`, `internal/store`, `internal/admin` | unprivileged user | Accounts, sessions, devices, subscriptions, servers, node API, admin dashboard. |
| `nover server` | `cmd/nover`, `internal/core`, `internal/node` | root parent + `nobody` packet engine | VPN node. In managed mode it takes its peer list from the API. |
| `noverd` | `cmd/noverd`, `internal/daemon` | Windows service (LocalSystem) / systemd (root) | Client service: sign-in, device key, tunnel, verification, kill switch. |
| Windows app | `apps/windows` | the signed-in user | Unprivileged UI. Talks only to `noverd`. |
| Android app | `apps/android`, `mobile/` | app sandbox | UI + `VpnService`; the engine is the same Go core, built with gomobile. |
| `nover` CLI | `cmd/nover` | root | Key tool, self-hosted client/server ([SELF-HOSTED.md](SELF-HOSTED.md)), cleanup. |

The wire protocol is NOVER's own (Noise IK over UDP with masked headers),
described in [../PLAN.md](../PLAN.md). It is not WireGuard and uses no
WireGuard code. On Windows the TUN device is the Wintun driver, which NOVER
loads through its own binding (`internal/tunnel/tunnel_windows.go`).

## Data model (PostgreSQL)

`internal/store/migrations/0001_init.sql`:

* `users`: e-mail, argon2id password hash, role, verification and disabled
  timestamps.
* `sessions`: SHA-256 hash of the session token, kind (`app` or `admin`),
  a client label ("NOVER for Windows"), creation, last use and expiry.
  **No IP address or user agent.**
* `email_codes`: hashed one-time codes for e-mail verification and password
  reset, with an attempt counter.
* `plans` and `subscriptions`: one subscription per user. Payments are not
  integrated, so administrators grant subscriptions (`source = 'manual'`).
* `devices`: name, platform, **public** key and an address index. Tunnel
  addresses are derived from the index (`10.64.0.0/10`,
  `fd6e:6f76:6572::/64`). Private keys never leave the device.
* `servers`: location, endpoint, public key, exit addresses, DNS, admin
  status, SHA-256 hash of the node token, and the latest heartbeat
  (aggregate counters, load, uptime).
* `favorites`, `audit_log` (administrator actions only), `peerset_state`
  (a version bumped by triggers whenever the set of allowed peers changes).

Nothing records connections, traffic, DNS queries or users' IP addresses.

## Flows

### Sign-up and device registration

1. The app (or `noverd`) calls `POST /v1/auth/register` or `/login` and gets
   an opaque session token (`nvs_…`, stored server-side only as a hash).
2. The client generates an X25519 key pair on the device. The private key is
   sealed locally: Windows DPAPI under the service's LocalSystem account in
   a file only SYSTEM and Administrators can open, AES-256-GCM with a key
   held by the Android Keystore, or a `0600` root-only state file on Linux.
3. `POST /v1/devices` registers the **public** key. The API assigns the
   tunnel addresses and enforces the plan's device limit.

### Peer synchronisation (managed node)

The node polls `GET /v1/node/peers` every `sync_interval` seconds (default
15) with `If-None-Match`. The API returns the devices of users who have an
active subscription and are not disabled (and, if required, have a verified
e-mail). The node validates every entry on its own (usable public key,
single address inside its pools, no duplicates; statically configured peers
win) and applies the difference with `SetPeers` without touching established
sessions of unchanged peers. If the API is unreachable, the node keeps its
current set. Every `heartbeat_interval` seconds it reports aggregate
counters and host CPU load.

A cancelled subscription, a disabled user, a removed device or a disabled
server therefore stops working on every node within one sync interval.

### Connect and verification

```
 disconnected ──connect──▶ connecting ──handshake + check passed──▶ connected
       ▲                       │ failure                               │ no traffic for ~40 s
       │                       ▼                                       ▼
       └──disconnect──── error ◀──── gave up (2 min) ──────────── reconnecting
                                                                  │ recovered
                                                                  └─ check passed ─▶ connected
```

1. `GET /v1/devices/{id}/config?server_id=…` returns the server endpoint and
   key, the device's addresses, DNS, MTU, keepalive and a `check_url`. It
   fails with `no_subscription`, `email_not_verified`, `server_unavailable` or
   `not_found` without bringing anything up.
2. The client creates the tunnel interface, routes **both** `0.0.0.0/0` and
   `::/0` into it (so IPv6 cannot leak around an IPv4-only tunnel), sets DNS
   and, if enabled, the kill switch.
3. It waits for the Noise handshake.
4. It requests `check_url` **through the tunnel**. The API looks at the
   request's source address: only if it is the registered exit address of a
   NOVER server does it answer `{"nover": true, "server_id": …}`. The client
   requires `nover: true` and the server it selected, three attempts five
   seconds apart.
5. Only then is the state `connected` and `protected: true`. Anything else
   ends in `error` with `verification_failed` and the tunnel is torn down.

The same check runs again whenever a tunnel recovers from `reconnecting`.

### Kill switch (desktop)

While connecting or connected, `noverd` installs firewall rules that allow
only the tunnel interface, the encrypted UDP flow to the selected server,
loopback and (with "Allow LAN") the local network: an nftables table on
Linux, Windows Defender Firewall block rules on Windows. An unexpected drop keeps the rules and moves to
`reconnecting`; the hold is persisted, so after a crash or reboot the service
re-engages it and reconnects. Only an explicit disconnect (or switching the
kill switch off) releases it. On Android the kill switch is the system
setting "Block connections without VPN", which the app links to.

### noverd IPC

The Windows app is an unprivileged view: it never touches routes, DNS,
firewall rules or tokens. It talks to `noverd` over `\\.\pipe\nover-daemon`
(SYSTEM + Administrators full control, interactive users read/write, remote
clients rejected) with JSON lines; see [IPC.md](IPC.md). On Linux the socket
is `/run/nover/daemon.sock` (root and group `nover`).

## Trust boundaries

| Boundary | Protection |
|---|---|
| Client ↔ API | HTTPS with normal certificate validation (Android: system CAs only). Plain HTTP only to loopback/private hosts in development builds. |
| Node ↔ API | HTTPS; node token (`nvn_…`, hashed in the database) read by the root parent from a `0600` file and handed to the engine over a pipe. |
| Client ↔ node | NOVER protocol: Noise IK mutual authentication, ChaCha20-Poly1305, replay window, cookies under load. |
| App ↔ noverd | Local pipe/socket ACL; before sending credentials the Windows app checks that the pipe is served by LocalSystem (or, when Windows hides that, by a SYSTEM-owned pipe in session 0) and by the installed `noverd.exe` ([SECURITY.md](../SECURITY.md#client-service-and-apps)). |
| Admin ↔ dashboard | Listens on `127.0.0.1` by default (reach it through an SSH tunnel); separate admin sessions, CSRF tokens, strict CSP, no JavaScript. |
| Packet engine | Runs as `nobody` with no capabilities and `no_new_privs`; the root parent parses no network input. |
