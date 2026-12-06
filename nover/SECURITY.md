# NOVER security notes

This document describes what NOVER is designed to protect against, how, and
where its limits are. NOVER is in development. **It has not had an
independent security audit.** Its building blocks are well studied (the
Noise IK handshake pattern and primitives from `golang.org/x/crypto`), but
this implementation is new code.

The first part covers the tunnel. The [service](#the-nover-service) (API,
apps, `noverd`, admin dashboard) follows below.

## What NOVER protects

| Threat | Protection |
|---|---|
| Eavesdropping on the network path (Wi-Fi, ISP, transit) | All tunneled packets are encrypted and authenticated with ChaCha20-Poly1305 under per-session keys. |
| Tampering, injection, truncation | Every packet carries a 16-byte Poly1305 tag over the payload and header. Packets with a bad tag are dropped silently. |
| Replay of data packets | 64-bit counters plus an 8128-entry sliding window. Each counter is accepted at most once, and anything older than the window is dropped. |
| Replay of handshakes | The initiation carries an encrypted timestamp. The server requires it to strictly increase per client and rate-limits initiations per client (20 ms). |
| Impersonating the server or a client | Noise `IK`: both sides prove possession of their static X25519 key. A client only completes a handshake with the server key in its config, and the server only accepts public keys listed as peers. |
| Compromise of long-term keys later on (forward secrecy) | Session keys come from ephemeral X25519 keys and are rotated every 120 s (or after 2^60 messages). Old session keys are erased, and sessions are hard-expired after 180 s. A stolen static key does not decrypt recorded past traffic. |
| A client spoofing other clients' tunnel addresses | The server drops decrypted packets whose source address is outside that peer's `allowed_ips`, and routes return traffic only by `allowed_ips`. |
| Handshake CPU exhaustion (DoS) | Checks run cheapest first, and X25519 only happens after all of them: (1) the masked header must be structurally valid; (2) a MAC1 keyed with the server's public key, so random traffic is rejected at the cost of one BLAKE2s; (3) under load, a MAC2 cookie bound to the sender's IP and port, which proves the sender can receive at that address (cookie replies are encrypted, cost no DH, and are never larger than the request); (4) per-source token buckets (/64 for IPv6) and a bounded queue. |
| Amplification / reflection | No reply is ever larger than the packet that caused it, and unauthenticated packets get no reply at all (except cookie replies under load, which are smaller than the request). |
| Port scanning and fingerprinting | The server never answers anything without a valid MAC1, which requires knowing its public key. Every byte on the wire looks random: headers and ephemeral keys are XORed with a keystream derived from the server public key, there are no magic bytes, and handshake sizes are randomized. |
| Leaks when the tunnel drops | Optional fail-closed kill switch: firewall rules (nftables/iptables, pf, Windows Firewall block rules) that let only tunnel traffic and the encrypted UDP flow to the server out. They also stay in place if NOVER crashes. |
| DNS leaks | DNS is pointed at resolvers through the tunnel. With the kill switch on, DNS outside the tunnel is blocked. On Windows it is blocked whenever the tunnel sets DNS servers. |
| Local attackers (other users on the machine) | Config files with keys must be `0600` (Unix) or not readable by broad groups (Windows ACL), or NOVER refuses to start. The control socket is owner-only (`0600`, in a `0700` directory or under an ACL limited to Administrators and SYSTEM). |
| Exploitation of the server's packet path | Privilege separation: the packet engine (which parses all untrusted input) runs as an unprivileged user with no capabilities, `no_new_privs`, and no access to the config file. Only the setup parent runs as root, and it parses no network input. The provided systemd unit sandboxes the parent as well. All parsers are fuzzed. |

### Key handling

* Private keys are only ever read from 0600 files (or ACL-restricted files on
  Windows) and are wiped from memory after use. That covers the static key
  copies, ephemeral keys, the chaining key and hash, the raw transport keys,
  and the expanded keys inside the AEAD objects when a session ends or
  NOVER shuts down.
* Keys, plaintext and packet contents are never logged. Logs contain only
  shortened public keys, addresses and counters. The integration test
  verifies that private keys never appear in the logs.
* The server passes its private key to the unprivileged engine over a pipe,
  never in arguments or the environment.
* Key and MAC comparisons are constant-time.
* X25519 results that are all zero (low-order points) are rejected.

### Cryptographic construction

* Handshake: `Noise_IK_25519_ChaChaPoly_BLAKE2s`, prologue `nover-v1`.
  Tests cross-check the implementation byte for byte against
  `github.com/flynn/noise` in both directions.
* Transport: ChaCha20-Poly1305 with nonce = 32 zero bits followed by the
  64-bit little-endian counter. The associated data is the 16-byte
  (unmasked) header. Keys are never reused across sessions.
* Header masking: ChaCha20 keyed with `BLAKE2s("nover-v1 mask" || server
  public key)`, using the datagram's trailing 12 bytes (an AEAD tag or a MAC)
  as the nonce. **This is obfuscation, not encryption.** Anyone who knows the
  server public key can unmask headers, but cannot read or forge packets.

## What NOVER does NOT protect against

* **Traffic analysis.** Packet timing, sizes (padding only rounds to 16 bytes
  by default) and volume remain visible. An observer can tell that you are
  talking to your VPS and roughly how much.
* **Determined censorship.** Masking defeats simple fingerprinting by fixed
  bytes. A censor who knows the server public key, or who blocks unknown UDP,
  can still block NOVER. There is no TCP/TLS fallback and no traffic shaping.
* **A compromised endpoint.** Malware on the client or a compromised VPS sees
  all traffic. The VPS (and its hosting provider) sees your traffic in
  plaintext as it exits to the internet, just like any VPN exit. Use
  end-to-end encryption (HTTPS) as usual.
* **The destination sites.** They see the VPS (or your range's) address.
  Browser fingerprinting, cookies and logins still identify you.
* **Availability.** Anyone who can drop packets on the path, or flood the
  VPS's bandwidth, can stop the tunnel. NOVER only protects the CPU from
  handshake floods.
* **Quantum computers.** X25519 is not post-quantum. Traffic recorded today
  could be decrypted by a future quantum computer. There is no PSK or
  hybrid-PQ mode yet.
* **Theft of a client key.** Whoever holds a device's private key can
  connect as that device until it is removed: in the service, remove the
  device in the app or the admin dashboard (nodes drop it within one sync
  interval); in self-hosted mode, remove its `[[peer]]` and restart the
  server. Use one key per device.
* **Leaks without the kill switch.** If the kill switch is off and the tunnel
  is down, traffic flows normally outside the tunnel. Programs that bind to a
  specific interface may also bypass the routes. Enable `kill_switch` if this
  matters to you.
* **The Linux client's DNS fallback.** On systems without systemd-resolved,
  `/etc/resolv.conf` is rewritten. Software that watches the file, such as
  NetworkManager, may change it back while connected. The kill switch still
  blocks DNS outside the tunnel in that case.

## Platform caveats

* The Linux client and server are tested end to end in network namespaces.
  The **macOS and Windows clients are compiled and statically checked but not
  yet tested on real systems**, so verify their kill switch and DNS behaviour
  yourself before relying on them.
* The Windows kill switch uses Windows Defender Firewall. It only works while
  the firewall service runs: NOVER enables any disabled firewall profile
  while connected and restores it afterwards. NOVER cannot enforce it
  against an administrator who changes firewall settings, or against software
  that installs its own WFP filters. With split tunnelling on, the kill
  switch rule is a Windows Filtering Platform filter instead (see "Client
  service and apps"); it does not depend on the firewall profiles, and it
  is persistent like the firewall rules.
* The macOS kill switch is a pf anchor under `com.apple/`. It depends on the
  stock `/etc/pf.conf` evaluating `com.apple/*` anchors, which is the default.

## The NOVER service

### Accounts, sessions and tokens

* Passwords are 10 to 128 characters and stored as argon2id hashes
  (19 MiB, 2 passes, per-password salt; verification is constant-time).
  Hashes with older parameters are upgraded at the next sign-in.
* Session (`nvs_`), customer panel (`nvw_`), admin (`nva_`) and node
  (`nvn_`) tokens carry 256 random bits. The database stores only their
  SHA-256 hashes, so a database leak does not hand out working tokens. App
  sessions expire after a year, or after 90 days unused; customer panel
  sessions after 30 days, or 7 days unused; admin sessions after 12 hours,
  or 1 hour unused. Changing the password signs out every other session.
* Administrators can have two-step sign-in (TOTP, RFC 6238, 160-bit key,
  6 digits, 30 s, one step of clock tolerance). A code is accepted once: the
  last used time step is stored and older or equal steps are refused. Wrong
  codes are rate-limited per account, and an attempt ends after five. The key
  is set up only from a shell on the server (`nover-api admin-2fa`), never
  through the web. It is stored unencrypted in the database, like the
  password hashes, so a database leak needs a key rotation.
* Redeem codes have 16 characters from a 31-character alphabet (about 79
  bits); only their hash and last four characters are stored, and redeeming
  is rate-limited per account and address.
* E-mail verification and password reset codes are random, stored hashed,
  valid for 30 minutes, and void after 5 wrong attempts.
* Sign-in, sign-up, code requests and device creation are rate-limited per
  e-mail address and per client address. Sign-in errors do not reveal
  whether an account exists.
* All input is validated (lengths, formats, address ranges, key validity
  including low-order X25519 points) before it reaches the database, and SQL
  uses parameters only. Errors returned to clients carry a code and a short
  message, never internal details.

### What the NOVER service stores

| Stored | Where | Why |
|---|---|---|
| E-mail, password hash, role, verification and disabled timestamps | API database | The account. |
| Session token hashes, a client label such as "NOVER for Windows", creation, last use, expiry | API database | Signed-in sessions; shown in the account's session list. |
| Device name, platform, **public** key, tunnel address index | API database | Which keys may connect, and their tunnel addresses. |
| Subscription status, plan, end date, administrator note; for card subscriptions also the Stripe subscription id, its status and whether it is cancelled | API database | Access control and renewal. |
| Stripe customer id; paid invoices (Stripe invoice id, plan, amount, currency, date) | API database | Linking payments to accounts, and the dashboard's payment list. After account deletion the payments stay, without the account (bookkeeping). |
| Redeemed codes (hash, last four characters, who and when) | API database | A code works once. |
| Handled Stripe event ids and types | API database, 30 days | Each event is acted on once. |
| Dashboard settings (free access, sales open, seller details) | API database | Operator settings. |
| Favourite servers | API database | User preference. |
| Per server: aggregate peer counts, total bytes, CPU load, uptime, version | API database | Server status (latest heartbeat only, overwritten each time). |
| Administrator actions | API database (`audit_log`) | Accountability for admin changes. |

Not stored anywhere by NOVER: which user connected when or to which server,
connection durations, traffic, DNS queries, websites, or users' IP
addresses. Concretely:

* The API sees the address of every request (it is how the connection check
  works and how rate limits are keyed). It keeps it only in memory, in rate
  limiter buckets that are dropped once they have refilled (at most about an
  hour), and never logs it.
* A node must know each connected device's current address in memory to
  send packets back. It is not written to disk, and in managed mode it is
  not logged either (`log_peer_addresses = false`).
* Node DNS resolvers are configured without query logging
  (`deploy/unbound-nover.conf`).

What NOVER cannot promise on its own: your hosting providers, reverse
proxy, firewall, mail provider and operating system may log. That is why
NOVER makes **no "no-logs" claim**. Operators should only make one after
their whole setup supports it and an independent review has confirmed it.

### Connection verification

An app reports **Connected** only after (1) the Noise handshake with the
selected server completed and (2) a request to the API's check URL, sent
through the tunnel, arrived from that server's registered exit address. The
check retries three times; if it still fails, the app shows an error and
tears the tunnel down. It repeats after every reconnection.

The check proves that the client's own traffic leaves through the selected
server at that moment. It cannot see programs that deliberately bypass the
system routes; on desktop the kill switch blocks those.

### Client service and apps

* **Windows:** `noverd` runs as a LocalSystem service and does everything
  privileged. The app runs as the user and talks to it over a named pipe
  whose ACL allows SYSTEM and Administrators full access and interactive
  users read/write; remote clients are rejected. `noverd` refuses to start
  if another process already holds the pipe name. Before it sends anything,
  the app checks the process serving the pipe: its account must be
  LocalSystem. Windows usually does not let a standard user read a
  LocalSystem process's account; then the pipe must be owned by SYSTEM or
  Administrators and be served from session 0 (the services session), which
  a non-administrator cannot arrange. An installed app also requires the
  server to be the `noverd.exe` next to it. Otherwise it shows "The NOVER
  service could not be verified" and sends nothing. Because interactive
  users have write access, they can open further instances of the pipe;
  such an instance is served from their own session and account, so the
  check rejects it. These checks have not yet been exercised on Windows.
* **Split tunnelling (Windows)** lets programs and folders the user picks
  bypass the VPN, mainly so games and their downloads can use the ordinary
  connection. Windows routes by destination, not by program, so `noverd`
  does it itself (`internal/splittun`): for each new TCP connection or UDP
  socket in the tunnel it asks Windows which process owns it (the iphlpapi
  connection tables and the process's image path). A chosen program's TCP
  connections are terminated in a user-space TCP/IP stack inside `noverd`
  (gVisor's netstack) and opened again by `noverd` on the physical network
  interface (`IP_UNICAST_IF`); its UDP is relayed through one such socket
  per program socket. This traffic is not encrypted, shows the user's own
  IP address and is not stopped by the kill switch; the app says so.
  * Nothing lets a connection past a Windows Defender Firewall block rule:
    a WFP "hard permit" for `noverd.exe` in a higher sublayer did not (it
    was tried on GitHub's Windows runner, and the firewall rule still
    blocked). So while split tunnelling is on, the kill switch rule (the
    same local and remote addresses) is a WFP block filter in NOVER's own
    sublayer (`internal/wfp`), next to a higher-weight permit for
    `noverd.exe` running as LocalSystem or as an elevated administrator; a
    user's unelevated copy of `noverd.exe` does not match it. The filters
    are persistent, like the firewall rules: if `noverd` dies they stay
    until it starts again or `noverd cleanup` runs. While the tunnel is up
    the routes still send `noverd`'s own traffic (to the server and the
    API) through the tunnel; the permit lets its sockets that are bound to
    the physical interface out. The DNS leak protection stays a firewall
    rule, and DNS (port 53) always uses the tunnel, also for chosen
    programs.
  * Anything that cannot be attributed to a chosen program stays in the
    tunnel: unknown owners, failed lookups, IP fragments, ICMP and IPv6
    packets with extension headers. Programs in the Windows folder (which
    holds the DNS client service, so name lookups stay in the tunnel) or in
    NOVER's folder cannot be chosen, nor whole drives or network shares; at
    most 64 entries. A folder covers every program inside it.
  * Decisions are made per connection on its first packet, and the list
    applies from the next connect. A UDP socket's owner is checked again
    every 10 seconds, in case its port was reused by another program.
    Incoming connections to chosen programs are not forwarded, and a chosen
    program that connects over IPv6 needs IPv6 on the ordinary network.
  * The process lookup and the WFP kill switch with its `noverd`
    exception are tested on GitHub's Windows runners; split tunnelling has
    not yet been tried on a Windows desktop.
* **Linux:** `noverd` runs as root; its socket is `0660` root:`nover`.
* Anyone who may use the pipe or socket (any interactive user on Windows,
  members of `nover` on Linux) can connect, disconnect, sign in and sign
  out. On a shared computer, all its users share the NOVER account signed
  in there.
* Device private keys never leave the device: DPAPI-sealed in a file only
  SYSTEM and Administrators can open (Windows), a `0600` root-only file
  (Linux), AES-256-GCM under an Android Keystore key (Android). Session
  tokens are kept the same way.
* The API address is compiled into production builds and cannot be changed
  at run time. TLS certificates are validated against the system store;
  Android release builds trust only system CAs and refuse cleartext.
  Development builds say so in the app and accept plain HTTP only to
  loopback and private addresses.

### Android app

* **App lock** asks for biometrics or the device credential through the
  system prompt when the app opens and after 30 seconds in the background.
  It guards the app's screens only: the VPN keeps running while the app is
  locked, and the tile, widget and notification can still connect or
  disconnect (the tile asks for the screen lock first on a locked phone).
  It needs a device screen lock and is not an extra layer of encryption.
* **Hide content** sets `FLAG_SECURE` (no screenshots or screen recording,
  blank recent-apps preview). With the app lock on, Android 13+ also hides
  the recent-apps preview.
* **Split tunnelling** lets apps the user picks bypass the VPN
  (`addDisallowedApplication`); their traffic is not protected and the app
  says so. NOVER itself is never excluded. The choice applies when a tunnel
  starts. With Android's "Block connections without VPN" on, excluded apps
  may lose connectivity.
* **Connection history** is a file in the app's no-backup storage: start
  and end times, server, data counters and an error code per attempt. It
  holds no IP addresses, is never sent anywhere, can be turned off (which
  deletes it) and is deleted on sign-out.
* **Security check** reads only what the app and Android expose: tunnel
  state, always-on / lockdown (Android 10+, while connected), DNS mode and
  Private DNS, excluded apps, device screen lock and the app's own settings.
  It cannot see other apps' VPN settings or network traffic.
* The **Quick Settings tile** and **widget** show the state the app
  publishes; "Protected" appears only after the check through the tunnel
  passed.

### Public server list and website

`GET /v1/public/servers` needs no sign-in and answers any origin
(`Access-Control-Allow-Origin: *`), so the website can show the real server
list. It returns only each enabled server's id, country, city, status and
map coordinates: never its endpoint, public key, load or traffic. The
response is cached for 15 seconds, so repeated requests do not reach the
database.

`GET /v1/public/info` is public in the same way and returns only three
settings: whether sign-up is open, whether free access is on, and whether
sales are open. `GET /v1/public/plans` returns the plans for sale with their
prices.

With `NOVER_FREE_ACCESS=true`, anyone who signs up can use the VPN servers
without a subscription. That is the operator's choice; account limits,
rate limits and disabling an account still apply.

The website (`web/`, served by `deploy/setup-web.sh`) is static. It sets no
cookies, loads nothing from other origins, and its Content-Security-Policy
allows scripts, styles and images only from itself and connections only to
the API. Its Caddy site writes no access log.

### Admin dashboard

The dashboard listens on `127.0.0.1` by default and is meant to be reached
through SSH. With `NOVER_ADMIN_PUBLIC=true` it is also served at `/admin/`
on the API's public address; there every administrator must use two-step
sign-in, an account without it is refused even with the right password, and
the sign-in rate limits key on the client address from the trusted proxy.
It uses separate admin sessions, `Secure`, `HttpOnly`, `SameSite=Strict`
cookies, a CSRF token on every form, an `Origin` / `Sec-Fetch-Site` check, a
Content-Security-Policy without scripts, and `X-Frame-Options: DENY`.
Destructive actions need the target typed out, and every change is written
to the audit log. Codes are shown once, when they are made.

### Payments

Card payments run through Stripe Checkout and the Stripe customer portal:
card data goes to Stripe only, and NOVER handles no card numbers. The
Stripe secret key, the webhook signing secret and the portal configuration
id live in files only the service user can read (`NOVER_STRIPE_DIR`,
mode 0600; the API refuses to start if they are readable by others); they
are typed in hidden by `nover-api stripe-setup` and never pass through the
web. Webhook events must carry a valid signature no older than five
minutes, are handled once per event id, and are not trusted for state:
NOVER reads each subscription and invoice back from Stripe's API, checks
that the subscription belongs to the account's Stripe customer and names a
NOVER plan, and only then changes access. Events from the other mode (live
vs test) are ignored. The customer panel's Stripe return pages read the
Checkout session from Stripe and check that it belongs to the signed-in
customer.

The customer panel (`/konto/`) uses the same password and rate limit rules
as the apps, `HttpOnly` `SameSite=Lax` cookies (Lax, so the return from
Stripe keeps the session; every state change is a POST with a CSRF token and
an `Origin` check), a Content-Security-Policy without scripts that allows
forms to post only to itself and Stripe, and needs the password again to
delete the account.

### Service limits

* Revoking access (cancelled subscription, disabled user, removed device,
  disabled server) reaches every node within one peer sync interval
  (15 s by default). Until then, an existing tunnel keeps working.
* Rate limits live in the memory of each API instance. Several instances
  behind a load balancer multiply the limits.
* Prices are charged as entered; Stripe Tax is not used, so VAT is the
  operator's responsibility. The terms of sale are a template.
* The Android app has connected and verified on one tablet; its newer
  features (listed above) have not yet been tried on a device. The Windows
  app has not yet been run on a Windows desktop.

## Reporting

If you find a vulnerability, open a private security advisory on the
repository rather than a public issue.
