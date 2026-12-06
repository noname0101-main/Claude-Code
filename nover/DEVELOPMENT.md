# NOVER development

Everything lives under `nover/`. The Go module (`go.mod`) holds the
protocol, the node, the API, the admin dashboard and `noverd`; the native
apps are in `apps/windows` and `apps/android`.

## Requirements

| For | Needs |
|---|---|
| Go code | Go 1.26.11+ (go.mod requires it: earlier 1.26 releases have standard-library vulnerabilities) |
| API and its tests | PostgreSQL 14+ (16 is used in CI) |
| End-to-end tests | Linux, root, `ip`, `nft`, `iperf3`, `openssl`, `curl`, `jq`, `psql`, `python3` |
| Android app | JDK 17+ (21 tested), Android SDK 35, NDK 27.2.12479018, gomobile |
| Windows app | Windows 10 1809+ / 11, .NET 8 SDK, Windows App SDK (see `apps/windows/README.md`) |

## Running the stack locally

```sh
cd nover

# 1. Database
createuser nover --pwprompt && createdb -O nover nover

# 2. API in development mode: plain HTTP on localhost, mails written to files
export NOVER_ENV=development
export NOVER_DATABASE_URL=postgres://nover:PASSWORD@127.0.0.1:5432/nover
export NOVER_PUBLIC_URL=http://127.0.0.1:8080
export NOVER_MAIL_DIR=/tmp/nover-mail
export NOVER_TRIAL_DAYS=30          # new accounts can connect right away
go run ./cmd/nover-api serve        # API :8080, admin 127.0.0.1:8081

# 3. An administrator (prints a generated password)
go run ./cmd/nover-api create-admin -email admin@example.com </dev/null
# open http://127.0.0.1:8081/admin/
```

Without a node, the apps sign in and list no servers; the dashboard says
that no server is online. To get a working tunnel on one Linux machine, use
the namespace setup in `scripts/e2e-managed.sh` (run it with `KEEP=1` to
keep its logs) or follow [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md) with a
test VPS. In development the dashboard accepts private exit addresses;
`nover-api server add` needs `-allow-private-exit` for them.

A development `noverd` (built without `-X main.apiBase`) talks to the API
given with `-api`:

```sh
go build -o /tmp/noverd ./cmd/noverd
sudo /tmp/noverd run -api http://127.0.0.1:8080 -socket /tmp/noverd.sock -state /tmp/noverd-state.json
python3 scripts/noverd-ipc.py /tmp/noverd.sock hello
```

## Building

```sh
scripts/build.sh                                   # all targets into dist/
NOVER_API_BASE=https://api.example.com scripts/build.sh   # production noverd
```

* Android: `apps/android/scripts/build-engine.sh` (Go engine → AAR), then
  `./gradlew assembleDebug` in `apps/android`. Pass
  `-Pnover.apiBaseUrl=https://…` for a build that talks to a real API.
* Windows: see `apps/windows/README.md`.

## Tests

| Command | Covers |
|---|---|
| `go test ./...` | Unit tests that need no database: protocol, crypto vectors against `flynn/noise`, replay window, cookies, packet pipeline over loopback, config validation, TUN offload, node peer validation. |
| `NOVER_TEST_DATABASE_URL=postgres://… go test -race ./...` | Everything, including the store, the REST API, the admin dashboard (login, CSRF, headers), node sync against a real API, and `noverd` against a real API with a simulated tunnel. Each test gets its own temporary database. |
| `go test -fuzz=Fuzz… ./internal/core` | Fuzzers for every parser of untrusted input. |
| `sudo scripts/netns-test.sh` | Self-hosted client and server in network namespaces: handshake, NAT exit, DNS, throughput, roaming, server restart, path MTU, kill switch (including after a crash), privilege drop, cleanup. |
| `sudo scripts/e2e-managed.sh` | The service: API over verified TLS with PostgreSQL, a managed node, a production `noverd`. Sign-up, device registration, `no_subscription`, connect → verified, exit IP, **no packet outside the tunnel** (counted on the router), server loss → reconnecting with the kill switch blocking, recovery with re-verification, client IP absent from the node log, disconnect cleanup, logout removing the device. |
| `cd apps/android && ./gradlew testDebugUnitTest lintDebug` | Android unit tests (state machine with virtual time, verification, API client against a mock server, input validation, sealing), lint, and a render of every main screen in English and Danish (Paparazzi). |
| `cd apps/android && ./gradlew recordPaparazziDebug` | Rewrites the screen images in `app/src/test/snapshots/images` (dashboard in each state, servers with the server map, a map place opened, settings, sign-in). They are rendered on the JVM with test data, not taken on a device. |
| `cd apps/windows && dotnet test tests/Nover.Core.Tests` | The Windows app's core (runs on any OS with the .NET 8 SDK): IPC client against a fake `noverd`, line framing, view models and their state rules, input validation, pipe-server trust policy, localisation completeness. |
| `apps/windows/build.ps1` (Windows) | Restore, Release build, the tests above, and a self-contained publish of the WinUI app; `-BuildService` adds `noverd.exe`, `-Installer` the Inno Setup installer. |

CI (`.github/workflows/nover.yml`) runs gofmt, `go vet` for Linux, Windows
and macOS, staticcheck, the race tests against PostgreSQL, govulncheck,
both namespace tests, the cross-compiled builds, the Android build with its
tests and lint, and on a Windows runner the Go tests and `build.ps1
-BuildService` (app build, tests, publish, `noverd.exe`).

## Status

### Done

* NOVER protocol and engine (Noise IK, ChaCha20-Poly1305, masked headers,
  cookies, replay protection, rekeying, roaming, path MTU discovery), own
  TUN layer for Linux, macOS and Windows (Wintun).
* VPN node with privilege separation, NAT, managed mode (peer sync with
  per-entry validation, heartbeats with real host CPU load), client IPs kept
  out of logs.
* API: registration, sign-in, sessions, e-mail verification, password
  reset, password change, account deletion, devices with limits, server
  list with recommendation and favourites, tunnel configuration, connection
  check, node API, health.
* Admin dashboard: users (disable, verify, sign out, role, subscription,
  delete), devices, servers (add, edit, maintenance, rotate token, delete),
  subscriptions, audit log.
* `noverd` for Windows and Linux: sign-in, device keys sealed at rest,
  connection state machine with verification, reconnection, persistent kill
  switch, latency measurement, settings, IPC.
* Android app: sign-in/up, password reset, servers, favourites, dashboard
  states, settings, account and devices, VpnService with the Go engine.
* Windows app (WinUI 3): sign-in/up, password reset, dashboard states,
  servers and favourites, settings, account and devices, tray icon,
  notifications, English and Danish. It controls `noverd` over the pipe and
  verifies the pipe server first. Installer script (Inno Setup) that
  installs or updates the service.
* Split tunnelling on Windows (`internal/splittun`, `internal/wfp`): chosen
  programs and folders bypass the tunnel through `noverd` (process lookup,
  gVisor netstack for their TCP, a UDP relay, sockets bound to the physical
  interface; while it is on, the kill switch is a WFP filter with an
  exception for `noverd`); Settings → Split tunnelling in the app.
* Tests and CI as above; deployment files for the API, node, DNS resolver
  and `noverd`.

### Outstanding

* **Run the apps on real hardware.** The Android app has not run on a
  device or emulator; the Windows app and `noverd` on Windows have not run
  on Windows. Their kill switch, DNS and service behaviour need testing
  there before any release.
* **Payments.** Not integrated; administrators grant subscriptions.
* **Release engineering:** code signing (Windows, Android), installer
  signing, update mechanism, store listings.
* **TUN GRO on Linux:** received packets are not coalesced, which limits
  upload throughput on Linux clients (about 1.4 Gbit/s in the namespace
  test).
* **Independent security audit.** None has taken place.
* A no-logs policy, if wanted, needs operational work beyond the code (see
  [SECURITY.md](SECURITY.md#what-the-nover-service-stores)).

### Known limitations

* Switching servers while connected with the kill switch on releases the
  block for the moment the old tunnel is torn down and the new one is set
  up.
* Server load is the node's CPU usage, not bandwidth.
* Rate limits are kept per API instance.
* Revocations reach nodes within one sync interval (15 s by default).
* On Android the kill switch is the system's "Block connections without
  VPN" setting; the app explains it and links to it, but cannot turn it on
  itself.
* Windows split tunnelling decides per connection on its first packet, so
  a change applies from the next connection. Fragmented UDP, ICMP and
  incoming connections of chosen programs use the tunnel or are not
  forwarded, and chosen programs that use IPv6 need IPv6 on the ordinary
  network.
* On Windows, `wintun.dll` is the Wintun driver from wintun.net, loaded
  through NOVER's own binding. Nothing else from that project is used.
