<p align="center">
  <img src="brand/nover-hero.png" alt="NOVER" width="720">
</p>

<p align="center"><strong>Privacy. Without compromise.</strong></p>

NOVER is a VPN service: Windows and Android apps, a backend for accounts,
devices, subscriptions and servers, VPN nodes, and an admin dashboard. The
tunnel uses NOVER's own protocol (Noise IK, X25519, ChaCha20-Poly1305,
BLAKE2s over UDP with masked headers), written in Go. It is not WireGuard and
contains no WireGuard code.

> **Status: in development.** There is no public NOVER service yet, and no
> NOVER server locations exist until an operator deploys nodes. The apps
> show only servers that are registered in the API and report heartbeats;
> they invent no locations, speeds or statistics. Builds without an API URL
> say that they are development builds. NOVER has **not** had an
> independent security audit.

## What is in this repository

| Component | Path | State |
|---|---|---|
| VPN protocol and engine | `internal/core`, `internal/tunnel`, `internal/udp`, `internal/netcfg` | Implemented; unit, fuzz and end-to-end tested on Linux. |
| VPN node (`nover server`) | `cmd/nover` | Implemented; managed mode syncs peers from the API. |
| API (`nover-api`) | `cmd/nover-api`, `internal/api`, `internal/store` | Implemented: accounts (argon2id), sessions, e-mail verification, password reset, devices, servers, favourites, subscriptions, node API, connection check. |
| Admin dashboard | `internal/admin` | Implemented: users, devices, servers, subscriptions, plans and prices, codes, payments, settings, audit log. On the API's address (`/admin/`) with mandatory two-step sign-in (TOTP). |
| Customer panel and payments | `internal/api` (`/konto/`), `internal/billing` | Implemented: Danish web panel to sign up, buy a subscription by card (Stripe Checkout, automatic renewal, customer portal), redeem codes, manage devices, export data and delete the account; terms of sale. Tested against a fake Stripe; not yet run against Stripe itself. |
| Client service (`noverd`) | `cmd/noverd`, `internal/daemon` | Implemented for Windows and Linux; end-to-end tested on Linux. |
| Windows app (WinUI 3) | `apps/windows` | Implemented; core unit tested, built in CI on Windows; not yet run on a Windows desktop. Includes split tunnelling (chosen programs and folders bypass the VPN, e.g. games): process lookup and the kill switch exception tested on CI's Windows runners. |
| Android app (Compose) | `apps/android` | Built and unit tested; connects and verifies on a real tablet. Also: security check, app lock, hide content (no screenshots / recents preview), split tunnelling, local connection history, help page, Quick Settings tile and home screen widget — unit and screenshot tested, not yet tried on a device. |
| Self-hosted CLI | `cmd/nover` | `nover up` / `nover server` without accounts ([docs/SELF-HOSTED.md](docs/SELF-HOSTED.md)). |
| Website | `web` | Static Danish site: features, live server list and map (from `GET /v1/public/servers`), download buttons for the newest app builds, FAQ, privacy policy. Prices (`GET /v1/public/plans`) and sign-up text follow the API's settings (`GET /v1/public/info`), with links to buy in the customer panel. No cookies or third-party requests. Deployed with `deploy/setup-web.sh`. |

Customers buy subscriptions by card in the customer panel once the operator has connected a Stripe account (`nover-api stripe-setup`) and opened sales; administrators can also grant subscriptions and make redeem codes.

## How a connection works

1. You sign in. The app creates a key pair on the device and registers only
   the public key; the private key never leaves the device.
2. When you connect, the app gets the server's key and your tunnel
   addresses from the API, routes all IPv4 and IPv6 traffic into the tunnel,
   and (on desktop) turns on the kill switch.
3. After the handshake it requests a check URL **through the tunnel**. Only
   if the API sees the request arrive from the selected NOVER server's exit
   address does the app show **Connected**. Otherwise it shows an error:
   *"Tunnel established but traffic could not be verified."*

Details: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## Documentation

* [DEVELOPMENT.md](DEVELOPMENT.md): building, running locally, tests, what
  is finished and what is not.
* [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md): running the API, nodes and
  client builds.
* [docs/OVH-VPS.da.md](docs/OVH-VPS.da.md): step-by-step setup on two
  OVHcloud VPSs (API on a VPS-1, node on a VPS-3), in Danish.
* [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md): components, data model and
  flows.
* [SECURITY.md](SECURITY.md): threat model, what is stored, limits.
* [docs/API.md](docs/API.md) and [docs/IPC.md](docs/IPC.md): REST API and
  the app ↔ `noverd` protocol.
* [PLAN.md](PLAN.md): protocol design and wire format.
* [brand/](brand/): logo files and design tokens.

## Quick start (development)

```sh
cd nover
go test ./...                                   # unit tests (no database)
NOVER_TEST_DATABASE_URL=postgres://… go test -race ./...   # everything
sudo scripts/e2e-managed.sh                     # full stack in network namespaces
```

See [DEVELOPMENT.md](DEVELOPMENT.md) for the local API, the apps and the
admin dashboard.
