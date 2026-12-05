# NOVER API (v1)

JSON over HTTPS. Base URL: `https://<api-host>/v1`. All request and response
bodies are UTF-8 JSON (`Content-Type: application/json`), at most 64 KiB.
Clients must validate the server certificate normally (no pinning bypass,
no plain HTTP except `http://127.0.0.1`/`http://10.x` development hosts that
the user typed in explicitly in a developer setting).

## Conventions

* Authentication: `Authorization: Bearer <token>`. App session tokens start
  with `nvs_`, node tokens with `nvn_`. Tokens are opaque; the server stores
  only their SHA-256 hash.
* Errors: HTTP status plus
  `{"error": {"code": "<machine_code>", "message": "<human text>"}}`.
  Codes: `bad_request`, `invalid_credentials`, `unauthorized`, `forbidden`,
  `not_found`, `conflict`, `rate_limited` (with `Retry-After`),
  `weak_password`, `email_taken`, `email_not_verified`, `device_limit`,
  `no_subscription`, `server_unavailable`, `invalid_code`, `internal`.
* Timestamps are RFC 3339 UTC strings. IDs are UUID strings, except server
  IDs, which are short slugs such as `dk-cph-1`.
* Keys are NOVER X25519 keys, standard base64 (44 characters). Clients
  generate the device key pair themselves; the private key never leaves the
  device.

## Public

| Method & path | Body | Response |
|---|---|---|
| `GET /v1/health` | | `200 {"status":"ok","version":"…","time":"…"}` |
| `POST /v1/auth/register` | `{"email","password","client_name"}` | `201 {"user":User,"session":Session}` |
| `POST /v1/auth/login` | `{"email","password","client_name"}` | `200 {"user":User,"session":Session}` |
| `POST /v1/auth/password-reset/request` | `{"email"}` | `202` always (no account enumeration). Sends a code by e-mail if the account exists. |
| `POST /v1/auth/password-reset/confirm` | `{"email","code","new_password"}` | `204`. Signs out every session of the account. |
| `GET /v1/connection/check` | | `200 {"ip":"203.0.113.9","nover":true,"server_id":"dk-cph-1"}`: the address the request came from and whether it is a NOVER exit address. No authentication, nothing stored. |
| `GET /v1/public/info` | | `200 {"registration","free_access","sales_open"}`: whether sign-up is open, whether accounts without a subscription can connect for free (the dashboard setting, default `NOVER_FREE_ACCESS`; always `false` while sign-up is closed), and whether customers can buy a subscription now. The website shows its price and sign-up text from this. Any origin may read it; cached for 60 s. |
| `GET /v1/public/plans` | | `200 {"plans":[{"id","name","price_minor","currency","interval","max_devices","monthly_minor"}],"sales_open","test_mode","buy_url"}`: the plans for sale, in order. `price_minor` is the total price in the currency's smallest unit (øre), `interval` is `month` or `year`, `monthly_minor` the price per month rounded down. `test_mode` is true while Stripe runs with a test key. Any origin may read it; cached for 60 s. |
| `POST /v1/stripe/webhook` | Stripe event | For Stripe only: checked against the signing secret (`Stripe-Signature`, 5 minutes tolerance), handled once per event id. `204` when handled or ignored, `400` for a bad signature, `500` when Stripe should send it again. `404` when payments are not configured. |
| `GET /v1/public/servers` | | `200 {"servers":[{"id","country_code","country","city","status","latitude","longitude"}],"updated_at"}`: the servers that are not disabled, for a website. `status` is `online`, `offline` or `maintenance`; `latitude`/`longitude` are `null` when not entered. No endpoint, key or load. Any origin may read it (`Access-Control-Allow-Origin: *`); the answer is rebuilt at most every 15 s. |

`client_name` is a short label such as `"Windows app"` or `"Pixel 8"`
(max 64 characters), shown in the session list.

Passwords: 10 to 128 characters. Codes (reset, e-mail verification) are 10
characters, valid for 30 minutes, at most 5 attempts.

## Account (authenticated)

| Method & path | Body | Response |
|---|---|---|
| `POST /v1/auth/logout` | | `204` (revokes this session) |
| `GET /v1/account` | | `200 Account` |
| `POST /v1/account/verify-email/request` | | `202` (sends a code) |
| `POST /v1/account/verify-email/confirm` | `{"code"}` | `204` |
| `POST /v1/account/password` | `{"current_password","new_password"}` | `204`; other sessions are signed out |
| `DELETE /v1/account` | `{"password"}` | `204`; deletes the account, its devices and sessions |
| `GET /v1/account/sessions` | | `200 {"sessions":[SessionInfo]}` |
| `DELETE /v1/account/sessions/{id}` | | `204` |

## Devices (authenticated)

| Method & path | Body | Response |
|---|---|---|
| `GET /v1/devices` | | `200 {"devices":[Device]}` |
| `POST /v1/devices` | `{"name","platform","public_key"}` | `201 Device`. `platform`: `windows`, `android`, `linux`, `macos`, `ios`, `other`. Fails with `device_limit` when the plan's limit is reached, `conflict` if the key is already registered. |
| `PATCH /v1/devices/{id}` | `{"name"}` | `200 Device` |
| `PUT /v1/devices/{id}/key` | `{"public_key"}` | `200 Device` (key rotation; the old key stops working within one node sync interval) |
| `DELETE /v1/devices/{id}` | | `204` |
| `GET /v1/devices/{id}/config?server_id=dk-cph-1` | | `200 TunnelConfig`. Needs an active subscription (`no_subscription`), a verified e-mail address when the deployment requires one (`email_not_verified`) and an online server (`server_unavailable`). Nothing about the request is stored. |

## Servers (authenticated)

| Method & path | Response |
|---|---|
| `GET /v1/servers` | `200 {"servers":[Server],"updated_at":"…"}` |
| `PUT /v1/servers/{id}/favorite` | `204` |
| `DELETE /v1/servers/{id}/favorite` | `204` |

Clients measure latency themselves (a NOVER handshake to each server, see
`core.ProbeRTT`), and pick the recommended server from
`recommended` + measured latency.

## Objects

```jsonc
User         {"id","email","email_verified":bool,"role":"user"|"admin","created_at"}
Session      {"token":"nvs_…","expires_at"}
SessionInfo  {"id","client_name","created_at","last_used_at","expires_at","current":bool}
Account      {"user":User,"subscription":Subscription,"limits":{"max_devices":int},"devices":int}
Subscription {"status":"active"|"expired"|"canceled"|"none","plan":{"id","name"}|null,
              "current_period_end":"…"|null}
Device       {"id","name","platform","public_key","ipv4":"10.64.0.2","ipv6":"fd6e:6f76:6572::2",
              "created_at"}
Server       {"id","country_code":"DK","country":"Denmark","city":"Copenhagen",
              "status":"online"|"offline"|"maintenance",
              "load":0-100|null,          // null when the node has not reported
              "recommended":bool,         // lowest load among online servers (per country and overall)
              "favorite":bool,
              "endpoint":"dk-cph-1.example.net:51443","public_key":"…",
              "latitude":55.6761|null,    // map position as entered by an admin (decimal degrees);
              "longitude":12.5683|null}   // both null when none was entered. Never derived or guessed.
TunnelConfig {"server":{"id","endpoint","public_key"},
              "addresses":["10.64.0.2/32","fd6e:6f76:6572::2/128"],
              "dns":["10.64.0.1"],
              "allowed_ips":["0.0.0.0/0","::/0"],
              "mtu":1420,"keepalive":25,
              "check_url":"https://<api-host>/v1/connection/check"}
```

## Connection verification (all clients)

A client may only show **Protected** when both hold:

1. the NOVER handshake with the selected server completed (the engine
   reports a session), and
2. `GET check_url`, sent **through the tunnel** after the handshake,
   returns `"nover": true` with the selected `server_id`.

Until then the state is **Connecting**. If the check fails three times
(5 s apart) the state becomes **Error** with the message "Tunnel established
but traffic could not be verified". The Android app adds where the last
check stopped: DNS, connect, TLS or no answer; an HTTP error; the address the
API saw when it is not a NOVER exit; or another NOVER server. IPv6 is always
routed into the tunnel (`::/0`), so a missing IPv6 exit never leaks.

## Node API (node token)

| Method & path | Body | Response |
|---|---|---|
| `GET /v1/node/peers` | header `If-None-Match: "<version>"` | `304`, or `200 {"version":"v12.0","peers":[{"public_key","allowed_ips":[…]}]}` with `ETag: "<version>"`. Every device of every account with an active subscription. |
| `POST /v1/node/heartbeat` | `{"version","peers","active_peers","connected_peers","rx_bytes","tx_bytes","load","uptime_s"}` | `204` |

A server counts as `online` while its last heartbeat is under 90 s old and
an administrator has not put it into maintenance. The node reports only
aggregate numbers, never per-device data.

## Web pages on the API's address

These are HTML pages for browsers, not part of the JSON API:

* `/konto/`: the customer panel (Danish). Sign-up, sign-in, password reset,
  buying a subscription (Stripe Checkout), the Stripe customer portal,
  redeeming codes, devices, account settings, data export
  (`/konto/data`, JSON) and account deletion. Terms of sale at
  `/konto/vilkaar`. Sessions are `nvw_` tokens in an `HttpOnly`,
  `SameSite=Lax` cookie (`__Host-nover_konto` over HTTPS); every form
  carries a CSRF token and is checked for a same-origin `Origin`.
* `/admin/`: the admin dashboard, when `NOVER_ADMIN_PUBLIC=true`. Every
  administrator must sign in with a password and a TOTP code there.
