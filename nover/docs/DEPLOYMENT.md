# Deploying NOVER

This guide sets up the NOVER service: the API with its database and admin
dashboard, one or more VPN nodes, and client builds that point at your API.
For a single personal server without accounts, see
[SELF-HOSTED.md](SELF-HOSTED.md) instead.

What you need:

* A Linux host for the API with PostgreSQL 14+ (16 is tested) and a domain
  name with a TLS certificate, for example `api.example.com`.
* One Linux host per VPN location with a public IPv4 address (IPv6 is
  optional), UDP port 51443 open, and its own DNS resolver (unbound).
* An SMTP account for e-mail verification and password reset.

**The API and a node must not run on the same host.** The connection
check works because a client's request reaches the API through the tunnel
and leaves the node from its exit address. A request for any address of the
node's own host never does that: the node delivers it locally without NAT,
so the API sees the client's tunnel address. If the API shares the node's
endpoint address, the Windows client also routes it outside the tunnel, so
the API sees the client's real address. Either way the check fails and
every connection ends in `verification_failed`. A second public address on
the node's host does not help; run the API on a separate host.

A step-by-step guide in Danish for OVHcloud (the API on a VPS-1, a node on
a VPS-3) is in [OVH-VPS.da.md](OVH-VPS.da.md). On Ubuntu 24.04,
`deploy/setup-api.sh API_DOMAIN ADMIN_EMAIL` and `deploy/setup-node.sh
API_DOMAIN SERVER_ID CC COUNTRY CITY LAT LON` run sections 1 and 2 below
(building from source on the host); running them again updates NOVER.

Build the binaries first (see [DEVELOPMENT.md](../DEVELOPMENT.md)):

```sh
cd nover
NOVER_API_BASE=https://api.example.com scripts/build.sh linux/amd64 windows/amd64
```

`NOVER_API_BASE` is compiled into `noverd`. A build without it is a
development build: the apps say so and cannot be pointed at a production
API.

## 1. API host

### Database

```sh
sudo -u postgres createuser --pwprompt nover
sudo -u postgres createdb --owner nover nover
```

### Service user, files and configuration

```sh
useradd --system --home /nonexistent --shell /usr/sbin/nologin nover-api
install -m 0755 dist/nover-api-linux-amd64 /usr/local/bin/nover-api
install -d -m 0750 -g nover-api /etc/nover

# Secret files are read by the service user and must not be readable by
# anyone else: nover-api refuses to start otherwise.
install -m 0600 -o nover-api /dev/null /etc/nover/database-url
echo 'postgres://nover:PASSWORD@127.0.0.1:5432/nover' >/etc/nover/database-url
install -m 0600 -o nover-api /dev/null /etc/nover/smtp-password
echo 'SMTP-PASSWORD' >/etc/nover/smtp-password

install -m 0600 deploy/api.env.example /etc/nover/api.env   # then edit it
```

Configuration is read from the environment (`/etc/nover/api.env` with the
systemd unit):

| Variable | Default | Meaning |
|---|---|---|
| `NOVER_ENV` | `production` | `production` or `development`. Production requires an `https://` public URL, refuses `NOVER_MAIL_DIR`, and the dashboard refuses private exit addresses. |
| `NOVER_PUBLIC_URL` | | The URL clients use, e.g. `https://api.example.com`. The connection check URL is derived from it. |
| `NOVER_LISTEN` | `:8080` | API listen address. |
| `NOVER_TLS_CERT`, `NOVER_TLS_KEY` | | Serve TLS directly. Leave unset behind a reverse proxy. |
| `NOVER_TRUSTED_PROXIES` | | Addresses/prefixes of reverse proxies whose `X-Forwarded-For` is trusted. **Required behind a proxy**, or every connection check sees the proxy's address and fails. |
| `NOVER_ADMIN_LISTEN` | `127.0.0.1:8081` | Admin dashboard address, or `off`. Keep it on loopback. |
| `NOVER_ADMIN_SECURE_COOKIE` | `true` in production | `Secure` admin cookie. |
| `NOVER_ADMIN_PUBLIC` | `false` | `true`: also serve the dashboard at `NOVER_PUBLIC_URL/admin/`, where every administrator must use two-step sign-in (`nover-api admin-2fa`). |
| `NOVER_WEBSITE_URL` | | The public website, e.g. `https://example.com`. The customer panel links to it, and Stripe's customer portal to its privacy page. |
| `NOVER_STRIPE_DIR` | | Card payments: the folder `nover-api stripe-setup` fills (`secret-key`, `webhook-secret`, optional `portal-config`; each `0600`, owned by the service user). Unset: no card payments. |
| `NOVER_DATABASE_URL` / `NOVER_DATABASE_URL_FILE` | | PostgreSQL URL, or a `0600` file containing it (preferred). |
| `NOVER_AUTO_MIGRATE` | `true` | Apply database migrations at start. |
| `NOVER_DNS` | `10.64.0.1` | DNS servers for nodes that have none of their own. |
| `NOVER_ALLOW_REGISTRATION` | `true` | `false`: only administrators create accounts. |
| `NOVER_REQUIRE_VERIFIED_EMAIL` | `false` | Require a verified e-mail before a device can connect. |
| `NOVER_TRIAL_DAYS` | `0` | New accounts get a subscription for this many days. |
| `NOVER_FREE_ACCESS` | `false` | `true`: every enabled account without an active subscription may connect, on the plan "NOVER Gratis" (no end date, `NOVER_DEFAULT_MAX_DEVICES` devices). It is the default of the dashboard's free access setting, which overrides it once set; turning access off takes it away within one node sync. The admin overview shows when it is on, and `GET /v1/public/info` tells the website. |
| `NOVER_DEFAULT_MAX_DEVICES` | `5` | Device limit for accounts without an active subscription. |
| `NOVER_SMTP_HOST`, `_PORT` (587), `_USER`, `_PASSWORD_FILE`, `_FROM` | | Mail transport: STARTTLS (required) on 587, implicit TLS on 465, certificates verified. Without it, verification and reset codes cannot be sent; the log and the admin dashboard say so. |
| `NOVER_MAIL_DIR` | | Development only: write mails as files into this directory. |
| `NOVER_LOG_LEVEL` | `info` | `debug`, `info`, `warn`, `error`. Logs never contain passwords, tokens, keys or client IP addresses. |

### TLS reverse proxy

Run nover-api on `127.0.0.1:8080` and terminate TLS in front of it. With
Caddy:

```
api.example.com {
    reverse_proxy 127.0.0.1:8080
}
```

Set `NOVER_TRUSTED_PROXIES=127.0.0.1,::1`. Do not expose port 8080 or 8081.

### Start it and create an administrator

```sh
install -m 0644 deploy/nover-api.service /etc/systemd/system/
systemctl daemon-reload
systemctl enable --now nover-api
journalctl -u nover-api -f

# Administrator account. With empty stdin a password is generated and printed;
# pipe one line into it to choose your own.
systemd-run --pipe --wait -p User=nover-api -p EnvironmentFile=/etc/nover/api.env \
    /usr/local/bin/nover-api create-admin -email you@example.com </dev/null
curl https://api.example.com/v1/health

# A new password for any account (without SMTP there is no reset by e-mail).
# read -s keeps it off the screen and out of the shell history. The account
# is signed out everywhere.
read -rsp 'New password: ' PW; echo
printf '%s\n' "$PW" | systemd-run --quiet --pipe --wait -p User=nover-api \
    -p EnvironmentFile=/etc/nover/api.env \
    /usr/local/bin/nover-api set-password -email you@example.com
unset PW
```

### Admin dashboard

The dashboard shows users, devices, servers (with live heartbeat data),
subscriptions, plans and prices, codes, payments, settings and the audit log
of administrator actions. It is served in two places:

* On `127.0.0.1:8081` (`NOVER_ADMIN_LISTEN`), reached through SSH:

  ```sh
  ssh -L 8081:127.0.0.1:8081 api-host
  # open http://localhost:8081/admin/ in Firefox or a Chromium-based browser
  ```

  These browsers treat `localhost` as a secure origin, so the `Secure`
  session cookie works over the tunnel.

* With `NOVER_ADMIN_PUBLIC=true`, also at `https://api.example.com/admin/`.
  There every administrator must have two-step sign-in (TOTP, an
  authenticator app); accounts without it are refused, also with the right
  password. Set it up from a shell on the server:

  ```sh
  systemd-run --pipe --wait -p User=nover-api -p EnvironmentFile=/etc/nover/api.env \
      /usr/local/bin/nover-api admin-2fa -email you@example.com
  ```

  The command draws a QR code in the terminal (and prints the key for typing
  in), and saves the key only after a code from the app matches. Running it
  again replaces the key (a new phone); `-off` removes it. Either way the
  account's dashboard sessions end. Codes are checked with one step of clock
  tolerance and each code works once. Sign-in has a rate limit per address
  and per account, and five wrong codes end the attempt.

The dashboard's settings page overrides `NOVER_FREE_ACCESS` (free access on,
off, or the server default) and opens and closes sales.

### Card payments (Stripe) and the customer panel

`/konto/` on the API's address is a customer panel in Danish: sign up and
sign in, buy a subscription by card, redeem codes, rename and remove
devices, change password, download one's data and delete the account. The
terms of sale are at `/konto/vilkaar` (a template that matches how NOVER
works; have it checked before selling).

Payments go through Stripe Checkout and the Stripe customer portal; NOVER
never sees card numbers. To connect a Stripe account, run as root on the
API host:

```sh
sudo nover-api stripe-setup
```

It reads `NOVER_PUBLIC_URL` and `NOVER_WEBSITE_URL` from
`/etc/nover/api.env`, asks for the secret key without showing it, shows the
account and mode (test or live; live must be confirmed by typing `LIVE`),
creates the webhook endpoint `https://api.example.com/v1/stripe/webhook`
(replacing one it made before) and a customer portal configuration, saves
`secret-key`, `webhook-secret` and `portal-config` in `/etc/nover/stripe`
(owner `nover-api`, mode 0600), adds `NOVER_STRIPE_DIR` to the env file and
restarts the API. Start with the test key: Checkout then takes the test card
4242 4242 4242 4242 and no money moves. Run the command again with the live
key to go live. A restricted key (`rk_...`) works if it may read the account
and write customers, Checkout sessions, subscriptions, billing portal
sessions and configurations and webhook endpoints, and read invoices.

Customers can buy once Stripe is set up, the seller details (name, address,
e-mail; CVR if there is one) are filled in, a plan is for sale, and sales are
opened in the dashboard's settings. Prices are total prices in kroner; Stripe
Tax is not used, so if the business must charge VAT, the prices must include
it. How it works:

* Checkout runs in subscription mode with the plan's price inline, so a
  price change in the dashboard applies to new purchases only.
* Stripe's events are verified with the signing secret and handled once;
  for every event NOVER reads the subscription back from Stripe, so late or
  repeated events cannot leave an old state. Access runs to the end of the
  paid period plus three days, so a renewal Stripe retries does not cut
  anyone off at once.
* A customer with active code time who buys has the first charge put off to
  the end of the code time.
* Cancelling (in the customer portal) stops renewal; access runs out at the
  end of the period. Deleting an account cancels its Stripe subscription
  first, from the app, the panel and the dashboard alike.
* An event from the other mode (live events at a test key, or the reverse)
  is ignored.

## 2. VPN node

Repeat for every location. On the node, as root:

```sh
install -m 0755 dist/nover-linux-amd64 /usr/local/bin/nover
install -d -m 0700 /etc/nover
nover genkey >/etc/nover/server.key && chmod 600 /etc/nover/server.key
nover pubkey </etc/nover/server.key          # the node's public key
```

### Register the node in the API

In the admin dashboard (**Servers → Add server**) or on the API host:

```sh
nover-api server add -id dk-cph-1 -country-code DK -country Denmark -city Copenhagen \
    -endpoint vpn-dk-cph-1.example.com:51443 -public-key NODE_PUBLIC_KEY \
    -exit-ipv4 203.0.113.10 [-exit-ipv6 2001:db8::10] [-dns 10.64.0.1] \
    [-latitude 55.6761 -longitude 12.5683]
```

* `-exit-ipv4` / `-exit-ipv6` must be the address the node's traffic leaves
  from (its public address with `nat = "masquerade"`, or `snat_ipv4` with
  SNAT). The connection check recognises NOVER traffic by this address;
  if it is wrong, every connection ends in `verification_failed`.
* `-latitude` / `-longitude` (decimal degrees, both or neither) place the
  server on the world map in the apps. Use the location of the data centre
  the node actually runs in. A server without them is listed normally but
  does not appear on the map; nothing is derived from the IP address.
* The command prints the **node token** once. Store it on the node:

```sh
install -m 0600 /dev/null /etc/nover/node-token
echo 'nvn_…' >/etc/nover/node-token
```

Rotate it with `nover-api server token -id dk-cph-1` (or in the dashboard);
the old token stops working immediately.

### Node configuration

`/etc/nover/server.toml` (mode 0600):

```toml
[server]
private_key_file = "/etc/nover/server.key"
listen_port = 51443
interface = "nover0"
# The node's tunnel addresses. They must lie in the API's address pools
# (10.64.0.0/10 and fd6e:6f76:6572::/64); clients get addresses from the
# same pools.
address = ["10.64.0.1/10", "fd6e:6f76:6572::1/64"]
nat = "masquerade"
user = "nobody"

[managed]
api_url = "https://api.example.com"
node_token_file = "/etc/nover/node-token"
# sync_interval = 15        # seconds between peer list polls (5-3600)
# heartbeat_interval = 30   # seconds between heartbeats (5-80)
# ca_file = "/etc/nover/ca.pem"   # only for a private CA
```

In managed mode the node takes its peers from the API; `[[peer]]` entries
are optional and win over API peers with the same key or address. Client IP
addresses are not written to the log (set `log_peer_addresses = true` in
`[server]` only for debugging).

### DNS resolver

Clients use `10.64.0.1` (the node's tunnel address) for DNS:

```sh
apt install unbound
install -m 0644 deploy/unbound-nover.conf /etc/unbound/unbound.conf.d/nover.conf
systemctl restart unbound
```

The configuration answers only tunnel clients and logs no queries.

### Firewall and start

Allow UDP 51443 in (and keep the API host reachable outbound on 443):

```sh
nft add rule inet filter input udp dport 51443 accept   # if your input policy is drop
install -m 0644 deploy/nover-server.service /etc/systemd/system/
systemctl daemon-reload
systemctl enable --now nover-server
journalctl -u nover-server -f
```

Within one heartbeat the server shows as **online** in the dashboard
(`nover-api server list`). Load is the host's CPU usage; nothing else is
measured or invented.

Taking a node out of service: set it to **maintenance** (apps show it as
unavailable and do not connect to it) or **disabled** (the node receives an
empty peer list and existing tunnels end).

## 3. Clients

CI (`.github/workflows/nover.yml`) also builds the Windows installer and an
Android APK for the API named in `NOVER_RELEASE_API_BASE` at the top of
that workflow. They are the run's artifacts `nover-windows-installer` and
`nover-android-test-apk`, and, once every job has passed, the files of the
GitHub pre-release `nover-nyeste`. The installer is not code-signed, so
Windows SmartScreen warns before it runs. The APK is debug-signed with the
runner's key, which differs per run: remove the old app before installing a
newer one, and sign store releases with your own key (below).

### Windows

The installer in `apps/windows/installer` packages the app, `noverd.exe`
and `wintun.dll` (amd64, from <https://www.wintun.net>; verify its signature
and checksum) and registers the service. Build `noverd.exe` with your API
address, or the app runs as a development build:

```powershell
powershell -ExecutionPolicy Bypass -File apps\windows\build.ps1 -BuildService -ApiBase https://api.example.com
# put wintun.dll into apps\windows\out\service, then add -Installer
```

The installer runs:

```powershell
noverd.exe install      # elevated; creates and starts "NoverService"
noverd.exe uninstall
```

The service log is `%ProgramData%\NOVER\noverd.log`.

### Linux (noverd)

```sh
install -m 0755 dist/noverd-linux-amd64 /usr/local/bin/noverd
groupadd --system nover && usermod -aG nover USER      # who may control the VPN
install -m 0644 deploy/noverd.service /etc/systemd/system/
systemctl daemon-reload && systemctl enable --now noverd
```

### Android

Build a release with the API URL baked in and sign it with your key:

```sh
cd apps/android
scripts/build-engine.sh
./gradlew assembleRelease -Pnover.apiBaseUrl=https://api.example.com
```

## 4. Website

`web/` is a static site in Danish: what NOVER does, the live server list
and map, downloads, questions and answers, and a privacy policy written from
[SECURITY.md](../SECURITY.md#what-the-nover-service-stores). It sets no
cookies, loads nothing from third parties, and makes no claim the code does
not back (no "no-logs", no audit, no invented servers or speeds).

The server list comes from `GET /v1/public/servers` (country, city,
location and status only), so the API must be a version that has it. The
price section, the FAQ answer on prices and the sign-up hints follow
`GET /v1/public/info`: while sales are open they show the plans and prices
from `GET /v1/public/plans` with links to buy in the customer panel (and say
so when Stripe is in test mode); while free access is on they say NOVER is
free during development; with neither they say there is no subscription to
buy yet. If the API cannot be reached, they point to the customer panel.
`deploy/setup-web.sh` renders the pages with `web/render.py` and serves
them with Caddy and HTTPS:

```sh
sudo bash setup-web.sh example.com api.example.com contact@example.com
```

* `example.com` and `www.example.com` need A records to the host; `www`
  redirects. The site can run on a VPN node (it is static and light) or any
  other host, but not in the same Caddyfile as the API: the script refuses
  to overwrite a Caddyfile it did not write.
* Caddy writes no access log for the site. The headers include a
  Content-Security-Policy that allows scripts and styles from the site only,
  and requests only to the API.
* `NOVER_WEB_OWNER="Name"` names the data controller in the privacy policy.
  Add it before selling anything; the seller details in the dashboard are
  what the terms of sale show.
* The download page offers the newest `NOVER-Setup-*.exe` and `*.apk` in
  `/opt/nover/downloads`, with size and SHA-256; without them it says test
  builds are given on request. The script fills that folder itself. Once all
  CI jobs pass, CI replaces the GitHub pre-release `nover-nyeste` with the
  Windows installer, the Android APK and `SHA256SUMS` (only for the
  repository's own branches, and only when `NOVER_RELEASE_API_BASE` is set).
  Each run of the script fetches those files again if they changed, checks
  them against `SHA256SUMS` and replaces the ones it fetched before. Files
  placed in the folder by hand are kept. `NOVER_WEB_RELEASE=` (empty) turns
  the fetching off. Run the script again to publish a newer build.

## 5. Operations

* **Backups:** back up the PostgreSQL database (with sales, it holds the
  payment records; Stripe keeps its own). Node private keys live only
  on the nodes; a lost node key means adding the node again with a new key.
* **Updates:** `nover-api` applies migrations at start
  (`NOVER_AUTO_MIGRATE`). Update nodes one at a time; clients reconnect.
* **Monitoring:** `GET /v1/health` on the API; the dashboard shows each
  node's status and last heartbeat, and warns when no node is online.
* **Capacity:** `nover bench -download URL` on a node measures the tunnel
  throughput its CPU reaches (client and server both run locally, so the
  figure is conservative), server-side handshakes per second, memory per
  device and, with `-download`, the node's download speed over 4 parallel
  connections. It ends with an estimate of concurrent users. It changes
  nothing but loads every core for about 20 seconds.
* **Data kept:** see [SECURITY.md](../SECURITY.md#what-the-nover-service-stores).
  Do not advertise a "no-logs" policy unless your hosting, reverse proxy,
  firewall and operational practices also keep no logs, and an independent
  review has confirmed it.
